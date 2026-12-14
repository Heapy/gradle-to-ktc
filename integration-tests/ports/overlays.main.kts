// Small, reviewable edits to pinned upstream builds. No changes to test bodies.
@file:Import("../support.main.kts")

import java.nio.file.Path
import kotlin.io.path.*

val overlays = __FILE__.toPath().toRealPath().parent / "overlays"

fun Path.replaceOnce(before: String, after: String) {
    val source = readText()
    val first = source.indexOf(before)
    require(first >= 0 && first == source.lastIndexOf(before)) { "Expected one occurrence of '$before' in $this" }
    writeText(source.replaceFirst(before, after))
}

fun addJpms(source: Path, port: Path) {
    copyTree(overlays / "jpms", port)
    val project = port / "project.yaml"
    project.replaceOnce("modules:\n", "modules:\n  - ktc-plugins/jpms\n")
    project.appendText("\nplugins:\n  - //ktc-plugins/jpms\n")
    val (module, config) = if (port.name == "kotlin-logging") {
        val resource = port / "resources@jvm/META-INF/LICENSE"
        resource.parent.createDirectories()
        (source / "LICENSE").copyTo(resource, overwrite = true)
        port / "module.yaml" to "moduleName: io.github.oshai.kotlinlogging\nrelease: 17"
    } else {
        port / "core/module.yaml" to """
            moduleName: kotlinx.collections.immutable
            release: 9
            multiRelease: true
            vendor: JetBrains
        """.trimIndent()
    }
    module.replaceOnce("\nsettings:\n", "\nplugins:\n  jpms:\n    enabled: true\n" +
        config.prependIndent("    ") + "\n\nsettings:\n")
}

fun configureLogging(port: Path) {
    val module = port / "module.yaml"
    // Compile the descriptor separately with javac --patch-module after Kotlin compilation.
    (port / "jpms").createDirectory()
    (port / "src@jvm/module-info.java").moveTo(port / "jpms/module-info.java")
    module.replaceOnce("    apiVersion: \"2.0\"", "    version: 2.2.20\n    apiVersion: \"2.0\"")
    module.replaceOnce("  - androidInstrumented: [android]\n", "")
    module.replaceOnce("  - jvmLogback: [jvm]\n", "")
    // KTC provides kotlin-test for each supported target.
    val provided = Regex("""(?m)^test-dependencies(?:@(js|wasmJs|wasmWasi))?:\n(?:  - org.jetbrains.kotlin:kotlin-test-[^\n]+\n)+\n?""")
    val parts = module.readText().replace(provided, "").split("\ntest-dependencies@jvmLogback:\n")
    require(parts.size == 2) { "Expected a single JVM Logback test configuration" }
    module.writeText(parts.first().trimEnd() + "\n")
    // This suite deliberately runs without the Log4j provider.
    (port / "project.yaml").writeText("modules:\n  - logback-tests\n")
    val suite = (port / "logback-tests").createDirectory()
    (port / "test@jvmLogback").moveTo(suite / "test")
    (suite / "module.yaml").writeText("""
        product: jvm/lib

        settings:
          kotlin:
            version: 2.2.20
            languageVersion: "2.0"
            apiVersion: "2.0"
          jvm:
            release: 17

        test-dependencies:
          - //
    """.trimIndent() + "\n" + parts.last().trimEnd() + "\n")
}

fun configureMockito(source: Path, port: Path) {
    (port / "mockito-kotlin/module.yaml").replaceOnce("  kotlin:\n",
        "  kotlin:\n    version: 2.2.20\n    apiVersion: \"2.1\"\n    languageVersion: \"2.1\"\n")
    // Both included Gradle builds substitute the local library.
    for (name in listOf("tests", "no-coroutine-tests")) {
        val suite = port / name
        require(!(suite / "src").exists())
        copyTree(source / name / "src", suite / "src")
        (port / "project.yaml").appendText("  - $name\n")
        val module = suite / "module.yaml"
        module.writeText("""
            product: jvm/lib
            layout: maven-like

            settings:
              junit: junit-4
              kotlin:
                version: 2.2.20
                apiVersion: "2.1"
                languageVersion: "2.1"
              jvm:
                jdk:
                  version: 17
                release: 11

            dependencies:
              - //mockito-kotlin
              - org.jetbrains.kotlin:kotlin-stdlib:2.1.20

            test-dependencies:
              - junit:junit:4.13.2
        """.trimIndent() + "\n")
        if (name == "tests") module.appendText(
            "  - com.nhaarman:expect.kt:1.0.1\n  - org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2\n"
        )
    }
}

