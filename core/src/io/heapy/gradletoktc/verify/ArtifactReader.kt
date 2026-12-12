package io.heapy.gradletoktc.verify

import io.heapy.gradletoktc.model.JvmOptions
import io.heapy.gradletoktc.model.ModuleRecord
import io.heapy.gradletoktc.runtime.*
import okio.Path

/** Adapter for KTC 0.15 task paths and CLI graph output. */
internal class ArtifactReader(
    migration: Migration,
    private val tmp: Path,
    private val build: Path,
    baseline: List<Baseline>,
    dependencyTree: String,
) {
    private val source = migration.source
    private val output = migration.output
    private val graphs = dependencyGraphs(dependencyTree)
    private val androidGraphs = if (migration.report.modules.any { "android" in it.platforms })
        dependencyGraphs(dependencyTree, "android") else emptyMap()

    private fun ModuleRecord.taskOutput(task: String, extension: String) =
        (build / "tasks").child("_${nameIn(output)}_$task").regularFiles()
            .filter { it.name.endsWith(".$extension") }.singleOrNull()

    private val jars = migration.report.modules.associate { it.gradlePath to it.taskOutput("jarJvm", "jar") }
    private val gradleHashes by lazy {
        baseline.mapNotNull { item -> item.jar?.let { source.child(it).digest() to item.path } }.toMap()
    }
    private val ktcHashes by lazy {
        jars.mapNotNull { (id, file) -> file?.let { it.digest() to id } }.toMap()
    }

    private fun gradleEvidence(record: ModuleRecord, original: Baseline, app: JvmOptions?): Evidence {
        val distribution = app?.let {
            distribution(source.child(original.archives.getValue("distZip")),
                source.child(original.archives.getValue("distTar")), gradleHashes, it, ktc = false)
        }
        return Evidence(
            tests = original.tests,
            dependencies = original.resolved.filterKeys {
                !it.substringAfterLast('.').startsWith("test") || record.tests || original.tests.isNotEmpty()
            },
            jar = original.jar?.let { archive(source.child(it)) },
            distribution = distribution,
            klibs = original.klibs.mapValues { (_, path) -> klib(source.child(path)) },
            apk = original.apk?.let { apk(source.child(it), requireNotNull(original.aapt2), tmp) },
            aar = original.aar?.let { aar(source.child(it), tmp) },
        )
    }

    fun comparison(record: ModuleRecord, original: Baseline, app: JvmOptions?): Comparison {
        val baseline = gradleEvidence(record, original, app)
        val name = record.nameIn(output)
        val tests = (build / "reports").child(name).regularFiles()
            .filter { it.name.startsWith("TEST-") && it.name.endsWith(".xml") }
            .flatMap { methods(it.read()) }.sortedBy { it.name }.toList()
        val graph = when {
            original.resolved.keys.any { it.startsWith("android.") } ->
                graphs[name].orEmpty() + androidGraphs[name].orEmpty().mapKeys { "android.${it.key}" }
            "android" in record.platforms && "jvm" !in record.platforms -> androidGraphs[name].orEmpty()
            else -> graphs[name].orEmpty()
        }
        val distribution = app?.let {
            val zip = record.taskOutput("distZip@application", "zip")
            val tar = record.taskOutput("distTar@application", "tar")
            if (zip == null || tar == null) null else distribution(zip, tar, ktcHashes, it, ktc = true)
        }
        val native = original.klibs.keys.mapNotNull { platform ->
            val task = "compile${platform.replaceFirstChar { it.uppercase() }}Debug"
            record.taskOutput(task, "klib")?.let { platform to klib(it) }
        }.toMap()
        val android = original.apk?.let {
            val dir = (build / "tasks").child("_${name}_buildAndroidDebug")
            fs.listOrNull(dir)?.singleOrNull { it.name.endsWith(".apk") }?.let {
                apk(it, requireNotNull(original.aapt2), tmp)
            }
        }
        val library = original.aar?.let {
            record.taskOutput("aarAndroidDebug","aar")?.let { aar(it, tmp) }
        }
        val candidate = Evidence(
            tests = tests,
            dependencies = graph.filterKeys { it in baseline.dependencies },
            jar = jars[record.gradlePath]?.let(::archive),
            distribution = distribution, klibs = native, apk = android, aar = library,
        )
        return Comparison(record.gradlePath, baseline, candidate)
    }
}
