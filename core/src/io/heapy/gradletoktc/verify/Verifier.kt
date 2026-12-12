package io.heapy.gradletoktc.verify

import io.heapy.gradletoktc.convert.plan
import io.heapy.gradletoktc.model.*
import io.heapy.gradletoktc.runtime.*
import okio.Path

internal fun checkedLauncher(output: Path): Path {
    val wrapper = output.child(if (Platform.windows) "kotlin.bat" else "kotlin")
    val expected = if (Platform.windows) Assets.windowsWrapper else Assets.unixWrapper
    require(fs.metadataOrNull(wrapper)?.isRegularFile == true && wrapper.digest() == expected.digest()) {
        "Missing or modified KTC wrapper at $wrapper. Review the change or convert into a fresh output directory."
    }
    return wrapper
}

internal class Verifier(private val migration: Migration, private val offline: Boolean) {
    fun verify(): Verification = temporary { tmp ->
        val result = VerificationRun(migration, offline, tmp).run()
        migration.metadata.child("verification.json").atomicWrite(json.encodeToString(result))
        result
    }
}

/** Every attempt has separate state, logs and KTC build outputs, even on a retry. */
private class VerificationRun(
    private val migration: Migration,
    private val offline: Boolean,
    private val tmp: Path,
) {
    private val source = migration.source
    private val output = migration.output
    private val report = migration.report
    private val build = tmp / "candidate"
    private val steps = mutableListOf<Step>()
    private val comparisons = mutableListOf<Comparison>()
    private val differences = mutableListOf<Difference>()
    private val applications = migration.snapshot.projects.filter { it.jvm.distribution != null }.associateBy { it.path }
    private var baseline = emptyList<Baseline>()

    private fun problem(module: String, code: String, detail: String) {
        differences += Difference(module, Severity.blocking, code, detail)
    }

    private fun step(name: String, run: () -> Unit): Boolean {
        Platform.stderr("Checking $name")
        return try {
            run()
            steps += Step(name, true)
            true
        } catch (e: Exception) {
            val detail = (e.message ?: e::class.simpleName.orEmpty()).safeLog().takeLast(3000)
            steps += Step(name, false, detail)
            Platform.stderr("$name failed. $detail")
            false
        }
    }

    private fun ktc(vararg command: String): String {
        val wrapper = checkedLauncher(output)
        val log = tmp / "${command.first()}.log"
        val args = listOf(wrapper.toString()) + command + "--build-dir=$build"
        val code = Platform.run(args, output, log)
        if (code != 0) throw ProcessFailure("KTC exited $code.\n${log.tail()}")
        return if (command.first() == "show") log.read() else ""
    }

    private fun checkInputs() {
        val observed = (tmp / "snapshot.json").decode<Snapshot>()
        if (observed != migration.snapshot)
            problem(":", "STALE_SNAPSHOT", "Gradle configuration has changed since conversion. Inspect it and regenerate.")
        val hints = hints(source, observed)
        val current = plan(observed, hints).report
        if (current.modules != report.modules || current.diagnostics != report.diagnostics)
            problem(":", "STALE_PLAN", "Gradle products or migration diagnostics changed. Regenerate the migration.")
        if (source == output) return
        val copies = current.copies + listOfNotNull(hints.catalog?.let { Copy(it,it) })
        if (copies.toSet() != report.copies.toSet())
            problem(":", "STALE_LAYOUT", "The set of source files or resources changed. Regenerate the migration.")
        for (file in report.copies) {
            val original = source.child(file.from)
            val copied = output.child(file.to)
            if (!fs.exists(original) || !fs.exists(copied) || original.digest() != copied.digest())
                problem(":", "STALE_SOURCE", "Copied input ${file.to} differs from ${file.from}.")
        }
    }

    fun run(): Verification {
        val referenceOk = step("Gradle baseline") {
            Gradle(source, offline).baseline(tmp)
            baseline = (tmp / "baseline.json").decode()
            if (baseline.isEmpty()) problem(":", "NO_BASELINE", "No comparable Gradle products were built.")
            checkInputs()
        }
        val built = step("KTC build") { ktc("build") }
        if (built) {
            if (report.modules.any { it.tests } || baseline.any { it.tests.isNotEmpty() })
                step("KTC tests") { ktc("test") }
            for (record in report.modules.filter { it.gradlePath in applications }) {
                step("KTC distributions ${record.gradlePath}") {
                    ktc("do", "distZip", "-m", record.nameIn(output))
                    ktc("do", "distTar", "-m", record.nameIn(output))
                }
            }
            var tree = ""
            step("KTC dependency graphs") {
                tree = ktc("show", "dependencies", "--all-modules", "--include-tests")
            }
            // Tests may have failed. Collect whatever evidence remains for the repair pass.
            if (referenceOk) compareModules(tree)
        }
        val passed = steps.all { it.success } && comparisons.size == report.modules.size &&
            comparisons.isNotEmpty() && differences.none { it.severity == Severity.blocking }
        return Verification(steps, comparisons, differences, passed)
    }

    private fun compareModules(tree: String) {
        val unmatched = baseline.map { it.path }.toSet() - report.modules.map { it.gradlePath }.toSet()
        unmatched.forEach { problem(it, "MISSING_MODULE", "Gradle product has no generated KTC module.") }
        val reader = ArtifactReader(migration, tmp, build, baseline, tree)
        for (record in report.modules) {
            val id = record.gradlePath
            val original = baseline.singleOrNull { it.path == id }
            if (original == null) {
                problem(id, "MISSING_BASELINE", "No comparable Gradle product for ${record.nameIn(output)}.")
                continue
            }
            step("module parity $id") {
                val comparison = reader.comparison(record, original, applications[id]?.jvm)
                comparisons += comparison
                val gradle = comparison.gradle
                val ktc = comparison.ktc
                differences += compare(id, gradle, ktc, hasTestSources = record.tests)
                if ("jvm" in record.platforms && (gradle.jar == null || "compileClasspath" !in gradle.dependencies ||
                        "runtimeClasspath" !in gradle.dependencies))
                    problem(id, "INCOMPLETE_JVM_BASELINE", "Missing JAR or classpath evidence for JVM target.")
                if (record.product == "android/app" && (gradle.apk == null || gradle.dependencies.isEmpty()))
                    problem(id, "INCOMPLETE_ANDROID_BASELINE", "Missing APK or classpath evidence for Android application.")
                val unverified = record.platforms - "jvm" - gradle.klibs.keys -
                    (if (gradle.apk == null && gradle.aar == null) emptySet() else setOf("android"))
                if (unverified.isNotEmpty())
                    problem(id, "PLATFORM_REVIEW", "No comparable platform artifact for ${unverified.joinToString()}.")
            }
        }
    }
}

internal fun ModuleRecord.nameIn(output: Path) =
    if (directory == ".") output.name else directory.substringAfterLast('/')
