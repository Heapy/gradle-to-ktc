#!/usr/bin/env kotlinr
// Exercise the standalone and skill launchers using a disposable local mirror and private cache.
@file:Import("../tools/lib/common.main.kts", "../tools/lib/products.main.kts",
    "../tools/lib/archives.main.kts", "support.main.kts")

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.io.path.*

val options = Arguments(args, "kotlinr integration-tests/release.main.kts PLATFORM [--assets DIR] [--export FILE]")
val assets = options.path("--assets")
val export = options.path("--export")
val platform = options.choice(options.positional(1).single(), nativePaths.keys)
val product = executable(platform)
val filename = "$productName-$platform.tar.gz"
val extension = if (windows) ".ps1" else ".sh"
val shell = if (windows) listOf("powershell.exe", "-NoProfile", "-NonInteractive", "-File") else listOf("sh")

fun stage(root: Path): Path {
    val directory = (root / "releases" / releaseTag).createDirectories()
    if (assets == null) {
        packageProduct(directory, platform, releaseTag)
        packageTools(directory)
    } else {
        for (name in toolFiles + listOf("$productName-skill.zip", filename)) {
            for (suffix in listOf("", ".sha256")) (assets / (name + suffix)).copyTo(directory / (name + suffix))
        }
    }
    for (sidecar in directory.listDirectoryEntries("*.sha256")) {
        val file = directory / sidecar.name.removeSuffix(".sha256")
        check(sidecar.readText() == file.checksumLine()) { "Invalid checksum in $sidecar" }
    }
    return directory
}

fun unpackLauncher(directory: Path, root: Path): Path {
    val launcher = root / "skills/$productName/scripts/run$extension"
    launcher.parent.createDirectories()
    zip(directory / "$productName-skill.zip").use { archive ->
        checkNotNull(archive.getEntry("$productName/SKILL.md"))
        val mode = archive.getEntry("$productName/scripts/run.sh").unixMode
        check(mode and 0b001_001_001 == 0b001_001_001)
        for (name in listOf("run.sh", "run.ps1")) {
            val entry = archive.getEntry("$productName/scripts/$name")
            val bytes = archive.getInputStream(entry).use { it.readBytes() }
            check(bytes.contentEquals((directory / name).readBytes()))
            if (name == launcher.name) launcher.writeBytes(bytes)
        }
    }
    return launcher
}

fun exercise(root: Path) {
    val directory = stage(root)
    val skillLauncher = shell + unpackLauncher(directory, root).toString()
    val installer = shell + (directory / "install$extension").toString()
    val launcher = shell + (directory / "run$extension").toString()
    val installed = root / "installed" / product
    val env = System.getenv().filterKeys { !it.startsWith("GRADLE_TO_KTC_") } + mapOf(
        "XDG_CACHE_HOME" to (root / "cache").toString(),
        "GRADLE_TO_KTC_INSTALL_DIR" to installed.parent.toString(),
        "GRADLE_TO_KTC_DOWNLOAD_ROOT" to (root / "releases").toUri().toASCIIString().trimEnd('/'),
    )
    fun run(args: List<String>, code: Int = 0, extra: Map<String, String> = emptyMap()): String =
        execute(args, root, env + extra, timeout = 90, mergeErrors = true).expect(code, args).trim()

    // Replay the documented example with spaces in both paths and no Gradle wrapper.
    fun replay(name: String, cmd: List<String>, sourceName: String = "Sample.kt") {
        val guide = (repoRoot / "docs/architecture.md").readText()
        val work = (root / name).createDirectory()
        val snapshot = work / "model.json"
        snapshot.writeText(guide.substringAfter("```json\n").substringBefore("\n```"))
        val source = work / "Gradle project"
        val target = work / "KTC project"
        val file = "src/main/kotlin/$sourceName"
        (source / file).parent.createDirectories()
        (source / file).writeText("package example\nclass Sample\n")
        val convert = cmd + command("convert", source, "--from-snapshot", snapshot, "--out", target, "--json")
        val plan = run(convert + "--dry-run").parseJson()
        check(!target.exists())
        check(run(convert).parseJson() == plan)
        check(plan.objects("modules").first().text("product") == "jvm/lib")
        check(plan.objects("copies").any { it.text("from") == file })
        check(Files.mismatch(source / file, target / file) == -1L)
        check("com.squareup.okio:okio:3.18.2" in (target / "module.yaml").readText())
        check((target / "kotlin.bat").isRegularFile() && (target / "kotlin").isExecutable())
        run(cmd + "unknown-command", code = 2)
    }

    val asset = directory / filename
    val saved = asset.readBytes()
    asset.writeBytes(saved + "injected bytes".toByteArray())
    check("checksum mismatch" in run(installer, 1).lowercase())
    check(!installed.exists())
    asset.writeBytes(saved)
    run(installer, 1, mapOf("GRADLE_TO_KTC_VERSION" to "../somewhere"))
    run(installer, 1, mapOf("GRADLE_TO_KTC_DOWNLOAD_ROOT" to "http://example.invalid"))
    run(installer, 1, mapOf("GRADLE_TO_KTC_SHA256" to "0".repeat(64)))
    run(installer)
    check(run(command(installed, "--version")) == cliVersion)
    replay("installed binary", command(installed))
    if (assets != null) {
        val jar = assets / "$productName.jar"
        replay("JVM encoding", command("java", "-Dfile.encoding=US-ASCII", "-jar", jar), "Grüße.kt")
    }
    check(run(skillLauncher + "--version", extra = mapOf("XDG_CACHE_HOME" to (root / "skill cache").toString())) == cliVersion)
    replay("agent skill", skillLauncher)
    check(run(launcher + "--version") == cliVersion)
    val cached = (root / "cache" / productName / releaseTag / platform).listDirectoryEntries()
        .map { it / product }.single { it.isRegularFile() }
    cached.writeText("damaged")
    check(run(launcher + "--version") == cliVersion)
    check(Files.mismatch(cached, installed) == -1L)
    if (windows) {
        check(run(command("pwsh", "-NoProfile", "-File", launcher.last(), "--version")) == cliVersion)
        val probe = command("kotlinr.bat", integrationRoot / "windows-handles.main.kts", installed)
        println(execute(probe, repoRoot, env, timeout = 300, mergeErrors = true).expect(0, probe).trim())
    }
    if (export != null) {
        export.parent.createDirectories()
        Files.copy(installed, export, REPLACE_EXISTING)
        export.makeExecutable()
    }

    // A second source for the same version must be checked independently.
    val mirror = root / "mirror"
    copyTree(directory, mirror / releaseTag)
    (mirror / releaseTag / filename).writeText("wrong asset")
    val other = mapOf("GRADLE_TO_KTC_DOWNLOAD_ROOT" to mirror.toUri().toASCIIString().trimEnd('/'))
    check("checksum mismatch" in run(installer, 1, other).lowercase())
    check(Files.mismatch(cached, installed) == -1L)

    // An explicit pin works without the sidecar. A warm cache must work offline.
    (directory / "$filename.sha256").deleteExisting()
    check(run(launcher + "--version", extra = mapOf("GRADLE_TO_KTC_SHA256" to saved.sha256())) == cliVersion)
    directory.moveTo(root / "offline")
    check("Gradle to Kotlin Toolchain" in run(skillLauncher + "--help"))
    println("PASS release checks $platform")
}

temporary("release test ", block = ::exercise)
