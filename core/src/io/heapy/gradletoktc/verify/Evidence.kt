package io.heapy.gradletoktc.verify

import io.heapy.gradletoktc.model.SCHEMA
import io.heapy.gradletoktc.model.Severity
import kotlinx.serialization.Serializable

@Serializable
internal data class Method(val name: String, val status: String)
@Serializable
internal data class Baseline(
    val path: String,
    val tests: List<Method>,
    val testTasks: List<String>,
    val resolved: Map<String, List<String>>,
    val jar: String? = null,
    val archives: Map<String, String> = emptyMap(),
    val klibs: Map<String, String> = emptyMap(),
    val apk: String? = null,
    val aapt2: String? = null,
    val aar: String? = null,
)
@Serializable
internal data class Archive(
    val file: String,
    val classes: Map<String, Int>,
    val resources: Map<String, String>,
    val metadata: List<String>,
    val manifest: Map<String, String>,
    val api: Map<String, String> = emptyMap(),
)

@Serializable
internal data class Evidence(
    val tests: List<Method>,
    val dependencies: Map<String, List<String>>,
    val jar: Archive? = null,
    val distribution: Distribution? = null,
    val klibs: Map<String, Klib> = emptyMap(),
    val apk: Apk? = null,
    val aar: Aar? = null,
)
@Serializable
internal data class Comparison(val module: String, val gradle: Evidence, val ktc: Evidence)

@Serializable
internal data class Difference(val module: String, val severity: Severity, val code: String, val detail: String)
@Serializable
internal data class Step(val name: String, val success: Boolean, val error: String? = null)
@Serializable
internal data class Verification(
    val steps: List<Step>,
    val modules: List<Comparison>,
    val differences: List<Difference>,
    val passed: Boolean,
    val schema: Int = SCHEMA,
)

