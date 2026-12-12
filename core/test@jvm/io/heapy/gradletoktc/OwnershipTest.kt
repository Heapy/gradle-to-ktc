package io.heapy.gradletoktc

import io.heapy.gradletoktc.model.*
import io.heapy.gradletoktc.runtime.*
import java.nio.file.Files
import kotlin.test.*

class OwnershipTest {
    @Test fun generatedStateIsBoundToTheSourceAndTheInspection(): Unit = temporary { dir ->
        val a = dir / "first"
        val b = dir / "second"
        fs.createDirectory(a)
        fs.createDirectory(b)
        val m = generate(a,dir / "out",snapshot(lib),false)
        assertFails { generate(b,m.output,snapshot(lib),false) }
        assertFails { loadMigration(b,m.output) }
        val report = m.metadata.child("migration-report.json")
        val text = report.read()
        report.atomicWrite(text + "\n")
        assertFails { loadMigration(a,m.output) }
        report.atomicWrite(text)
        assertEquals(m,loadMigration(a,m.output))
        val snapshot = m.metadata.child("snapshot.json")
        snapshot.atomicWrite(snapshot.read() + "\n")
        assertFails { loadMigration(a,m.output) }
    }

    @Test fun anIdenticalPreExistingFileIsNeverClaimed(): Unit = temporary { dir ->
        val existing = dir.child("module.yaml")
        val text = io.heapy.gradletoktc.convert.plan(snapshot(lib), Hints()).files.getValue("module.yaml")
        existing.atomicWrite(text)
        val migration = generate(dir,null,snapshot(lib),false)
        assertFalse("module.yaml" in migration.ownership()!!.generated)
        assertFails { generate(dir,null,snapshot(lib.copy(kotlinVersion = "2.5.0")),false) }
        assertEquals(text,existing.read())
    }

    @Test fun sourceChangesInvalidateEarlierEvidenceAndKeepEditedCopiesSafe(): Unit = temporary { dir ->
        val original = dir.child("src/main/kotlin/Foo.kt")
        original.atomicWrite("class Foo")
        val m = generate(dir,dir / "out",snapshot(lib),false)
        val result = m.metadata.child("result.json")
        result.atomicWrite("""{"success":true}""")
        generate(dir,m.output,snapshot(lib),false)
        assertTrue(fs.exists(result))
        original.atomicWrite("class Bar")
        generate(dir,m.output,snapshot(lib),false)
        assertFalse(fs.exists(result))
        val copy = m.output.child("src/main/kotlin/Foo.kt")
        assertEquals("class Bar",copy.read())
        copy.atomicWrite("class LocalChange")
        assertFails { generate(dir,m.output,snapshot(lib),false) }
        assertEquals("class LocalChange",copy.read())
    }

    @Test fun outputCannotOverlapAnyModulesSourcesOrBuildState(): Unit = temporary { dir ->
        val nested = lib.copy(path = ":lib",dir = "lib",file = "lib/build.gradle.kts")
        for (name in listOf("lib/src/main/kotlin/out","lib/build/results","lib/gradle/state",".git","src/nested")) {
            assertFails { generate(dir,dir / name,snapshot(root,nested),false) }
        }
        assertFalse(fs.exists(dir / "lib"))
        if (!Platform.windows) {
            fs.createDirectories(dir / "other/sub")
            Files.createSymbolicLink((dir / "link").toNioPath(),(dir / "other").toNioPath())
            assertFails { generate(dir,dir / "link/sub/out",snapshot(lib),false) }
            assertFalse(fs.exists(dir / "other/sub/out"))
        }
    }

    @Test fun newVerificationDiscardsPreviousResultsOnly(): Unit = temporary { dir ->
        val m = generate(dir,null,snapshot(lib),false)
        val output = listOf("verification.json", "result.json").map { m.metadata.child(it) }
        output.forEach { it.atomicWrite("stale") }
        val note = m.metadata.child("notes.md")
        note.atomicWrite("keep")
        m.invalidateEvidence()
        assertTrue(output.none { fs.exists(it) })
        assertEquals("keep", note.read())
        assertEquals(m, loadMigration(dir, null))
    }

    @Test fun conversionNeverReplacesBundledPluginEdits(): Unit = temporary { dir ->
        val app = lib.copy(plugins = lib.plugins + "application", jvm = lib.jvm.copy(mainClass = "example.Main",
            distribution = ApplicationDistribution("tool","tool")))
        generate(dir,null,snapshot(app),false)
        val file = "$APPLICATION_PLUGIN/src/Distribution.kt"
        dir.child(file).atomicWrite("// changed")
        val ex = assertFailsWith<IllegalArgumentException> { generate(dir,null,snapshot(app),false) }
        assertContains(ex.message.orEmpty(),"Refusing to overwrite")
        assertEquals("// changed",dir.child(file).read())
        assertTrue(fs.exists(dir.child("$APPLICATION_PLUGIN/LICENSE")))
    }
}
