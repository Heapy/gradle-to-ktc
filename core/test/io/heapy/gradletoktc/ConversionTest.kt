package io.heapy.gradletoktc

import io.heapy.gradletoktc.convert.*
import io.heapy.gradletoktc.model.*
import kotlin.test.*

internal val root = GradleProject(":", ".", "build.gradle.kts")
internal val lib = root.copy(plugins = listOf("java-library","org.jetbrains.kotlin.jvm"), kotlinVersion = "2.4.20",
    repositories = defaultRepositories.values.toList(), jvm = JvmOptions(21,17),
    sources = listOf(SourceSet("main", kotlin = listOf("src/main/kotlin")), SourceSet("test", kotlin = listOf("src/test/kotlin"))))
internal fun snapshot(vararg projects: GradleProject) = Snapshot(1,"9.9.3","sample",projects.toList())

class ConversionTest {
    @Test fun unsupportedTargetsCannotInvalidateTheUsablePartOfAKmpProduct() {
        val targets = listOf("jvm", "macosX64", "macosArm64", "iosArm64")
        val module = lib.copy(plugins = listOf("org.jetbrains.kotlin.multiplatform"),
            targets = targets.associateWith { it }, sources = listOf(
                SourceSet("darwinMain", targets = targets - "jvm", kotlin = listOf("darwin/src")),
                SourceSet("macosX64Main", targets = listOf("macosX64"), kotlin = listOf("legacy/src")),
            ), dependencies = listOf(Declared("macosX64MainImplementation", coordinate = "legacy:runtime:1")))
        val result = plan(snapshot(module), Hints(files = setOf("darwin/src/A.kt","legacy/src/B.kt")))
        val yaml = result.files.getValue("module.yaml")
        assertContains(yaml, "platforms: [iosArm64, jvm, macosArm64]")
        assertContains(yaml, "darwin: [iosArm64, macosArm64]")
        assertFalse("legacy:runtime" in yaml || "macosX64" in yaml)
        assertEquals(listOf(Copy("darwin/src/A.kt", "src@darwin/A.kt")), result.report.copies)
        assertTrue(result.report.diagnostics.any { it.code == "KMP_TARGETS" && it.severity == Severity.blocking })
        assertTrue(result.report.diagnostics.any { it.code == "CUSTOM_SOURCE_SET" })
    }

    @Test fun sharedTestOptInsStayVisibleToNativeAndJs() {
        val module = lib.copy(plugins = listOf("org.jetbrains.kotlin.multiplatform"),
            targets = listOf("jvm","macosArm64","js").associateWith { it },
            commonTestOptIns = listOf("lib.Internal"),
            testCompiler = CompilerOptions(optIns = listOf("lib.Internal", "lib.JvmOnly")))
        val yaml = plan(snapshot(module), Hints()).files.getValue("module.yaml")
        assertContains(yaml, "test-settings:\n  kotlin:\n    optIns:\n      - lib.Internal")
        assertContains(yaml, "test-settings@jvm:\n  kotlin:\n    optIns:\n      - lib.JvmOnly")
        assertEquals(1, yaml.lines().count { "lib.Internal" in it })
    }

    @Test fun defaultJvmTestCannotCoverUnportedInputsOrExtraTargets() {
        val module = lib.copy(jvm = JvmOptions(target = 8, additionalTestTargets = listOf("jdk8", "jdk11"),
            localTestProperties = listOf("wasm.test.binaries"), testProperties = mapOf("mode" to "test")))
        val result = plan(snapshot(module), Hints())
        val yaml = result.files.getValue("module.yaml")
        assertContains(yaml, "mode: test")
        assertFalse("wasm.test.binaries" in yaml)
        val blocking = result.report.diagnostics.filter { it.severity == Severity.blocking }.map { it.code }
        assertContains(blocking, "TEST_TARGETS")
        assertContains(blocking, "TEST_INPUT_PATH")
    }