internal fun compare(
    module: String,
    baseline: Evidence,
    candidate: Evidence,
    hasTestSources: Boolean = false,
): List<Difference> = buildList {
    fun diff(code: String, detail: String, severity: Severity = Severity.blocking) {
        add(Difference(module, severity, code, detail))
    }
    val expected = baseline.tests.groupingBy { it }.eachCount()
    val actual = candidate.tests.groupingBy { it }.eachCount()
    if (hasTestSources && expected.keys.none { it.status != "SKIPPED" }) {
        diff("NO_TESTS", "Test sources were present but the Gradle baseline executed no tests.")
    }
    for ((test, count) in expected) if (actual[test] != count)
        diff("TEST_MISMATCH", "${test.name} ${test.status}: Gradle $count, KTC ${actual[test] ?: 0}")
    for (test in actual.keys - expected.keys) diff("EXTRA_TEST", "${test.name} ${test.status}", Severity.warning)
    if ((baseline.tests + candidate.tests).any { it.status == "FAILURE" }) diff("TEST_FAILURE", "A test failed.")
    for ((scope, original) in baseline.dependencies) {
        val resolved = candidate.dependencies[scope]
        if (resolved == null) {
            diff("MISSING_CLASSPATH", "No KTC $scope data")
            continue
        }
        val missing = original.toSet() - resolved.toSet()
        val added = resolved.toSet() - original.toSet()
        if (missing.isNotEmpty()) diff("MISSING_DEPENDENCY", "$scope: ${missing.joinToString()}")
        if (added.isNotEmpty()) diff("ADDED_DEPENDENCY", "$scope: ${added.joinToString()}", Severity.warning)
    }
    for ((platform, klib) in baseline.klibs) {
        val result = candidate.klibs[platform]
        if (result == null) diff("MISSING_KLIB", "No KTC library for $platform")
        else {
            if (klib.target != result.target || klib.compiler != result.compiler || klib.abi != result.abi ||
                klib.metadataVersion != result.metadataVersion) diff("KLIB_VERSION", "$platform target, compiler or ABI changed")
            if (klib.packageMetadata != result.packageMetadata) diff("KLIB_METADATA", "Package metadata differs for $platform")
            if (klib.dependencies != result.dependencies) diff("KLIB_DEPENDENCIES", "$platform: ${klib.dependencies} → ${result.dependencies}")
        }
    }
    baseline.apk?.let { expectedApk ->
        val apk = candidate.apk
        when {
            apk == null -> diff("MISSING_APK", "KTC did not produce a debug APK")
            else -> {
                if (expectedApk.copy(resources = apk.resources, packagedFiles = apk.packagedFiles, dexFiles = apk.dexFiles) != apk)
                    diff("APK_MANIFEST", "Application identity, SDK, version, permissions, features or launcher changed")
                if (expectedApk.resources != apk.resources) diff("APK_RESOURCES", "Compiled Android resource tables differ")
                if (expectedApk.packagedFiles != apk.packagedFiles) diff("APK_CONTENT", "Packaged resources, assets or native libraries differ")
                if (expectedApk.dexFiles > 0 && apk.dexFiles == 0) diff("MISSING_DEX", "APK contains no compiled DEX files")
            }
        }
    }
    baseline.aar?.let { expectedAar ->
        val aar = candidate.aar
        if (aar == null) diff("MISSING_AAR", "KTC did not produce an Android library archive")
        else {
            if (expectedAar.namespace != aar.namespace || expectedAar.minSdk != aar.minSdk ||
                expectedAar.manifestEntries != aar.manifestEntries) diff("AAR_MANIFEST", "Android library manifest changed")
            if (expectedAar.classes != aar.classes) diff("AAR_CLASSES", "Library classes or bytecode versions changed")
            if (expectedAar.api != aar.api) diff("AAR_API", "Android library JVM signatures differ")
            if (expectedAar.resources != aar.resources) diff("AAR_RESOURCES", "Android library resources or assets differ")
            if (expectedAar.targetSdk != aar.targetSdk) diff("AAR_TARGET_SDK",
                "Library target SDK: ${expectedAar.targetSdk} → ${aar.targetSdk}", Severity.warning)
        }
    }
    val dist = baseline.distribution
    val generated = candidate.distribution
    if (dist != generated) {
        if (dist == null || generated == null) diff("DISTRIBUTION", "Expected and generated application distributions differ")
        else {
            if (dist.zip != generated.zip || dist.tar != generated.tar || dist.directory != generated.directory)
                diff("ARCHIVE_LAYOUT", "Expected ${dist.zip} and ${dist.tar} containing ${dist.directory}")
            if (dist.projects != generated.projects || dist.libraries != generated.libraries)
                diff("DISTRIBUTION_CLASSPATH", "Packaged module JARs or runtime dependency files differ")
            if (dist.launchers != generated.launchers || dist.mainClass != generated.mainClass || dist.defaultJvmArgs != generated.defaultJvmArgs)
                diff("LAUNCHER", "Distribution scripts, entry point or JVM defaults differ")
            if (dist.otherFiles != generated.otherFiles)
                diff("DISTRIBUTION_CONTENT", "Additional distribution files changed: ${dist.otherFiles.keys} → ${generated.otherFiles.keys}")
        }
    }
    val gradle = baseline.jar ?: return@buildList
    val ktc = candidate.jar
    if (ktc == null) {
        diff("MISSING_JAR", "KTC did not produce the equivalent of ${gradle.file}")
        return@buildList
    }
    if (gradle.file != ktc.file) diff("JAR_NAME", "${gradle.file} → ${ktc.file}", Severity.info)
    if (gradle.metadata != ktc.metadata) diff("KOTLIN_METADATA", "${gradle.metadata} → ${ktc.metadata}",
        if (gradle.metadata.size == ktc.metadata.size) Severity.info else Severity.blocking)
    for ((name, version) in gradle.classes) {
        val result = ktc.classes[name]
        if (result == null) diff("MISSING_CLASS", name)
        else if (result != version) diff("BYTECODE_VERSION", "$name: $version → $result")
    }
    for (name in ktc.classes.keys - gradle.classes.keys) diff("ADDED_CLASS", name, Severity.warning)
    for ((name, hash) in gradle.api) if (name in ktc.classes && ktc.api[name] != hash)
        diff("JVM_API", "Public or protected JVM signatures changed in $name")
    for ((name, hash) in gradle.resources) if (ktc.resources[name] != hash) diff("RESOURCE_MISMATCH", name)
    for (name in ktc.resources.keys - gradle.resources.keys) diff("ADDED_RESOURCE", name, Severity.warning)
    for ((key, value) in gradle.manifest) if (ktc.manifest[key] != value) diff("MANIFEST_MISMATCH", key)
    for (name in ktc.manifest.keys - gradle.manifest.keys) diff("ADDED_MANIFEST_ATTRIBUTE", name, Severity.info)
}
