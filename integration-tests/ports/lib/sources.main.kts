// Pin and validate source archives before the first invocation of a third-party build.
@file:Repository("https://repo.maven.apache.org/maven2/")
@file:Repository("https://repo1.maven.org/maven2/")
@file:DependsOn("org.apache.commons:commons-compress:1.28.0")
@file:Import("../../../tools/lib/common.main.kts", "../../support.main.kts")

import kotlinx.serialization.json.*
import org.apache.commons.compress.archivers.tar.*
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlin.io.path.*

val portsRoot = integrationRoot / "ports"
val projects = (portsRoot / "projects.json").readJson()

data class Trial(val name: String, val source: Path, val port: Path, val logs: Path)

fun newTrial(work: Path, name: String): Trial {
    require(name in projects)
    val trial = Trial(name, work / "original" / name, work / "converted" / name, work / "results" / name)
    for (path in listOf(trial.source, trial.port, trial.logs)) {
        require(!path.exists(NOFOLLOW_LINKS)) { "Use a new --work directory for $name" }
    }
    trial.logs.parent.createDirectories()
    trial.logs.createDirectory()
    return trial
}

fun requireHash(file: Path, expected: String) {
    require(file.sha256() == expected) { "Unexpected SHA-256 for $file" }
}

fun unpackSource(archive: Path, destination: Path, commit: String) {
    var prefix: String? = null
    destination.createDirectory()
    TarArchiveInputStream(GZIPInputStream(archive.inputStream().buffered())).use { tar ->
        while (true) {
            val entry = tar.nextEntry ?: break
            val parts = entry.name.removeSuffix("/").split('/')
            if (prefix == null) prefix = parts.first()
            require(parts.first() == prefix && prefix.endsWith(commit.take(7)) &&
                parts.none { it.isEmpty() || it == "." || it == ".." || '\\' in it || ':' in it } &&
                entry.isCheckSumOK && !entry.isSparse &&
                entry.linkFlag in listOf(TarConstants.LF_NORMAL, TarConstants.LF_OLDNORM, TarConstants.LF_DIR)) {
                "Unexpected GitHub archive layout at ${entry.name}"
            }
            val path = parts.drop(1).fold(destination) { parent, name -> parent / name }
            if (entry.isDirectory) {
                path.createDirectories()
            } else {
                path.parent.createDirectories()
                Files.copy(tar, path)
                if (entry.mode and 0b001_001_001 != 0) path.makeExecutable()
            }
        }
    }
    require(prefix != null) { "Empty GitHub archive" }
}

fun fetch(pin: JsonObject, source: Path, localArchive: Path?) {
    source.parent.createDirectories()
    temporary("fetch-", source.parent) { temp ->
        val archive = localArchive ?: (temp / "source.tar.gz").also { download ->
            val api = command("gh", "api", "repos/${pin.text("repository")}/tarball/${pin.text("commit")}")
            execute(api, repoRoot, stdout = download).expect(0, api)
        }
        requireHash(archive, pin.text("archiveSha256"))
        val extracted = temp / "extracted"
        unpackSource(archive, extracted, pin.text("commit"))
        val wrapper = extracted / "gradle/wrapper"
        requireHash(wrapper / "gradle-wrapper.jar", pin.text("wrapperSha256"))
        val properties = wrapper / "gradle-wrapper.properties"
        val checksum = "distributionSha256Sum=" + pin.text("distributionSha256")
        if ("distributionSha256Sum" !in properties.readText()) {
            // The pinned Kotlin Logging revision omits the distribution checksum.
            properties.appendText("\n$checksum\n")
        }
        require(properties.readLines().filter { it.startsWith("distributionSha256Sum=") } == listOf(checksum)) {
            "Unexpected Gradle distribution checksum"
        }
        extracted.moveTo(source)
    }
}