    @Test fun androidSourceSetsInKmpStayOffTheCommonClasspath() {
        val android = listOf("src/androidMain/kotlin")
        val project = lib.copy(plugins = listOf("org.jetbrains.kotlin.multiplatform", "com.android.library"),
            android = Android(namespace = "example"), targets = mapOf("android" to "android", "jvm" to "jvm"),
            sources = listOf(
                SourceSet("commonMain", kotlin = listOf("src/commonMain/kotlin")),
                SourceSet("androidMain", targets = listOf("android"), kotlin = android),
                SourceSet("main", kotlin = android, manifest = "src/androidMain/AndroidManifest.xml"),
                SourceSet("test", kotlin = listOf("src/androidUnitTest/kotlin")),
            ))
        val input = setOf("src/commonMain/kotlin/Config.kt", "src/androidMain/kotlin/Config.kt",
            "src/androidMain/AndroidManifest.xml", "src/androidUnitTest/kotlin/ConfigTest.kt")
        val result = plan(snapshot(project), Hints(files = input))
        assertEquals(setOf("src/Config.kt", "src@android/Config.kt", "src@android/AndroidManifest.xml",
            "test@android/ConfigTest.kt"), result.report.copies.map { it.to }.toSet())
        assertFalse(result.report.diagnostics.any { it.code == "SOURCE_COLLISION" })
    }

    @Test fun keepsTheKotlinJvmModuleNameAndVersionOfUnpinnedStdlib() {
        val project = lib.copy(jvm = JvmOptions(target = 8, testTarget = 17, moduleName = "io.heapy:demo"),
            dependencies = listOf(Declared("compileOnly", coordinate = "org.jetbrains.kotlin:kotlin-stdlib")))
        val yaml = plan(snapshot(project), Hints()).files.getValue("module.yaml")
        assertContains(yaml, "\"-module-name=io.heapy:demo\"")
        assertContains(yaml, "test-settings:\n  jvm:\n    release: 17")
        assertContains(yaml, "org.jetbrains.kotlin:kotlin-stdlib:2.4.20: compile-only")
        val explicit = project.copy(compiler = CompilerOptions(args = listOf("-module-name=custom")))
        assertFalse("io.heapy:demo" in plan(snapshot(explicit), Hints()).files.getValue("module.yaml"))
        val strict = plan(snapshot(project.copy(compiler = CompilerOptions(warningsAsErrors = true))), Hints())
        assertContains(strict.files.getValue("module.yaml"), "allWarningsAsErrors: true")
        assertFalse("-module-name" in strict.files.getValue("module.yaml"))
        assertTrue(strict.report.diagnostics.any { it.code == "KOTLIN_MODULE_NAME" })
    }

    @Test fun kmpSeparatesJvmOnlyReflectionAndTheTestBytecodeRelease() {
        val module = lib.copy(plugins = listOf("org.jetbrains.kotlin.multiplatform"),
            targets = mapOf("jvm" to "jvm", "js" to "js", "wasmJs" to "wasmJs"),
            jvm = JvmOptions(target = 8), sources = listOf(SourceSet("commonMain")),
            compiler = CompilerOptions(args = listOf("-Xjdk-release=8")),
            testCompiler = CompilerOptions(args = listOf("-Xjdk-release=17", "-opt-in=example.DelicateApi")),
            dependencies = listOf(Declared("commonMainImplementation",
                coordinate = "org.jetbrains.kotlin:kotlin-reflect:2.5.0", alias = "kotlin.reflect")))
        val result = plan(snapshot(module), Hints("gradle/libs.versions.toml"))
        val yaml = result.files.getValue("module.yaml")
        assertContains(yaml, "settings:\n  jvm:\n    release: 8")
        assertContains(yaml, "test-settings:\n  jvm:\n    release: 17")
        assertContains(yaml, "test-settings@jvm:\n  kotlin:\n    freeCompilerArgs:")
        assertFalse("-Xjdk-release" in yaml)
        assertContains(yaml, "dependencies@jvm:\n  - \$libs.kotlin.reflect")
        assertTrue(result.report.diagnostics.any { it.code == "REFLECTION_SCOPE" })
    }

    @Test fun legacyJdksKeepTheirBytecodeTargetOnASupportedBuildJdk() {
        for (jdk in listOf(8, 11)) {
            val result = plan(snapshot(lib.copy(jvm = JvmOptions(jdk = jdk))), Hints())
            val yaml = result.files.getValue("module.yaml")
            assertContains(yaml, "jdk:\n      version: 17")
            assertContains(yaml, "release: $jdk")
            assertTrue(result.report.diagnostics.any { it.code == "LEGACY_JDK" })
        }
        val target = plan(snapshot(lib.copy(jvm = JvmOptions(jdk = 11, release = 8))), Hints())
        assertContains(target.files.getValue("module.yaml"), "release: 8")
    }