fun applyOverlay(name: String, source: Path, port: Path) {
    val module = port / "module.yaml"
    if (name == "kotlinpoet" || name == "mockito-kotlin") {
        (overlays / "isolated/retest.main.kts").copyTo(port / "retest.main.kts")
    }
    when (name) {
        "kotlinpoet" -> {
            // Kotlin 2.5 makes the duplicate -module-name warning fatal under -Werror.
            // Relax it only here and check other warnings and Java signatures separately.
            val main = port / "kotlinpoet/module.yaml"
            main.replaceOnce("settings@jvm:\n  kotlin:\n    explicitApi: strict",
                "settings@jvm:\n  kotlin:\n    allWarningsAsErrors: false\n    explicitApi: strict")
            main.replaceOnce("      - \"-jvm-default=no-compatibility\"",
                "      - \"-jvm-default=no-compatibility\"\n      - \"-module-name=kotlinpoet-root:kotlinpoet\"")
            (port / "interop/ksp/test-processor/module.yaml").replaceOnce("test-dependencies:\n",
                "test-dependencies:\n  - javax.inject:javax.inject:1: runtime-only\n")
        }
        "mockito-kotlin" -> {
            (overlays / "isolated/JUnit4Report.java").copyTo(port / "JUnit4Report.java")
            configureMockito(source, port)
        }
        "jansi-test" -> {
            (overlays / "jansi-test/matrix.main.kts").copyTo(port / "matrix.main.kts")
            (port / "app/module.yaml").replaceOnce("    release: 8\n",
                "    release: 8\n    test:\n      junitPlatformVersion: 1.13.4\n")
        }
        "turbine" -> {
            (overlays / "turbine/web-tests.main.kts").copyTo(port / "web-tests.main.kts")
            // Per-file JS output gives CustomThrowable an anonymous name in stack traces.
            module.replaceOnce("\nrepositories:", "\ntest-settings@js:\n  kotlin:\n" +
                "    freeCompilerArgs:\n      - \"-Xir-per-file=false\"\n\nrepositories:")
        }
        "kotlinx.collections.immutable" -> {
            val core = port / "core"
            (core / "module.yaml").replaceOnce("      - \"-jvm-default=disable\"",
                "      - \"-jvm-default=disable\"\n      - \"-module-name=kotlinx-collections-immutable\"")
            (core / "jpms").createDirectory()
            (source / "core/jvmMain/java9/module-info.java").copyTo(core / "jpms/module-info.java")
            addJpms(source, port)
        }
        "kotlin-logging" -> {
            configureLogging(port)
            addJpms(source, port)
        }
        "kwasm" -> {
            copyTree(overlays / "kwasm", port)
            val project = port / "project.yaml"
            project.replaceOnce("modules:\n", "modules:\n  - ktc-plugins/stack-checks\n")
            project.replaceOnce("plugins:\n", "plugins:\n  - //ktc-plugins/stack-checks\n")
            (port / "wasm-core/module.yaml").replaceOnce("\nsettings:\n",
                "\nplugins:\n  stack-checks:\n    enabled: true\n    validatedStackChecks: false\n\nsettings:\n")
        }
        "argo-workflows-mcp" -> module.replaceOnce("  - //argo-client\n", """
            - //argo-client
            - org.jetbrains.kotlin:kotlin-reflect:2.5.0
            - org.jetbrains:annotations:26.1.0
            - org.jetbrains.kotlinx:kotlinx-datetime:0.8.0-0.6.x-compat
            - com.squareup.okio:okio:3.18.2: runtime-only
        """.trimIndent().prependIndent("  ") + "\n")
        "snowflake-mcp" -> (port / "app/module.yaml").replaceOnce("    serialization: enabled\n",
            "    serialization:\n      enabled: true\n      version: 1.9.0\n")
    }
}
