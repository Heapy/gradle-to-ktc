package io.heapy.gradletoktc.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val SCHEMA = 1
internal const val TARGET = "0.15.0"
internal const val VERSION = "0.1.0"

internal val json = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
    encodeDefaults = true
    explicitNulls = false
}

/** Public wire format. Contains declared configuration, never a resolved transitive graph. */
@Serializable
internal data class Snapshot(
    val schema: Int,
    val gradleVersion: String,
    val rootName: String,
    val projects: List<GradleProject>,
    val includedBuilds: List<String> = emptyList(),
)

@Serializable
internal data class GradleProject(
    val path: String,
    val dir: String,
    val file: String,
    val plugins: List<String> = emptyList(),
    val pluginClasses: List<String> = emptyList(),
    val kotlinVersion: String? = null,
    val jvm: JvmOptions = JvmOptions(),
    val compiler: CompilerOptions = CompilerOptions(),
    val commonCompiler: CompilerOptions? = null,
    val testCompiler: CompilerOptions? = null,
    val targets: Map<String, String> = emptyMap(),
    val sources: List<SourceSet> = emptyList(),
    val dependencies: List<Declared> = emptyList(),
    val repositories: List<String> = emptyList(),
    val android: Android? = null,
    val publication: Publication? = null,
    val generators: List<Generator> = emptyList(),
    val concerns: List<String> = emptyList(),
    val commonTestOptIns: List<String> = emptyList(),
)

@Serializable
internal data class JvmOptions(
    val jdk: Int? = null,
    val release: Int? = null,
    val target: Int? = null,
    val mainClass: String? = null,
    val javaArgs: List<String> = emptyList(),
    val testFramework: String? = null,
    val testArgs: List<String> = emptyList(),
    val testProperties: Map<String, String> = emptyMap(),
    val distribution: ApplicationDistribution? = null,
    val testTarget: Int? = null,
    val moduleName: String? = null,
    val additionalTestTargets: List<String> = emptyList(),
    val localTestProperties: List<String> = emptyList(),
)

@Serializable
internal data class ApplicationDistribution(
    val name: String,
    val applicationName: String,
    val defaultJvmArgs: List<String> = emptyList(),
)

@Serializable
internal data class CompilerOptions(
    val language: String? = null,
    val api: String? = null,
    val warningsAsErrors: Boolean = false,
    val suppressWarnings: Boolean = false,
    val progressive: Boolean = false,
    val javaParameters: Boolean = false,
    val optIns: List<String> = emptyList(),
    val args: List<String> = emptyList(),
)

@Serializable
internal data class SourceSet(
    val name: String,
    val parents: List<String> = emptyList(),
    val targets: List<String> = emptyList(),
    val kotlin: List<String> = emptyList(),
    val java: List<String> = emptyList(),
    val resources: List<String> = emptyList(),
    val res: List<String> = emptyList(),
    val assets: List<String> = emptyList(),
    val manifest: String? = null,
)

@Serializable
internal data class Declared(
    val configuration: String,
    val project: String? = null,
    val coordinate: String? = null,
    val alias: String? = null,
    val category: String? = null,
    val issues: List<String> = emptyList(),
)

@Serializable
internal data class Android(
    val namespace: String? = null,
    val applicationId: String? = null,
    val minSdk: Int? = null,
    val targetSdk: Int? = null,
    val compileSdk: Int? = null,
    val compileSdkMinor: Int? = null,
    val versionCode: Int? = null,
    val versionName: String? = null,
    val compose: Boolean = false,
    val desugaring: Boolean = false,
    val abiFilters: List<String> = emptyList(),
)

@Serializable
internal data class Publication(val group: String, val artifact: String, val version: String, val sources: Boolean = false)

@Serializable
internal data class Generator(val task: String, val outputs: List<String> = emptyList())
