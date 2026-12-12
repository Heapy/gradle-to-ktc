package io.heapy.gradletoktc

import io.heapy.gradletoktc.model.*
import io.heapy.gradletoktc.runtime.*
import io.heapy.gradletoktc.verify.*
import java.nio.file.Files
import okio.Path
import kotlin.test.*

class WorkspaceTest {
    private val source = "src/main/kotlin/Foo.kt"
    private val path = "module.yaml"
    private fun migration(root: Path): Migration {
        root.child(source).atomicWrite("class Foo")
        return generate(root,null,snapshot(lib),false)
    }

    @Test fun dryRunAndReplayPreserveFiles(): Unit = temporary { dir ->
        val snapshot = snapshot(lib)
        dir.child(source).atomicWrite("class Foo")
        dir.child("build.gradle.kts").atomicWrite("plugins { java }")
        val before = fs.list(dir)
        val first = generate(dir,null,snapshot,true)
        assertEquals(before,fs.list(dir))
        val generated = generate(dir,null,snapshot,false)
        assertEquals(first.report,generated.report)
        assertEquals("plugins { java }",dir.child("build.gradle.kts").read())
        assertEquals("class Foo",dir.child(source).read())
        assertTrue(dir.child("kotlin").toFile().canExecute() || Platform.windows)
        assertEquals(generated,loadMigration(dir,null))
        val hashes = generated.ownership()
        assertEquals(hashes,generate(dir,null,snapshot,false).ownership())
    }

    @Test fun existingAndManuallyEditedOutputsAreProtected(): Unit = temporary { dir ->
        val occupied = dir / "occupied"
        occupied.child(path).atomicWrite("manual\n")
        assertFails { generate(occupied,null,snapshot(lib),false) }
        assertFalse(fs.exists(occupied / "kotlin"))
        val project = dir / "project"
        val m = migration(project)
        project.child(path).atomicWrite("my own changes\n")
        assertFails { generate(project,null,snapshot(lib),false) }
        assertEquals(m, loadMigration(project, null))
        assertEquals("my own changes\n",project.child(path).read())
    }

    @Test fun verificationRefusesAReplacedOrMissingLauncher(): Unit = temporary { dir ->
        migration(dir)
        val wrapper = checkedLauncher(dir)
        wrapper.atomicWrite("different content")
        assertFailsWith<IllegalArgumentException> { checkedLauncher(dir) }
        fs.delete(wrapper)
        assertFailsWith<IllegalArgumentException> { checkedLauncher(dir) }
    }

    @Test fun userEditsSurviveRerunsEvenWhenTheBuildModelChanges(): Unit = temporary { dir ->
        val m = migration(dir)
        val edited = dir.child(path).read() + "\n# manual configuration\n"
        dir.child(path).atomicWrite(edited)
        val state = m.metadata.child("state.json")
        state.atomicWrite(state.read().replaceFirst("{", """{"legacy": {}, """))
        assertEquals(m, loadMigration(dir,null))
        assertFails { generate(dir,null,snapshot(lib.copy(kotlinVersion = "2.5.0")),false) }
        assertEquals(edited,dir.child(path).read())
    }

    @Test fun symlinkCannotRedirectWrites(): Unit = temporary { dir ->
        if (Platform.windows) return@temporary
        val outside = dir / "outside"
        val project = dir / "project"
        fs.createDirectory(project)
        outside.atomicWrite("leave alone")
        Files.createSymbolicLink(project.child(path).toNioPath(),outside.toNioPath())
        assertFails { generate(project,null,snapshot(lib),false) }
        assertEquals("leave alone",outside.read())
    }

    @Test fun nonStandardSourceLayoutCreatesDetachedTree(): Unit = temporary { dir ->
        val input = dir.child("custom/source/Main.kt")
        input.atomicWrite("fun main() = Unit")
        val m = generate(dir,null,snapshot(lib.copy(sources = listOf(SourceSet("main",kotlin = listOf("custom/source"))))),false)
        assertEquals(dir / "ktc-project",m.output)
        assertEquals(input.read(),m.output.child("src/Main.kt").read())
        assertFalse(fs.exists(dir / "kotlin"))
        assertEquals(m,loadMigration(dir,null))
    }

    @Test fun cliRejectsUnsafeOptionCombinations() {
        for (options in listOf(listOf("convert","--target-ktc","99"),listOf("inspect","--out","elsewhere"),
            listOf("verify","--dry-run"),listOf("verify","--from-snapshot","a"),listOf("convert","--unknown"),
            listOf("convert","--out"),listOf("convert","--json","--json"))) assertFails { parse(options) }
    }

    @Test fun onlyLocalCommandsAreAccepted() {
        for (name in listOf("inspect", "convert", "verify")) assertEquals(name, parse(listOf(name)).command)
        for (name in listOf("migrate", "refine", "evaluate")) assertFailsWith<IllegalArgumentException> { parse(listOf(name)) }
    }
}
