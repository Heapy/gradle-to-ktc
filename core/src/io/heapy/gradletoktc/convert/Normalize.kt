package io.heapy.gradletoktc.convert

import io.heapy.gradletoktc.model.*

internal fun join(dir: String, name: String): String = if (dir == ".") name else "$dir/$name"

internal fun safeRelative(value: String): Boolean =
    value.isNotBlank() && value.none { it in "\\:\u0000\r\n" } &&
        value.split('/').none { it.isBlank() || it == "." || it == ".." ||
            it.lowercase() in setOf(".git", ".gradle-to-ktc") || it.endsWith(' ') || it.endsWith('.') }

internal fun validate(snapshot: Snapshot) {
    require(snapshot.schema == SCHEMA) { "Unsupported snapshot schema ${snapshot.schema}. Expected $SCHEMA" }
    val all = snapshot.projects
    require(all.isNotEmpty() && all.any { it.path == ":" && it.dir == "." }) { "Missing Gradle root project" }
    require(all.distinctBy { it.path }.size == all.size) { "Duplicate Gradle identity" }
    require(all.distinctBy { it.dir.lowercase() }.size == all.size) { "Duplicate project directory" }
    all.forEach { p ->
        require((p.dir == "." || safeRelative(p.dir)) && p.dir.none { it in "*?[]{}" }) {
            "Cannot represent project directory '${p.dir}' inside the KTC project"
        }
        require(safeRelative(p.file) && p.path.startsWith(':')) { "Invalid build file or project identity for ${p.dir}" }
    }
}

private fun kind(p: GradleProject): Kind? = when {
    "com.android.application" in p.plugins -> Kind.ANDROID_APPLICATION
    "org.jetbrains.kotlin.multiplatform" in p.plugins -> Kind.MULTIPLATFORM
    "com.android.library" in p.plugins -> Kind.ANDROID_LIBRARY
    "application" in p.plugins -> Kind.JVM_APPLICATION
    p.plugins.any { it in setOf("org.jetbrains.kotlin.jvm", "java-library", "java") } -> Kind.JVM_LIBRARY
    else -> null
}

private val platformGroups = setOf("native", "linux", "mingw", "apple", "macos", "ios", "tvos", "watchos", "web", "androidNative")
private val supported = setOf(
    "jvm", "android", "js", "wasmJs", "wasmWasi", "linuxX64", "linuxArm64", "mingwX64",
    "macosArm64", "iosArm64", "iosSimulatorArm64", "iosX64", "tvosArm64", "tvosSimulatorArm64",
    "watchosArm64", "watchosDeviceArm64", "watchosSimulatorArm64",
    "androidNativeArm32", "androidNativeArm64", "androidNativeX64", "androidNativeX86",
)

