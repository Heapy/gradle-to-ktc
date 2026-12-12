package io.heapy.gradletoktc.model

/** Build-system-neutral input to interpretation. Module identities are physical, root-relative paths. */
internal data class Build(
    val modules: List<Module>,
    val diagnostics: List<Diagnostic>,
)

internal enum class Kind { JVM_LIBRARY, JVM_APPLICATION, MULTIPLATFORM, ANDROID_APPLICATION, ANDROID_LIBRARY }
internal enum class Scope { COMPILE_AND_RUNTIME, COMPILE_ONLY, RUNTIME_ONLY, KSP, JAVA_PROCESSOR }
internal enum class SourceKind { CODE, RESOURCE, ANDROID_RES, ANDROID_ASSET, ANDROID_MANIFEST }

internal data class Facet(val platform: String? = null, val test: Boolean = false)
internal data class SourceRoot(val path: String, val facet: Facet, val kind: SourceKind)
internal data class Dependency(
    val facet: Facet,
    val scope: Scope,
    val exported: Boolean,
    val bom: Boolean,
    val target: DependencyTarget,
)
internal sealed interface DependencyTarget {
    data class Local(val directory: String) : DependencyTarget
    data class External(val coordinate: String, val catalogKey: String?) : DependencyTarget
}

internal data class Module(
    val id: String,
    val directory: String,
    val buildFile: String,
    val kind: Kind,
    val platforms: List<String>,
    val groups: Map<String, List<String>>,
    val sources: List<SourceRoot>,
    val dependencies: List<Dependency>,
    val kotlin: String?,
    val compiler: CompilerOptions,
    val commonCompiler: CompilerOptions?,
    val testCompiler: CompilerOptions?,
    val jvm: JvmOptions,
    val android: Android?,
    val repositories: List<String>,
    val plugins: Set<String>,
    val publication: Publication?,
    val commonTestOptIns: List<String>,
)

/** Static hints from scripts enrich evaluation. They never override observed settings. */
internal data class Hints(
    val catalog: String? = null,
    val diagnostics: List<Diagnostic> = emptyList(),
    val files: Set<String> = emptySet(),
)
