package io.heapy.gradletoktc.runtime

import io.heapy.gradletoktc.convert.join
import io.heapy.gradletoktc.convert.safeRelative
import io.heapy.gradletoktc.convert.validate
import io.heapy.gradletoktc.model.*
import okio.Path
import okio.buffer
import okio.use

internal class ProcessFailure(message: String) : Exception(message)

internal class Gradle(private val root: Path, private val offline: Boolean) {
    fun inspect(): Snapshot = temporary { tmp ->
        execute(tmp, false)
        (tmp / "snapshot.json").decode<Snapshot>().also(::validate)
    }

    fun baseline(dir: Path) = execute(dir, true)

    private fun execute(dir: Path, verify: Boolean) {
        val wrapper = root / if (Platform.windows) "gradlew.bat" else "gradlew"
        require(fs.metadataOrNull(wrapper)?.isRegularFile == true) {
            "Missing $wrapper. Run from a trusted Gradle build with its wrapper, or supply --from-snapshot."
        }
        val script = dir / "model.gradle"
        script.atomicWrite(Assets.exporter)
        val command = buildList {
            if (!Platform.windows) add("sh")
            add(wrapper.toString())
            addAll(listOf("--no-configuration-cache", "--no-configure-on-demand", "--console=plain", "-I", script.toString()))
            add("-Dio.heapy.gradleToKtc.snapshot=${dir / "snapshot.json"}")
            if (offline) add("--offline")
            if (verify) {
                add("-Dio.heapy.gradleToKtc.baseline=${dir / "baseline.json"}")
                addAll(listOf("--rerun-tasks", "--no-build-cache", ":gradleToKtcBaseline"))
            } else add(":help")
        }
        val log = dir / "gradle.log"
        val status = Platform.run(command, root, log)
        if (status != 0) throw ProcessFailure("Gradle exited $status.\n${log.tail()}")
        if (!fs.exists(dir / "snapshot.json") || verify && !fs.exists(dir / "baseline.json"))
            throw ProcessFailure("The Gradle wrapper did not produce the requested snapshot.")
    }
}

private val sensitive = Regex("""(?i)(password|passwd|secret|credential|token|keyStore|authorization|signature|bearer\s|://[^/\s]+@|[?&](key|sig|auth)=)""")

internal fun String.safeLog() = lineSequence().filterNot { sensitive.containsMatchIn(it) }.joinToString("\n")

internal fun Path.tail(): String = if (!fs.exists(this)) "" else fs.openReadOnly(this).use { handle ->
    val start = (handle.size() - 14000L).coerceAtLeast(0L)
    handle.source(start).buffer().use {
        val tail = it.readUtf8()
        (if (start == 0L) tail else tail.substringAfter('\n', "")).safeLog().takeLast(3500).trim()
    }
}

private val conditional = Regex("""\b(System\.getenv|environmentVariable|gradleProperty|findProperty|hasProperty|startParameter)\b""")
private val customTask = Regex("""\b(?:tasks\.(?:register|create)(?:<[^>]+>)?\s*\(?\s*["']|task\s+)([a-zA-Z_]\w*)""")
private val specialLogic = Regex("""\b(?:resolutionStrategy|dependencySubstitution|exclude|fileTree|processResources|doLast|doFirst|buildConfigField|manifestPlaceholders|jniLibs|productFlavors|kotlinCompilerVersion)\b""")

internal fun hints(root: Path, snapshot: Snapshot): Hints {
    validate(snapshot)
    val files = mutableSetOf<String>()
    val diagnostics = mutableListOf<Diagnostic>()
    val catalogs = listOf("gradle/libs.versions.toml","libs.versions.toml").filter { fs.exists(root.child(it)) }
    require(catalogs.size < 2) { "KTC accepts one libs.versions.toml. Reconcile the two catalogs before converting." }
    fun scan(owner: GradleProject, path: String) {
        val file = root.child(path)
        if (!fs.exists(file)) return
        val script = file.read()
        fun issue(code: String, message: String, suggestion: String) {
            diagnostics += Diagnostic(owner.path, Severity.warning, code, path, message, suggestion)
        }
        if (conditional.containsMatchIn(script))
            issue("CONDITIONAL_BUILD", "Configuration depends on external inputs.",
                "Repeat verification with each property or environment profile used by CI.")
        if (Regex("""\benvironment\b""").containsMatchIn(script))
            issue("TASK_ENVIRONMENT", "A task configures its process environment. Inherited environment is never exported.",
                "Map non-secret test overrides to settings.jvm.test.extraEnvironment. Supply secrets outside the build.")
        if (specialLogic.containsMatchIn(script)) issue("SCRIPT_LOGIC",
            "The script customizes dependency resolution, resources or task behavior.",
            "Inspect this script and compare the affected artifacts.")
        customTask.findAll(script).map { it.groupValues[1] }.distinct().filterNot { task ->
            owner.generators.any { it.task == task }
        }.forEach { task ->
            diagnostics += Diagnostic(owner.path, Severity.warning, "CUSTOM_TASK", path,
                "Custom task $task has no direct mapping.", "Inspect inputs, outputs, dependencies and CI callers.", task)
        }
    }
    for (p in snapshot.projects) {
        scan(p, p.file)
        val dirs = p.sources.flatMap { s -> s.kotlin + s.java + s.resources + s.res + s.assets + listOfNotNull(s.manifest) }
            .ifEmpty { listOf("src") }
        for (dir in dirs.distinct()) {
            if (!safeRelative(dir) || dir == "build" || dir.startsWith("build/") || dir.startsWith(".gradle/")) continue
            val source = root.child(join(p.dir, dir))
            source.regularFiles().forEach { files += it.relativeTo(root).stringPath() }
        }
    }
    val owner = snapshot.projects.single { it.path == ":" }
    listOf("settings.gradle.kts", "settings.gradle").forEach { scan(owner, it) }
    listOf("buildSrc","build-logic").forEach { dir ->
        if (fs.exists(root.child(dir))) diagnostics += Diagnostic(":", Severity.warning, "CONVENTIONS", dir,
            "Shared Gradle build logic exists in $dir.", "Check generated templates and port behavior beyond shared settings.")
    }
    return Hints(catalogs.singleOrNull(), diagnostics, files)
}
