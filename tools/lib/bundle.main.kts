// An assembly is valid only if all artifacts, sidecars and archive entries agree.
@file:Import("common.main.kts", "products.main.kts", "archives.main.kts")

import org.apache.commons.compress.archivers.tar.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import kotlin.io.path.*

val products = (toolFiles + "$productName.jar" + "$productName-skill.zip" +
    nativePaths.keys.map { "$productName-$it.tar.gz" }).sorted()
val productFiles = products.flatMap { listOf(it, "$it.sha256") }.toSet()
val sumsName = "SHA256SUMS"

fun inventory(source: Path, complete: Boolean = false): Map<String, Path> {
    val expected = if (complete) productFiles + sumsName else productFiles
    val paths = mutableMapOf<String, Path>()
    require(source.isDirectory() && !source.isSymbolicLink()) { "Expected a directory: $source" }
    Files.walk(source).use { entries ->
        for (path in entries) {
            require(!path.isSymbolicLink()) { "Unexpected symlink $path" }
            if (path == source || !complete && path.isDirectory()) continue
            require(path.isRegularFile() && path.name in expected) { "Unexpected entry $path" }
            require(paths.put(path.name, path) == null) { "Duplicate artifact ${path.name}" }
        }
    }
    require(paths.keys == expected) { "Missing artifacts: ${(expected - paths.keys).sorted()}" }
    return paths
}

fun verifySkill(file: Path) {
    zip(file).use { archive ->
        val members = skillFiles.mapKeys { "$productName/${it.key}" }
        val entries = archive.entries.toList()
        require(entries.map { it.name }.sorted() == members.keys.sorted()) { "Unexpected skill contents" }
        for (entry in entries) {
            val source = members.getValue(entry.name)
            require(!entry.isUnixSymlink && entry.size == source.fileSize() &&
                archive.getInputStream(entry).use { it.readBytes() }.contentEquals(source.readBytes())) {
                "Stale skill file ${entry.name}"
            }
            if (entry.name.endsWith(".sh")) {
                require(entry.unixMode and 0b001_001_001 == 0b001_001_001) { "Not executable: ${entry.name}" }
            }
        }
    }
}

fun verifyJar(file: Path) {
    JarFile(file.toFile(), false).use { jar ->
        require(!jar.manifest?.mainAttributes?.getValue("Main-Class").isNullOrBlank()) { "Invalid executable JAR" }
        val buffer = ByteArray(64 * 1024)
        for (entry in jar.entries()) {
            val crc = CRC32()
            jar.getInputStream(entry).use { input ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    crc.update(buffer, 0, count)
                }
            }
            require(crc.value == entry.crc) { "Corrupt JAR entry ${entry.name}" }
        }
    }
}

fun verifyNative(file: Path, platform: String) {
    val binary = executable(platform)
    val missing = (notices + binary).toMutableSet()
    TarArchiveInputStream(GZIPInputStream(file.inputStream().buffered())).use { tar ->
        while (true) {
            val entry = tar.nextEntry ?: break
            require(entry.linkFlag in listOf(TarConstants.LF_NORMAL, TarConstants.LF_OLDNORM) &&
                !entry.isSparse && entry.isCheckSumOK && missing.remove(entry.name)) {
                "Unexpected $platform archive entry ${entry.name}"
            }
            if (entry.name == binary) {
                require(entry.mode == executableMode && entry.size > 0) { "Missing $platform executable" }
            } else {
                val source = repoRoot / entry.name
                require(entry.size == source.fileSize() && tar.readBytes().contentEquals(source.readBytes())) {
                    "Stale $platform ${entry.name}"
                }
            }
        }
    }
    require(missing.isEmpty()) { "Missing $platform archive contents: $missing" }
}

fun verifyArtifacts(files: Map<String, Path>): String {
    val manifest = buildString {
        for (name in products) {
            val file = files.getValue(name)
            require(file.fileSize() > 0) { "Empty artifact $name" }
            val line = file.checksumLine()
            require(files.getValue("$name.sha256").readText() == line) { "Bad checksum for $name" }
            append(line)
        }
    }
    for (name in toolFiles) {
        require(Files.mismatch(files.getValue(name), repoRoot / name) == -1L) { "Unexpected contents of $name" }
    }
    verifySkill(files.getValue("$productName-skill.zip"))
    verifyJar(files.getValue("$productName.jar"))
    for (platform in nativePaths.keys) verifyNative(files.getValue("$productName-$platform.tar.gz"), platform)
    return manifest
}

fun assemble(source: Path, tag: String, output: Path? = null) {
    require(tag == releaseTag) { "Expected tag $releaseTag, got $tag" }
    val files = inventory(source, complete = output == null)
    val manifest = verifyArtifacts(files)
    if (output == null) {
        require(files.getValue(sumsName).readText() == manifest) { "Incorrect $sumsName" }
    } else {
        output.parent?.createDirectories()
        output.createDirectory()
        for ((name, file) in files) Files.copy(file, output / name)
        (output / sumsName).writeText(manifest)
    }
    println("Verified ${products.size} products for $tag")
}
