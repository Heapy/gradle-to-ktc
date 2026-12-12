package io.heapy.gradletoktc.convert

import io.heapy.gradletoktc.model.*

internal sealed interface Value {
    data class Text(val text: String) : Value
    data class Flag(val boolean: Boolean) : Value
    data class Number(val int: Int) : Value
    data class Items(val items: List<String>) : Value
    data class Properties(val entries: Map<String, String>) : Value
}
internal typealias Settings = Map<String, Value>
internal data class KtcModule(
    val source: Module,
    val product: String,
    val mavenLayout: Boolean,
    val settings: Settings,
    val dependencies: List<Dependency>,
    val repositories: List<String>,
    val copies: List<Copy>,
)
internal data class KtcProject(val modules: List<KtcModule>, val common: Settings, val diagnostics: List<Diagnostic>)

internal val defaultRepositories = mapOf(
    "mavenCentral" to "https://repo1.maven.org/maven2",
    "mavenGoogle" to "https://maven.google.com",
)

internal fun interpret(build: Build, hints: Hints): KtcProject {
    val diagnostics = build.diagnostics.toMutableList()
    val modules = build.modules.map { m ->
        fun report(code: String, message: String, suggestion: String, severity: Severity = Severity.warning) {
            diagnostics += Diagnostic(m.id, severity, code, m.buildFile, message, suggestion)
        }
        val product = when (m.kind) {
            Kind.JVM_APPLICATION -> "jvm/app"
            Kind.JVM_LIBRARY -> "jvm/lib"
            Kind.ANDROID_APPLICATION -> "android/app"
            Kind.MULTIPLATFORM, Kind.ANDROID_LIBRARY -> "kmp/lib"
        }
        val repos = m.repositories.mapNotNull { url ->
            when (url) {
                "https://repo.maven.apache.org/maven2", "https://repo1.maven.org/maven2" -> "mavenCentral"
                "https://dl.google.com/dl/android/maven2", "https://maven.google.com" -> "mavenGoogle"
                "mavenLocal" -> url
                else -> if (url.startsWith("https://") && url.none { it in "@?#" }) url else {
                    report("REPOSITORY", "A repository cannot be translated without manual configuration.",
                        "Add an HTTPS mirror or local repository and supply credentials separately.", Severity.blocking)
                    null
                }
            }
        }.distinct()
        val settings = linkedMapOf<String, Value>()
        fun text(key: String, value: String?) { if (!value.isNullOrBlank()) settings[key] = Value.Text(value) }
        fun flag(key: String, enabled: Boolean) { if (enabled) settings[key] = Value.Flag(true) }
        fun number(key: String, n: Int?) { if (n != null) settings[key] = Value.Number(n) }
        fun items(key: String, list: List<String>) { if (list.isNotEmpty()) settings[key] = Value.Items(list) }
        val version = m.kotlin
        if (version != null && !supportedCompiler(version)) {
            report("KOTLIN_VERSION", "KTC $TARGET cannot preserve Kotlin $version directly.",
                "Choose a supported compiler (at least 2.2.20) and verify language and binary compatibility.", Severity.blocking)
        } else text("settings.kotlin.version", version)
        if (version == null && "java" !in m.plugins)
            report("UNKNOWN_KOTLIN_VERSION", "No Kotlin compiler version was reported.", "Check the KTC compiler default against the Gradle compiler.")
        val jvm = m.jvm
        if (jvm.additionalTestTargets.isNotEmpty())
            report("TEST_TARGETS", "Additional JVM test targets: ${jvm.additionalTestTargets.joinToString()}.",
                "Port their toolchains and check each target separately. The default test task covers only one runtime.", Severity.blocking)
        if (jvm.localTestProperties.isNotEmpty())
            report("TEST_INPUT_PATH", "Test properties reference local files: ${jvm.localTestProperties.joinToString()}.",
                "Recreate the input files and set portable paths. The original machine paths were withheld.", Severity.blocking)
        if (product == "jvm/app") {
            if (jvm.mainClass.isNullOrBlank()) report("APPLICATION_MAIN_CLASS", "No explicit application entry point.",
                "Supply settings.jvm.mainClass and check both start scripts.", Severity.blocking)
            jvm.distribution?.let { dist ->
                flag("plugins.application.enabled", true)
                text("plugins.application.applicationName", dist.applicationName)
                text("plugins.application.distributionName", dist.name)
                items("plugins.application.defaultJvmArgs", dist.defaultJvmArgs)
                if (listOf(dist.applicationName, dist.name).any { !it.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*")) || it.endsWith('.') })
                    report("DISTRIBUTION_NAME", "The distribution uses a nonportable name.",
                        "Set portable application and distribution names and adjust any consumers.", Severity.blocking)
            }
        }
        fun CompilerOptions.jdkRelease() = args.lastOrNull { it.startsWith("-Xjdk-release=") }
            ?.substringAfter('=')?.toIntOrNull()
        val release = jvm.release ?: m.compiler.jdkRelease() ?: jvm.target ?: jvm.jdk?.takeIf { it < 17 }
        val testRelease = m.testCompiler?.jdkRelease() ?: jvm.testTarget?.takeIf { it != jvm.target }
        fun compiler(prefix: String, options: CompilerOptions, base: CompilerOptions? = null, jvmModule: String? = null) {
            val key = "$prefix.kotlin"
            if (options.language != base?.language) text("$key.languageVersion", options.language)
            if (options.api != base?.api) text("$key.apiVersion", options.api)
            fun bool(field: String, current: Boolean, inherited: Boolean?) {
                if (current != (inherited ?: false)) settings["$key.$field"] = Value.Flag(current)
            }
            bool("allWarningsAsErrors", options.warningsAsErrors, base?.warningsAsErrors)
            bool("suppressWarnings", options.suppressWarnings, base?.suppressWarnings)
            bool("progressiveMode", options.progressive, base?.progressive)
            if (options.javaParameters || base?.javaParameters == true) {
                if (options.javaParameters != (base?.javaParameters ?: false))
                    settings["$prefix.jvm.storeParameterNames"] = Value.Flag(options.javaParameters)
            }
            val extraArgs = options.args - base?.args.orEmpty().toSet()
            val explicit = extraArgs.firstOrNull { it.startsWith("-Xexplicit-api=") }?.substringAfter('=')
            if (explicit in setOf("strict", "warning")) text("$key.explicitApi", explicit)
            val inherited = base?.optIns.orEmpty() + if (prefix == "test-settings@jvm") m.commonTestOptIns else emptyList()
            items("$key.optIns", options.optIns - inherited.toSet())
            val effectiveRelease = if (prefix.startsWith("test-")) testRelease ?: release else release
            val flags = extraArgs.filterNot { it == "-Xjdk-release=$effectiveRelease" ||
                it in setOf("-Xexplicit-api=strict", "-Xexplicit-api=warning") }
            // The Kotlin module name is part of the metadata path and the JVM names of internal members.
            val moduleName = jvmModule?.takeIf {
                it.matches(Regex("[A-Za-z0-9._:-]+")) &&
                    options.args.none { flag -> flag == "-module-name" || flag.startsWith("-module-name=") }
            }
            // KTC passes its inferred name first. With -Werror the compiler rejects a
            // second value, so leave a diagnostic instead of disabling strict checks.
            if (moduleName != null && options.warningsAsErrors)
                report("KOTLIN_MODULE_NAME", "KTC infers its own module name instead of $moduleName.",
                    "Compare Kotlin metadata and mangled JVM methods. A duplicate -module-name fails under -Werror.")
            items("$key.freeCompilerArgs", if (moduleName == null || options.warningsAsErrors) flags
                else flags + "-module-name=$moduleName")
            if (base != null && prefix.startsWith("test-") && !options.args.containsAll(base.args.filterNot {
                it.startsWith("-Xexplicit-api") || it == "-Xjdk-release=$release"
            }))
                report("TEST_ARGUMENTS", "Test compiler arguments remove production flags.", "Check merged test-settings.")
        }
        val compilerSection = if (m.kind == Kind.MULTIPLATFORM && "jvm" in m.platforms) "settings@jvm" else "settings"
        m.commonCompiler?.let { compiler("settings", it) }
        compiler(compilerSection, m.compiler, m.commonCompiler, jvm.moduleName)
        m.testCompiler?.let { compiler("test-$compilerSection", it, m.compiler) }
        if (m.commonTestOptIns.isNotEmpty()) {
            val key = "test-settings.kotlin.optIns"
            items(key, (m.commonTestOptIns + (settings[key] as? Value.Items)?.items.orEmpty()).distinct())
        }
        if ("jvm" in m.platforms || "android" in m.platforms) {
            // Building with KTC needs JDK 17+, independently of the library's bytecode target.
            number("settings.jvm.jdk.version", jvm.jdk?.coerceAtLeast(17))
            if (jvm.jdk != null && jvm.jdk < 17) {
                report("LEGACY_JDK", "Gradle uses JDK ${jvm.jdk}. KTC uses JDK 17 with release $release.",
                    "Run compatibility tests on the original JDK and check vendor-specific behavior.")
            }
            number("settings.jvm.release", release)
            if (testRelease != null && testRelease != release) number("test-settings.jvm.release", testRelease)
            if (product == "jvm/app") text("settings.jvm.mainClass", jvm.mainClass)
            items("settings.java.freeCompilerArgs", jvm.javaArgs.filterNot { it == "-parameters" })
            flag("settings.jvm.storeParameterNames", "-parameters" in jvm.javaArgs)
            items("settings.jvm.test.freeJvmArgs", jvm.testArgs)
            if (jvm.testProperties.isNotEmpty()) settings["settings.jvm.test.systemProperties"] = Value.Properties(jvm.testProperties)
        }
        val external = m.dependencies.mapNotNull { (it.target as? DependencyTarget.External)?.coordinate }
        val junit4 = jvm.testFramework == "JUnitOptions" ||
            (jvm.testFramework == null && external.any { it.startsWith("junit:junit:") || it.substringBeforeLast(':') == "org.jetbrains.kotlin:kotlin-test-junit" })
        if (junit4) text("settings.junit", "junit-4")
        if (jvm.testFramework?.contains("TestNG") == true)
            report("TEST_ENGINE", "TestNG requires a custom runner.", "Port the test engine and verify the executed methods.", Severity.blocking)
        fun technology(key: String, group: String? = null) {
            val versions = group?.let { prefix -> external.filter { it.startsWith(prefix) && it.count { c -> c == ':' } == 2 }
                .map { it.substringAfterLast(':') }.distinct() }.orEmpty()
            if (versions.size == 1) {
                flag("settings.$key.enabled", true)
                text("settings.$key.version", versions.first())
            } else {
                text("settings.$key", "enabled")
                if (group != null) report("TECHNOLOGY_VERSION", "No unambiguous $key dependency version.",
                    "Check the plugin and runtime versions in the effective KTC settings.")
            }
        }
        if ("org.jetbrains.kotlin.plugin.serialization" in m.plugins)
            technology("kotlin.serialization", "org.jetbrains.kotlinx:kotlinx-serialization-")
        if (m.android?.compose == true || m.plugins.any { it in setOf("org.jetbrains.compose","org.jetbrains.kotlin.plugin.compose") })
            technology("compose", "org.jetbrains.compose.")
        if ("io.ktor.plugin" in m.plugins) technology("ktor", "io.ktor:")
        if ("org.springframework.boot" in m.plugins) technology("springBoot", "org.springframework.boot:")
        if ("org.jetbrains.kotlin.plugin.lombok" in m.plugins) technology("lombok", "org.projectlombok:lombok:")
        if ("org.jetbrains.kotlinx.rpc.plugin" in m.plugins) technology("kotlin.rpc", "org.jetbrains.kotlinx:kotlinx-rpc-")
        if ("org.jetbrains.kotlin.plugin.power-assert" in m.plugins) technology("kotlin.powerAssert")
        if ("org.jetbrains.kotlin.plugin.parcelize" in m.plugins) technology("android.parcelize")
        m.android?.let { a ->
            text("settings.android.applicationId", a.applicationId)
            text("settings.android.namespace", a.namespace)
            number("settings.android.minSdk", a.minSdk)
            number("settings.android.targetSdk", a.targetSdk)
            if (a.compileSdkMinor != null) {
                number("settings.android.compileSdk.apiLevel", a.compileSdk)
                number("settings.android.compileSdk.minorApiLevel", a.compileSdkMinor)
            } else number("settings.android.compileSdk", a.compileSdk)
            number("settings.android.versionCode", a.versionCode)
            text("settings.android.versionName", a.versionName)
            if (a.desugaring) technology("android.desugaring")
            items("settings.android.abiFilters", a.abiFilters)
        }
        m.publication?.let { pub ->
            if (product.endsWith("/lib")) {
                flag("settings.publishing.enabled", true)
                text("settings.publishing.group", pub.group)
                text("settings.publishing.artifactId", pub.artifact)
                text("settings.publishing.version", pub.version)
                settings["settings.publishing.publishSources"] = Value.Flag(pub.sources)
                flag("settings.publishing.signArtifacts", "signing" in m.plugins)
            }
        }
        val processors = mapOf(Scope.KSP to "kotlin.ksp", Scope.JAVA_PROCESSOR to "java.annotationProcessing")
        for ((scope, field) in processors) {
            m.dependencies.filter { it.scope == scope }.groupBy { it.facet }.forEach { (facet, dependencies) ->
                items("${facet.section("settings")}.$field.processors", dependencies.map { it.target.notation() })
            }
        }
        if ("com.google.devtools.ksp" in m.plugins)
            report("KSP_OPTIONS", "KSP processors were mapped where possible.", "Check the KSP2 version, processor arguments and generated files.")
        val kotlinTest = if (junit4) "kotlin-test-junit" else "kotlin-test-junit5"
        val dependencies = m.dependencies.filterNot { d ->
            val coord = (d.target as? DependencyTarget.External)?.coordinate
            val implicit = d.facet.test && !d.exported && coord in setOf(
                "org.jetbrains.kotlin:kotlin-test", "org.jetbrains.kotlin:$kotlinTest",
                "org.jetbrains.kotlin:kotlin-test:$version", "org.jetbrains.kotlin:$kotlinTest:$version",
            )
            val launcher = d.facet.test && !junit4 && coord == "org.junit.platform:junit-platform-launcher" &&
                external.any { it.startsWith("org.jetbrains.kotlin:kotlin-test") }
            d.scope in processors || implicit || launcher
        }
        val (maven, copies) = layout(m, hints.files, diagnostics)
        val scoped = dependencies.flatMap { dependency ->
            val coordinate = (dependency.target as? DependencyTarget.External)?.coordinate
            if (m.kind != Kind.MULTIPLATFORM || dependency.facet.platform != null ||
                coordinate?.substringBefore(':') != "org.jetbrains.kotlin" ||
                coordinate.substringAfter(':').substringBefore(':') != "kotlin-reflect") return@flatMap listOf(dependency)
            // Gradle allows this JVM library in commonMain. KTC validates each declared target.
            val compatible = m.platforms.filter { it in setOf("jvm", "android") }
            if (compatible.isEmpty() || compatible == m.platforms) return@flatMap listOf(dependency)
            report("REFLECTION_SCOPE", "Kotlin reflection was limited to ${compatible.joinToString()}.",
                "Check common code for JVM-only reflection APIs and test the other targets.")
            compatible.map { dependency.copy(facet = dependency.facet.copy(platform = it)) }
        }
        KtcModule(m, product, maven, settings, alignJUnitLauncher(scoped.distinct()), repos, copies)
    }
    // Only factor values shared by every product. Identity and publication settings stay local.
    val common = if (modules.size < 2) emptyMap() else modules.first().settings.filter { (key, value) ->
        (key.startsWith("settings.kotlin.") || key in setOf("settings.jvm.jdk.version", "settings.jvm.release", "settings.junit")) &&
            !key.contains(".ksp.") && modules.all { it.settings[key] == value }
    }
    return KtcProject(modules, common, diagnostics.distinct())
}

// Gradle resolves a versionless launcher through the Jupiter platform constraints. KTC needs
// the corresponding BOM explicitly. Keep the launcher in its original test runtime scope.
private fun alignJUnitLauncher(dependencies: List<Dependency>): List<Dependency> {
    val launchers = dependencies.filter {
        it.facet.test && (it.target as? DependencyTarget.External)?.coordinate == "org.junit.platform:junit-platform-launcher"
    }
    val platforms = launchers.distinctBy { it.facet }.mapNotNull { launcher ->
        val coordinates = dependencies.filter { it.facet == launcher.facet }
            .mapNotNull { (it.target as? DependencyTarget.External)?.coordinate }
        if (coordinates.any { it.startsWith("org.junit:junit-bom:") }) return@mapNotNull null
        val version = coordinates.filter { it.startsWith("org.junit.jupiter:junit-jupiter:") }
            .map { it.substringAfterLast(':') }.distinct().singleOrNull() ?: return@mapNotNull null
        if (!version.matches(Regex("""[56]\.\d+\.\d+"""))) return@mapNotNull null
        Dependency(launcher.facet, Scope.COMPILE_AND_RUNTIME, false, true,
            DependencyTarget.External("org.junit:junit-bom:$version", null))
    }
    return platforms + dependencies
}

private fun supportedCompiler(value: String): Boolean {
    val numbers = value.substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
    if (numbers.size != 3) return false
    val (major, minor, patch) = numbers
    return major > 2 || major == 2 && (minor > 2 || minor == 2 && patch >= 20)
}

internal fun Facet.section(base: String): String =
    (if (test) "test-" else "") + base + (platform?.let { "@$it" } ?: "")

internal fun DependencyTarget.notation(): String = when (this) {
    is DependencyTarget.Local -> "//" + directory.removeSuffix(".")
    is DependencyTarget.External -> catalogKey?.let { "\$libs.$it" } ?: coordinate
}