internal fun normalize(snapshot: Snapshot, hints: Hints): Build {
    validate(snapshot)
    val diagnostics = hints.diagnostics.toMutableList()
    val eligible = snapshot.projects.filter { kind(it) != null }.associateBy { it.path }
    if (snapshot.includedBuilds.isNotEmpty()) diagnostics += Diagnostic(
        ":", Severity.warning, "INCLUDED_BUILDS", "settings.gradle(.kts)",
        "Included builds: ${snapshot.includedBuilds.joinToString()}. Only the main build was exported.",
        "Check substitutions and inspect the included build logic for conventions and custom tasks.",
    )
    val modules = snapshot.projects.sortedBy { it.dir }.mapNotNull { p ->
        fun problem(code: String, message: String, suggestion: String, severity: Severity = Severity.blocking) {
            diagnostics += Diagnostic(p.path, severity, code, p.file, message, suggestion)
        }
        p.concerns.forEach { problem("BUILD_LOGIC", it, "Check the evaluated build and reproduce this behavior in KTC.", Severity.warning) }
        p.generators.forEach {
            diagnostics += Diagnostic(p.path, Severity.blocking, "CUSTOM_CODE_GENERATION", p.file,
                "Generation task ${it.task} has no automatic translation.",
                "Check whether a KTC built-in, source plugin or local generation task can produce these outputs.",
                task = it.task, outputs = it.outputs)
        }
        pluginDiagnostics(p, diagnostics)
        val kind = kind(p)
        if (kind == null) {
            val prefix = if (p.dir == ".") "" else "${p.dir}/"
            if (p.dependencies.isNotEmpty() || hints.files.any { it.startsWith("${prefix}src/") } ||
                p.plugins.any { it in setOf("java-platform", "org.jetbrains.kotlin.js", "com.android.dynamic-feature") } ||
                p.path !in eligible && eligible.isEmpty()) {
                problem("UNSUPPORTED_PRODUCT", "Cannot infer a KTC product from ${p.plugins}.", "Select a product and migrate this project explicitly.")
            }
            return@mapNotNull null
        }
        val requested = when (kind) {
            Kind.MULTIPLATFORM -> p.targets.values.distinct().sorted()
            Kind.ANDROID_APPLICATION, Kind.ANDROID_LIBRARY -> listOf("android")
            else -> listOf("jvm")
        }
        val platforms = requested.filter { it in supported }
        if (kind == Kind.MULTIPLATFORM && (platforms.isEmpty() || platforms.size != p.targets.size)) {
            val omitted = requested - supported
            val detail = if (omitted.isEmpty()) "Cannot map ${p.targets} to distinct platforms."
                else "KTC does not support ${omitted.joinToString()}. These targets were omitted from the generated product."
            problem("KMP_TARGETS", detail, "Review platform availability and duplicate target variants before accepting the port.")
        }
        if (kind == Kind.ANDROID_APPLICATION && p.android?.applicationId.isNullOrBlank()) {
            problem("MISSING_APPLICATION_ID", "Missing Android applicationId.", "Preserve the application ID used on devices.")
        }
        val groups = linkedMapOf<String, List<String>>()
        val facets = linkedMapOf<String, Facet>()
        val sources = mutableListOf<SourceRoot>()
        // Gradle wires the local test fixture variant back into this module's test classpath.
        // Keep its sources test-only. Publishing the variant still needs separate plugin review.
        val localFixtures = "java-test-fixtures" in p.plugins && p.dependencies.any {
            it.configuration == "testImplementation" && it.project == p.path
        }
        // AGP exposes the same Android directories through both its own 'main'/'test'
        // and Kotlin's 'androidMain'/'androidUnitTest' source sets in a KMP project.
        val androidFacet = "android".takeIf { kind == Kind.MULTIPLATFORM && it in platforms && p.android != null }
        p.sources.forEach { s ->
            val members = s.targets.filter { it in platforms }.distinct().sorted()
            val facet = when (s.name) {
                "main" -> Facet(androidFacet)
                "test" -> Facet(androidFacet, true)
                "commonMain" -> Facet()
                "commonTest" -> Facet(test = true)
                "testFixtures" -> if (localFixtures) Facet(test = true) else null
                "androidHostTest", "androidUnitTest" -> Facet("android", true)
                else -> {
                    val q = s.name.removeSuffix("Main").removeSuffix("Test")
                    val name = p.targets[q] ?: q
                    when {
                        kind != Kind.MULTIPLATFORM || q == s.name -> null
                        name in requested && name !in platforms || s.targets.isNotEmpty() && members.isEmpty() -> null
                        name in platforms || name in platformGroups -> Facet(name, s.name.endsWith("Test"))
                        members.isNotEmpty() && name.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*")) -> {
                            if (groups.put(name, members)?.let { it != members } == true)
                                problem("INCOMPATIBLE_ALIAS", "Different platform sets use alias $name.", "Split the conflicting source sets.")
                            Facet(name, s.name.endsWith("Test"))
                        }
                        else -> null
                    }
                }
            }
            if (facet != null) facets[s.name] = facet
            fun add(paths: List<String>, type: SourceKind) {
                for (path in paths) {
                    if (!safeRelative(path) || path == "build" || path.startsWith("build/")) {
                        if (!path.startsWith("build/") || p.generators.isEmpty())
                            problem("EXTERNAL_SOURCE", "Source directory $path requires special handling.",
                                "Port its generator or place these sources in a module under the project.", if (path.startsWith("build/")) Severity.warning else Severity.blocking)
                        continue
                    }
                    val full = join(p.dir, path)
                    if (facet == null) {
                        if (hints.files.any { it == full || it.startsWith("$full/") })
                            problem("CUSTOM_SOURCE_SET", "Source set ${s.name} uses $path.", "Create a module or a supported platform alias.")
                    } else sources += SourceRoot(path, facet, type)
                }
            }
            add((s.kotlin + s.java).distinct(), SourceKind.CODE)
            add(s.resources, SourceKind.RESOURCE)
            add(s.res, SourceKind.ANDROID_RES)
            add(s.assets, SourceKind.ANDROID_ASSET)
            add(listOfNotNull(s.manifest), SourceKind.ANDROID_MANIFEST)
        }
        val dependencies = p.dependencies.mapNotNull deps@{ entry ->
            val name = entry.configuration
            if (localFixtures && entry.project == p.path && name in setOf("testFixturesApi","testImplementation"))
                return@deps null
            val mapping = configuration(name, facets)
            if (mapping == null) {
                problem("CUSTOM_CONFIGURATION", "$name contains ${entry.coordinate ?: entry.project ?: "a dependency"}.",
                    "Choose a scope and platform for this configuration.")
                return@deps null
            }
            val (facet, scope, exported) = mapping
            if (entry.project == p.path) {
                problem("SELF_DEPENDENCY", "$name selects another variant of ${p.path}.",
                    "Model the variant separately instead of introducing a circular module reference.")
                return@deps null
            }
            if (entry.issues.isNotEmpty() || entry.category == "enforced-platform") {
                val issues = entry.issues + listOfNotNull(entry.category?.takeIf { it == "enforced-platform" })
                problem("DEPENDENCY_SEMANTICS", "$name ${entry.coordinate ?: entry.project.orEmpty()} uses ${issues.joinToString()}.",
                    "Review the original declaration, resolution constraints and resolved graph.")
            }
            val target = when {
                entry.project != null -> {
                    val local = eligible[entry.project]
                    if (local == null) {
                        problem("UNKNOWN_PROJECT", "$name references ${entry.project}.", "Convert the missing product or supply an external dependency.")
                        return@deps null
                    }
                    DependencyTarget.Local(local.dir)
                }
                // Kotlin's Gradle plugin supplies a constraint for an unversioned stdlib.
                // The raw notation has no version in KTC, even in a compile-only scope.
                entry.coordinate == "org.jetbrains.kotlin:kotlin-stdlib" && p.kotlinVersion != null ->
                    DependencyTarget.External("${entry.coordinate}:${p.kotlinVersion}", null)
                entry.coordinate != null -> DependencyTarget.External(entry.coordinate, entry.alias?.takeIf { hints.catalog != null })
                else -> {
                    if (entry.issues.isEmpty()) problem("MISSING_DEPENDENCY", "No target for $name.", "Inspect this dependency manually.")
                    return@deps null
                }
            }
            Dependency(facet, scope, exported && !name.startsWith("testFixtures"),
                entry.category in setOf("platform", "enforced-platform"), target)
        }.distinct()
        val implicitVersion = p.dependencies.mapNotNull { it.coordinate }.firstOrNull {
            it.startsWith("org.jetbrains.kotlin:kotlin-stdlib:")
        }?.substringAfterLast(':')
        val roots = if (kind == Kind.MULTIPLATFORM) mergeSharedRoots(p, sources, facets, groups, platforms)
            else sources.distinct()
        Module(p.path, p.dir, p.file, kind, platforms, groups, roots, dependencies,
            p.kotlinVersion ?: implicitVersion, p.compiler, p.commonCompiler, p.testCompiler, p.jvm, p.android,
            p.repositories, p.plugins.toSet(), p.publication, p.commonTestOptIns)
    }
    return Build(modules, diagnostics.distinct())
}