    @Test fun junitSuiteImportsTheMatchingBomForItsVersionlessLauncher() {
        val project = lib.copy(dependencies = listOf(
            Declared("testImplementation", coordinate = "org.junit.jupiter:junit-jupiter:6.1.0", alias = "jupiter"),
            Declared("testRuntimeOnly", coordinate = "org.junit.platform:junit-platform-launcher"),
        ))
        fun yaml(p: GradleProject) = plan(snapshot(p), Hints("gradle/libs.versions.toml")).files.getValue("module.yaml")
        val module = yaml(project)
        assertContains(module, "test-dependencies:\n  - bom: org.junit:junit-bom:6.1.0")
        assertContains(module, "org.junit.platform:junit-platform-launcher: runtime-only")
        val explicit = project.copy(dependencies = project.dependencies +
            Declared("testImplementation", coordinate = "org.junit:junit-bom:6.1.1", category = "platform"))
        assertFalse("junit-bom:6.1.0" in yaml(explicit))
        assertFalse("junit-bom" in yaml(project.copy(dependencies = project.dependencies.take(1))))
    }

    @Test fun localTestFixturesStayTestOnlyAndDoNotCreateACycle() {
        val module = lib.copy(plugins = lib.plugins + "java-test-fixtures",
            sources = lib.sources + SourceSet("testFixtures", kotlin = listOf("src/testFixtures/kotlin")),
            dependencies = listOf(
                Declared("testImplementation", project = ":", issues = listOf("capability selection")),
                Declared("testFixturesApi", project = ":"),
                Declared("testFixturesImplementation", coordinate = "g:helpers:1"),
                Declared("testFixturesApi", coordinate = "g:other:2"),
            ))
        val result = plan(snapshot(module), Hints(files = setOf("src/testFixtures/kotlin/p/Contract.kt",
            "src/test/kotlin/p/ImplementationTest.kt", "src/main/kotlin/p/App.kt")))
        val yaml = result.files.getValue("module.yaml")
        assertContains(yaml, "test-dependencies:\n  - g:helpers:1\n  - g:other:2")
        assertFalse("//" in yaml)
        assertTrue(Copy("src/testFixtures/kotlin/p/Contract.kt","test/p/Contract.kt") in result.report.copies)
        assertTrue(result.report.diagnostics.any { it.code == "PLUGIN_REVIEW" && it.severity == Severity.blocking })
        assertFalse(result.report.diagnostics.any { it.code in setOf("CUSTOM_SOURCE_SET", "CUSTOM_CONFIGURATION") })
        val unrelated = plan(snapshot(lib.copy(dependencies = listOf(Declared("implementation", project = ":")))), Hints())
        assertTrue(unrelated.report.diagnostics.any { it.code == "SELF_DEPENDENCY" })
    }

    @Test fun physicalDirectoriesAndCommonTemplate() {
        val app = lib.copy(path = ":app", dir = "app", file = "app/build.gradle.kts",
            plugins = lib.plugins + "application", jvm = lib.jvm.copy(mainClass = "example.MainKt"),
            dependencies = listOf(Declared("implementation",project = ":core")))
        val core = lib.copy(path = ":core", dir = "libs/messages", file = "libs/messages/build.gradle.kts",
            dependencies = listOf(
                Declared("api",coordinate = "g:api:1",alias = "example.api"),
                Declared("compileOnlyApi",coordinate = "g:processor:2"),
                Declared("runtimeOnly",coordinate = "g:runtime:3"),
                Declared("implementation",coordinate = "g:bom:1",category = "platform"),
                Declared("testImplementation",coordinate = "g:test"),
            ))
        val result = plan(snapshot(root,core,app), Hints("gradle/libs.versions.toml"))
        assertEquals(emptyList(), result.report.diagnostics)
        assertEquals(mapOf(
            "project.yaml" to "modules:\n  - app\n  - libs/messages\n",
            "common.module-template.yaml" to """
                settings:
                  jvm:
                    jdk:
                      version: 21
                    release: 17
                  kotlin:
                    version: 2.4.20
            """.trimIndent() + "\n",
            "app/module.yaml" to """
                product: jvm/app
                layout: maven-like

                apply:
                  - //common.module-template.yaml

                settings:
                  jvm:
                    mainClass: example.MainKt

                dependencies:
                  - //libs/messages
            """.trimIndent() + "\n",
            "libs/messages/module.yaml" to $$"""
                product: jvm/lib
                layout: maven-like

                apply:
                  - //common.module-template.yaml

                dependencies:
                  - $libs.example.api: exported
                  - g:processor:2:
                      scope: compile-only
                      exported: true
                  - g:runtime:3: runtime-only
                  - bom: g:bom:1

                test-dependencies:
                  - g:test
            """.trimIndent() + "\n",
        ), result.files)
        assertEquals(result, plan(snapshot(app,root,core), Hints("gradle/libs.versions.toml")))
    }

