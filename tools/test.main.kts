#!/usr/bin/env kotlinr
// Exercise the release checks and the manual-only plugin distribution.
@file:Import("lib/common.main.kts", "lib/products.main.kts", "lib/archives.main.kts",
    "lib/bundle.main.kts", "lib/testing.main.kts")

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

fun assemblyTest(name: String, run: (Path) -> Unit) = test(name) {
    temporary("assembly-") { root ->
        for (file in productFiles) (root / file).writeText("test")
        run(root)
    }
}

assemblyTest("require the version in source") { root ->
    expectFailure("Expected tag") { assemble(root, "v999.0.0") }
}
assemblyTest("reject partial releases") { root ->
    (root / products.first()).deleteExisting()
    expectFailure("Missing artifacts") { inventory(root) }
}
assemblyTest("reject unexpected files") { root ->
    (root / "build.log").createFile()
    expectFailure("Unexpected entry") { inventory(root) }
}
assemblyTest("reject duplicate assets across jobs") { root ->
    ((root / "other").createDirectory() / products.first()).createFile()
    expectFailure("Duplicate artifact") { inventory(root) }
}
assemblyTest("reject corrupt downloads") { root ->
    expectFailure("Bad checksum") { verifyArtifacts(inventory(root)) }
}

test("all marketplaces resolve the same workflow") {
    val version = (pluginRoot / "plugin.json").readJson().text("version")
    for ((index, key) in mapOf(".claude-plugin" to "plugins", ".junie-extension" to "extensions")) {
        val catalog = (repoRoot / index / "marketplace.json").readJson()
        check(catalog.text("name") == productName)
        val entry = catalog.objects(key).single()
        check(entry.text("name") == productName && entry.text("version") == version)
        val dir = (repoRoot / entry.text("source")).toRealPath()
        if (key == "extensions") {
            check(dir == skillRoot && !(dir / "skills").exists())
            check((dir / "extension.json").readJson().text("name") == productName)
            val command = (dir / "commands/$productName.md").readText()
            check("allowPromptArgument: true" in command && "SKILL.md" in command)
        } else {
            check(dir == pluginRoot)
            for (host in listOf(".claude-plugin", ".codex-plugin")) {
                val manifest = (dir / host / "plugin.json").readJson()
                check(manifest.text("name") == productName && manifest.text("version") == version)
                val skills = manifest["skills"]?.jsonPrimitive?.content ?: "skills"
                check((dir / skills / productName).toRealPath() == skillRoot)
            }
        }
    }
}

test("migration requires explicit user invocation") {
    val sections = (skillRoot / "SKILL.md").readText().split("---\n", limit = 3)
    check(sections.size == 3 && sections[0].isEmpty())
    val frontmatter = sections[1].lines()
    check("name: $productName" in frontmatter)
    check("disable-model-invocation: true" in frontmatter)
    check("user-invocable: false" !in frontmatter)
    check("\npolicy:\n  allow_implicit_invocation: false\n" in (skillRoot / "agents/openai.yaml").readText())
    val ui = (pluginRoot / ".codex-plugin/plugin.json").readJson().obj("interface")
    check(ui.array("defaultPrompt").first().jsonPrimitive.content.startsWith("\$$productName:$productName "))
}

test("portable skill is complete and reproducible") {
    temporary("skill-") { root ->
        packageTools(root)
        val archive = root / "$productName-skill.zip"
        val digest = archive.sha256()
        packageTools(root)
        check(digest == archive.sha256())
        verifySkill(archive)
        zip(archive).use { zip ->
            Files.walk(skillRoot).use { files ->
                for (file in files.filter { it.isRegularFile() && !it.name.startsWith(".") }) {
                    val member = "$productName/${file.relativeTo(skillRoot).invariantSeparatorsPathString}"
                    val entry = checkNotNull(zip.getEntry(member)) { "Missing $member" }
                    check(zip.getInputStream(entry).use { it.readBytes() }.contentEquals(file.readBytes())) { member }
                }
            }
        }
    }
}

test("native packages carry the executable and notices with stable permissions") {
    temporary("native-") { out ->
        val binary = (out / "sample").apply { writeText("binary") }
        for (platform in nativePaths.keys) {
            packageNative(out, platform, binary)
            val archive = out / "$productName-$platform.tar.gz"
            verifyNative(archive, platform)
            val digest = archive.sha256()
            packageNative(out, platform, binary)
            check(digest == archive.sha256())
        }
    }
}

println("Passed $completed tooling tests")
