// Release payloads have fixed timestamps, permissions and entry order on every host.
@file:Repository("https://repo.maven.apache.org/maven2/")
@file:Repository("https://repo1.maven.org/maven2/")
@file:DependsOn("org.apache.commons:commons-compress:1.28.0")
@file:Import("common.main.kts", "products.main.kts")

import org.apache.commons.compress.archivers.tar.*
import org.apache.commons.compress.archivers.zip.*
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.LocalDateTime
import java.util.zip.GZIPOutputStream
import kotlin.io.path.*

val executableMode = 0b111_101_101
val regularMode = 0b110_100_100
fun zip(path: Path) = ZipFile.builder().setPath(path).get()

fun Path.checksumLine() = "${sha256()}  $name\n"
fun writeChecksum(file: Path) {
    val line = file.checksumLine()
    file.resolveSibling("${file.name}.sha256").writeText(line)
    println("${line.substringBefore(' ')} $file")
}

fun packageNative(out: Path, platform: String, binary: Path) {
    val target = out / "$productName-$platform.tar.gz"
    val program = executable(platform)
    val entries = mapOf(program to binary) + notices.associateWith { repoRoot / it }
    TarArchiveOutputStream(GZIPOutputStream(target.outputStream().buffered()), 10240).use { tar ->
        for ((name, source) in entries) {
            val entry = TarArchiveEntry(name).apply {
                size = source.fileSize()
                mode = if (name == program) executableMode else regularMode
                setModTime(0L)
            }
            tar.putArchiveEntry(entry)
            source.inputStream().use { it.copyTo(tar) }
            tar.closeArchiveEntry()
        }
    }
    writeChecksum(target)
}

fun packageTools(out: Path) {
    for (name in toolFiles) {
        val file = repoRoot / name
        if (file.extension in setOf("sh", "ps1")) {
            require(cliVersion in file.readText()) { "Update $name to $cliVersion" }
        }
        val target = Files.copy(file, out / name, REPLACE_EXISTING)
        if (target.extension == "sh") target.makeExecutable()
        writeChecksum(target)
    }
    val archive = out / "$productName-skill.zip"
    ZipArchiveOutputStream(archive).use { zip ->
        for ((relative, file) in skillFiles) {
            val entry = ZipArchiveEntry("$productName/$relative").apply {
                setTimeLocal(LocalDateTime.of(1980, 1, 1, 0, 0))
                unixMode = UnixStat.FILE_FLAG or if (relative.endsWith(".sh")) executableMode else regularMode
            }
            zip.putArchiveEntry(entry)
            file.inputStream().use { it.copyTo(zip) }
            zip.closeArchiveEntry()
        }
    }
    writeChecksum(archive)
}

fun packageProduct(out: Path, platform: String, tag: String, overrideBinary: Path? = null) {
    require(tag == releaseTag) { "Expected tag $releaseTag, got $tag" }
    out.createDirectories()
    if (platform == "tools") return packageTools(out)
    val binary = overrideBinary ?: repoRoot / "build/tasks" /
        (if (platform == "jvm") jvmPath else nativePaths.getValue(platform))
    require(binary.isRegularFile() && binary.fileSize() > 0) { "Build the $platform product first. Missing $binary" }
    if (platform == "jvm") {
        writeChecksum(Files.copy(binary, out / "$productName.jar", REPLACE_EXISTING))
    } else {
        packageNative(out, platform, binary)
    }
}