    @Test fun aPhysicalDirectorySharedBySeveralTargetsKeepsEveryOwner() {
        val native = listOf("iosArm64", "linuxX64", "macosArm64")
        val targets = native + listOf("android", "jvm")
        val project = lib.copy(plugins = listOf("org.jetbrains.kotlin.multiplatform"),
            targets = targets.associateWith { it }, sources =
                native.map { SourceSet(it + "Main", targets = listOf(it), kotlin = listOf("src@native")) } + listOf(
                    SourceSet("nativeMain", targets = native),
                    SourceSet("jvmTest", targets = listOf("jvm"), kotlin = listOf("test@jvmAndAndroid")),
                    SourceSet("androidHostTest", targets = listOf("android"), kotlin = listOf("test@jvmAndAndroid")),
                ))
        val files = setOf("src@native/io/Native.kt", "test@jvmAndAndroid/io/SharedTest.kt")
        val result = plan(snapshot(project), Hints(files = files))
        assertEquals(files.sorted().map { Copy(it,it) }, result.report.copies)
        assertContains(result.files.getValue("module.yaml"), "jvmAndAndroid: [android, jvm]")
        assertFalse("native: [" in result.files.getValue("module.yaml"))
    }

    @Test fun kmpQualifiedSourcesAndDependencies() {
        val project = lib.copy(plugins = listOf("org.jetbrains.kotlin.multiplatform"),
            targets = mapOf("desktop" to "jvm","iosArm64" to "iosArm64","linuxX64" to "linuxX64"),
            sources = listOf(
                SourceSet("commonMain", kotlin = listOf("src/commonMain/kotlin")),
                SourceSet("desktopTest", kotlin = listOf("src/desktopTest/kotlin")),
                SourceSet("sharedMain", targets = listOf("jvm","iosArm64"), resources = listOf("src/sharedMain/resources")),
            ), dependencies = listOf(Declared("desktopTestImplementation",coordinate = "g:test:1"),
                Declared("sharedMainApi",coordinate = "g:shared:1")))
        val result = plan(snapshot(project), Hints(files = setOf("src/commonMain/kotlin/Foo.kt",
            "src/desktopTest/kotlin/FooTest.kt","src/sharedMain/resources/layout/view.xml")))
        assertEquals(listOf(Copy("src/sharedMain/resources/layout/view.xml","resources@shared/layout/view.xml"),
            Copy("src/commonMain/kotlin/Foo.kt","src/Foo.kt"), Copy("src/desktopTest/kotlin/FooTest.kt","test@jvm/FooTest.kt")), result.report.copies)
        assertEquals("""
            product:
              type: kmp/lib
              platforms: [iosArm64, jvm, linuxX64]

            aliases:
              - shared: [iosArm64, jvm]

            settings:
              jvm:
                jdk:
                  version: 21
                release: 17
              kotlin:
                version: 2.4.20

            dependencies@shared:
              - g:shared:1: exported

            test-dependencies@jvm:
              - g:test:1
        """.trimIndent() + "\n", result.files.getValue("module.yaml"))
    }

