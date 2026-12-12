package io.heapy.gradletoktc

import io.heapy.gradletoktc.convert.*
import io.heapy.gradletoktc.model.*
import io.heapy.gradletoktc.runtime.*
import io.heapy.gradletoktc.verify.*
import kotlin.test.*

class ArtifactTest {
    private val empty = Evidence(emptyList(), emptyMap())

    private fun failures(before: Evidence, after: Evidence) = compare(":fixture", before, after)
        .filter { it.severity == Severity.blocking }.map { it.code }.toSet()

    @Test fun applicationTaskSettingsAndArchiveContract() {
        val app = lib.copy(plugins = lib.plugins + "application", jvm = lib.jvm.copy(
            mainClass = "example.MainKt",
            distribution = ApplicationDistribution("sample-1.0", "sample", listOf("-Dgreeting=hello world")),
        ))
        val result = plan(snapshot(app), Hints())
        assertTrue(result.distribution)
        assertEquals("modules:\n  - $APPLICATION_PLUGIN\n\nplugins:\n  - //$APPLICATION_PLUGIN\n", result.files["project.yaml"])
        val yaml = result.files.getValue("module.yaml")
        assertContains(yaml, "mainClass: example.MainKt")
        assertContains(yaml, "distributionName: sample-1.0")
        assertContains(yaml, "- \"-Dgreeting=hello world\"")
        val dist = Distribution("sample-1.0.zip", "sample-1.0.tar", "sample-1.0", listOf("bin/sample", "bin/sample.bat"),
            "example.MainKt", emptyList(), listOf(":"), mapOf("lib/dep.jar" to "aaa"), mapOf("README" to "hash"))
        val before = empty.copy(distribution = dist)
        assertEquals(setOf("DISTRIBUTION"), failures(before, empty))
        val after = dist.copy(tar = "a.tar", mainClass = "Other", libraries = mapOf("lib/dep.jar" to "bbb"), otherFiles = emptyMap())
        assertEquals(setOf("ARCHIVE_LAYOUT","DISTRIBUTION_CLASSPATH","LAUNCHER","DISTRIBUTION_CONTENT"),
            failures(before, empty.copy(distribution = after)))
    }

    @Test fun nativeEvidenceNeedsMatchingMetadataAndTarget() {
        val klib = Klib("linux_x64", "2.4.20", "2.4.0", "2.4.0", listOf("stdlib"), mapOf("demo" to listOf("hash")))
        val before = empty.copy(klibs = mapOf("linuxX64" to klib))
        assertEquals(setOf("MISSING_KLIB"), failures(before, empty))
        val after = klib.copy(target = "linux_arm64", dependencies = emptyList(), packageMetadata = emptyMap())
        assertEquals(setOf("KLIB_VERSION","KLIB_DEPENDENCIES","KLIB_METADATA"),
            failures(before, empty.copy(klibs = mapOf("linuxX64" to after))))
    }

    @Test fun apkChangesBlockEvenIfTestsPass() {
        val dump = "type string id=01\n  resource 0x7f010000 string/title\n    () \"Hello\"\n"
        val hashes = resourceHashes(dump)
        assertEquals(setOf("string/title"), hashes.keys)
        assertEquals(hashes, resourceHashes(dump.replace("7f010000","7f900030")))
        assertNotEquals(hashes, resourceHashes(dump.replace("Hello", "Bye")))
        val apk = Apk("demo.app", "7", "1.0", "24", "36", "36", listOf("application-debuggable"),
            hashes, mapOf("assets/demo.txt" to "hash"), 1)
        val before = empty.copy(apk = apk)
        assertEquals(setOf("MISSING_APK"), failures(before,empty))
        val after = apk.copy(applicationId = "demo.other", resources = emptyMap(), packagedFiles = emptyMap(), dexFiles = 0)
        assertEquals(setOf("APK_MANIFEST","APK_RESOURCES","APK_CONTENT","MISSING_DEX"), failures(before, empty.copy(apk = after)))
    }

    @Test fun libraryArchiveTracksManifestsResourcesAndClasses() {
        val aar = Aar("widget", "24", null, emptyList(), mapOf("Widget.class" to 61), emptyMap())
        val before = empty.copy(aar = aar)
        val after = aar.copy(namespace = "example", classes = emptyMap(), resources = mapOf("res/raw/a" to "aaa"))
        assertEquals(setOf("AAR_MANIFEST","AAR_CLASSES","AAR_RESOURCES"), failures(before, empty.copy(aar = after)))
        assertTrue(failures(before,empty.copy(aar = aar.copy(targetSdk = "36"))).isEmpty())
    }

    @Test fun javaAnnotationProcessorsAreSeparateFromKspAndRuntimeDependencies() {
        val p = lib.copy(dependencies = listOf(
            Declared("annotationProcessor",coordinate = "a:processor:1"),
            Declared("testAnnotationProcessor",coordinate = "a:test-processor:2"),
            Declared("ksp",coordinate = "b:generator:3"),
        ))
        val m = interpret(normalize(snapshot(p),Hints()),Hints()).modules.single()
        assertTrue(m.dependencies.isEmpty())
        assertEquals(Value.Items(listOf("a:processor:1")),m.settings["settings.java.annotationProcessing.processors"])
        assertEquals(Value.Items(listOf("a:test-processor:2")),m.settings["test-settings.java.annotationProcessing.processors"])
        assertEquals(Value.Items(listOf("b:generator:3")),m.settings["settings.kotlin.ksp.processors"])
    }

    @Test fun commonAndTargetCompilerFlagsDoNotGetDuplicated() {
        val base = CompilerOptions(warningsAsErrors = true, optIns = listOf("common.Experimental"))
        val p = lib.copy(plugins = listOf("org.jetbrains.kotlin.multiplatform"), targets = mapOf("desktop" to "jvm", "linuxX64" to "linuxX64"),
            commonCompiler = base, compiler = base.copy(optIns = base.optIns + "jvm.Experimental"))
        val settings = interpret(normalize(snapshot(p),Hints()),Hints()).modules.single().settings
        assertEquals(Value.Flag(true), settings["settings.kotlin.allWarningsAsErrors"])
        assertNull(settings["settings@jvm.kotlin.allWarningsAsErrors"])
        assertEquals(Value.Items(listOf("jvm.Experimental")), settings["settings@jvm.kotlin.optIns"])
    }

    @Test fun batchArgumentsAreQuotedWithoutDelayedExpansion() {
        val args = listOf("C:\\a b\\gradlew.bat","-I","C:\\a & b!\\init.gradle")
        val command = windowsCommand(args)
        assertEquals(listOf("cmd.exe","/d","/v:off","/s","/c"),command.take(5))
        assertEquals("\"\"C:\\a b\\gradlew.bat\" \"-I\" \"C:\\a & b!\\init.gradle\"\"",command.last())
        assertEquals("cmd.exe", windowsCommand(listOf("wrapper.cmd","build")).first())
        for (invalid in listOf("%TEMP%", "a\"b", "a\nb")) assertFails { windowsCommand(args + invalid) }
        assertEquals(listOf("aapt2.exe","dump"), windowsCommand(listOf("aapt2.exe","dump")))
    }

    @Test fun diagnosticTailsOmitSensitiveLines() {
        val raw = "bad option\napi.password=never\nhttps://alice:abc@host/path\nAuthorization: Bearer abc\nlast"
        assertEquals("bad option\nlast", raw.safeLog())
    }
}