// A Gradle build may add one physical directory independently to several leaf source sets.
// Render that directory once, on a fragment with exactly the same members.
private fun mergeSharedRoots(
    project: GradleProject,
    roots: List<SourceRoot>,
    facets: Map<String, Facet>,
    aliases: MutableMap<String, List<String>>,
    platforms: List<String>,
): List<SourceRoot> {
    val members = project.sources.mapNotNull { source ->
        val platform = facets[source.name]?.platform ?: return@mapNotNull null
        if (source.targets.isEmpty()) return@mapNotNull null
        platform to source.targets.filter { it in platforms }.distinct().sorted()
    }.toMap()
    return roots.distinct().groupBy { Triple(it.path, it.kind, it.facet.test) }.values.map { shared ->
        val first = shared.first()
        if (shared.size == 1) return@map first
        val targets = shared.flatMap { root ->
            val name = root.facet.platform
            if (name == null) platforms else members[name] ?: listOf(name)
        }.distinct().sorted()
        val group = when {
            targets == platforms -> null
            targets.size == 1 -> targets.single()
            else -> {
                val known = members.entries.firstOrNull { it.key in platformGroups && it.value == targets }?.key
                    ?: aliases.entries.firstOrNull { it.value == targets }?.key
                known ?: run {
                    val hint = first.path.substringAfterLast('@', "")
                    val preferred = hint.takeIf { it.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*")) }
                        ?: "shared" + targets.joinToString("") { it.replaceFirstChar(Char::uppercase) }
                    var alias = preferred
                    var suffix = 2
                    while (alias in aliases || alias in platformGroups || alias in supported || alias == "common")
                        alias = preferred + suffix++
                    aliases[alias] = targets
                    alias
                }
            }
        }
        first.copy(facet = first.facet.copy(platform = group))
    }
}

private fun configuration(name: String, facets: Map<String, Facet>): Triple<Facet, Scope, Boolean>? {
    if (name.startsWith("ksp")) {
        val qualifier = name.removePrefix("ksp").replaceFirstChar { it.lowercase() }
        val facet = if (qualifier.isEmpty()) Facet() else facets[qualifier] ?: facets[qualifier + "Main"] ?: return null
        return Triple(facet, Scope.KSP, false)
    }
    val suffix = listOf("annotationProcessor","compileOnlyApi","implementation","compileOnly","runtimeOnly","api","compile","runtime")
        .firstOrNull { name == it || name.endsWith(it.replaceFirstChar { c -> c.uppercase() }) } ?: return null
    val owner = name.dropLast(suffix.length)
    val facet = when (owner) {
        "" -> Facet()
        "test" -> Facet(test = true)
        else -> facets[owner] ?: return null
    }
    val scope = when (suffix) {
        "annotationProcessor" -> Scope.JAVA_PROCESSOR
        "compileOnly", "compileOnlyApi" -> Scope.COMPILE_ONLY
        "runtime", "runtimeOnly" -> Scope.RUNTIME_ONLY
        else -> Scope.COMPILE_AND_RUNTIME
    }
    return Triple(facet, scope, suffix in setOf("api", "compileOnlyApi", "compile"))
}