    @Test fun androidIdentityAndSettings() {
        val module = lib.copy(plugins = listOf("com.android.application","org.jetbrains.kotlin.plugin.serialization"),
            android = Android("com.example.app","com.example.play",24,36,37,2,3,"1.0"),
            sources = listOf(SourceSet("main", manifest = "src/main/AndroidManifest.xml",res = listOf("src/main/res"))),
            dependencies = listOf(Declared("implementation",coordinate="org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")))
        val result = interpret(normalize(snapshot(module),Hints()), Hints(files = setOf("src/main/AndroidManifest.xml","src/main/res/values/strings.xml")))
        val settings = result.modules.single().settings
        assertEquals(Value.Text("com.example.play"),settings["settings.android.applicationId"])
        assertEquals(Value.Text("com.example.app"),settings["settings.android.namespace"])
        assertEquals(Value.Number(2),settings["settings.android.compileSdk.minorApiLevel"])
        assertEquals(Value.Text("1.11.0"),settings["settings.kotlin.serialization.version"])
        assertEquals(listOf("res/values/strings.xml","src/AndroidManifest.xml"),result.modules.single().copies.map { it.to })
    }

    @Test fun capturesUnsupportedSemanticsInsteadOfDroppingThem() {
        val module = lib.copy(kotlinVersion = "1.9.25",plugins = lib.plugins + "org.jetbrains.dokka",
            dependencies = listOf(Declared("implementation", project = ":missing"),
                Declared("localRuntime",coordinate = "foo:bar:2"),
                Declared("compileOnly",issues = listOf("file dependency"))),
            generators = listOf(Generator("generateApi",listOf("build/generated"))))
        val report = plan(snapshot(module), Hints()).report
        assertTrue(report.blocked)
        assertEquals(setOf("CUSTOM_CODE_GENERATION","PLUGIN_REVIEW","UNKNOWN_PROJECT","CUSTOM_CONFIGURATION",
            "DEPENDENCY_SEMANTICS","KOTLIN_VERSION"),report.diagnostics.map { it.code }.toSet())
        assertEquals("generateApi",report.diagnostics.first().task)
    }

    @Test fun rejectsUnsafeOrAmbiguousSnapshots() {
        listOf(snapshot(lib).copy(schema = 2), snapshot(lib,lib), snapshot(root,lib.copy(path = ":x",dir = "../outside")),
            snapshot(root,lib.copy(path = ":x",dir = "/tmp")),snapshot(root,lib.copy(path = ":x", dir = "lib/*")),
            snapshot(lib.copy(file = ".git/config"))).forEach {
            assertFailsWith<IllegalArgumentException> { normalize(it, Hints()) }
        }
        assertTrue(plan(snapshot(root),Hints()).report.blocked)
    }

    @Test fun customSourceCollisionIsBlocking() {
        val m = lib.copy(sources = listOf(SourceSet("main",kotlin = listOf("a","b"))))
        val report = plan(snapshot(m), Hints(files = setOf("a/App.kt","b/App.kt"))).report
        assertEquals("SOURCE_COLLISION", report.diagnostics.single().code)
        assertEquals(emptyList(),report.copies)
    }

    @Test fun pluginCompilerAndScopeMapping() {
        val module = lib.copy(plugins = lib.plugins + listOf("com.google.devtools.ksp", "org.jetbrains.compose"),
            dependencies = listOf(Declared("ksp",coordinate = "g:processor:1"), Declared("implementation",coordinate = "org.jetbrains.compose.runtime:runtime:1.12.0")),
            compiler = CompilerOptions(language = "2.3", warningsAsErrors = true, optIns = listOf("foo.Flag"), args = listOf("-Xjdk-release=17")),
            testCompiler = CompilerOptions(language = "2.3", optIns = listOf("foo.Flag","foo.Test")))
        val target = interpret(normalize(snapshot(module),Hints()),Hints()).modules.single()
        assertEquals(Value.Items(listOf("g:processor:1")),target.settings["settings.kotlin.ksp.processors"])
        assertEquals(Value.Text("1.12.0"),target.settings["settings.compose.version"])
        assertEquals(Value.Flag(false),target.settings["test-settings.kotlin.allWarningsAsErrors"])
        assertEquals(Value.Items(listOf("foo.Test")),target.settings["test-settings.kotlin.optIns"])
        assertNull(target.settings["settings.kotlin.freeCompilerArgs"])
    }
}
