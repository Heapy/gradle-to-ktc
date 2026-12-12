package io.heapy.gradletoktc.verify

import io.heapy.gradletoktc.model.JvmOptions
import io.heapy.gradletoktc.runtime.fs
import io.heapy.gradletoktc.runtime.stringPath
import kotlinx.serialization.Serializable
import okio.*
import okio.Path.Companion.toPath

/** Both archives must contain the same files. No target application is run by the verifier. */
@Serializable
internal data class Distribution(
    val zip: String,
    val tar: String,
    val directory: String,
    val launchers: List<String>,
    val mainClass: String,
    val defaultJvmArgs: List<String>,
    val projects: List<String>,
    val libraries: Map<String, String>,
    val otherFiles: Map<String, String>,
)

internal fun distribution(
    zipPath: Path, tarPath: Path, projectJars: Map<String, String>, jvm: JvmOptions, ktc: Boolean,
): Distribution {
    val spec = requireNotNull(jvm.distribution)
    val main = requireNotNull(jvm.mainClass) { "No main class for ${spec.applicationName}" }
    val launchers = listOf("bin/${spec.applicationName}", "bin/${spec.applicationName}.bat")
    val files = linkedMapOf<String, String>()
    val projects = mutableListOf<String>()
    val libraries = linkedMapOf<String, String>()
    val other = linkedMapOf<String, String>()
    val directory = fs.openZip(zipPath).use { zip ->
        val root = zip.list("/".toPath()).single()
        for (file in zip.listRecursively(root)) {
            if (!zip.metadata(file).isRegularFile) continue
            val name = file.relativeTo(root).stringPath()
            val hash = HashingSource.sha256(zip.source(file))
            hash.buffer().use { it.readAll(blackholeSink()) }
            val digest = hash.hash.hex()
            files["${root.name}/$name"] = digest
            when {
                name in launchers -> Unit
                ktc && name == "conf/jvm.options" -> Unit
                name.startsWith("lib/") && name.endsWith(".jar") -> {
                    val id = projectJars[digest]
                    if (id == null) libraries[name] = digest else projects += id
                }
                else -> other[name] = digest
            }
        }
        for (name in launchers) {
            val text = zip.read(root / name) { readUtf8() }
            require(main in text && "-classpath" in text) { "Missing $main or classpath in $name" }
            if (ktc) require("jvm.options" in text) { "Missing JVM options in $name" }
        }
        if (ktc) {
            val expected = spec.defaultJvmArgs.joinToString("\n", postfix = "\n") {
                "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
            }
            require(zip.read(root / "conf/jvm.options") { readUtf8() } == expected) { "Distribution JVM defaults changed" }
        }
        root.name
    }
    checkTar(tarPath, files, "$directory/${launchers.first()}")
    return Distribution(zipPath.name, tarPath.name, directory, launchers, main, spec.defaultJvmArgs,
        projects.sorted(), libraries, other)
}

// Read the regular files in Gradle's and KTC's uncompressed TARs in bounded memory.
// Accept the GNU and POSIX long-name records both tools use. Never extract paths.
private fun checkTar(tar: Path, zipFiles: Map<String, String>, launcher: String) {
    val missing = zipFiles.toMutableMap()
    fs.read(tar) {
        var longName: String? = null
        while (true) {
            val header = readByteArray(512)
            if (header.all { it == 0.toByte() }) break
            fun field(offset: Int, length: Int) = header.decodeToString(offset, offset + length).substringBefore('\u0000')
            val size = field(124, 12).trim().toLong(8)
            require(size >= 0) { "Invalid TAR size" }
            when (val type = header[156].toInt().toChar()) {
                'x', 'L' -> {
                    require(size <= 1024 * 1024) { "TAR extension too large" }
                    val data = readUtf8(size)
                    longName = if (type == 'L') data.trimEnd('\u0000') else data.lineSequence()
                        .firstOrNull { it.substringAfter(' ').startsWith("path=") }?.substringAfter("path=")
                }
                '0', '\u0000' -> {
                    val name = longName ?: field(0, 100)
                    longName = null
                    if (name == launcher) require(field(100, 8).trim().toInt(8) and 64 != 0) {
                        "Missing executable permission on $name"
                    }
                    val hashing = HashingSink.sha256(blackholeSink())
                    val buffer = Buffer()
                    var left = size
                    while (left > 0) {
                        val bytes = minOf(left, 65536L)
                        readFully(buffer, bytes)
                        hashing.write(buffer, bytes)
                        left -= bytes
                    }
                    require(missing.remove(name) == hashing.hash.hex()) { "TAR and ZIP differ for $name" }
                }
                '5' -> {
                    longName = null
                    skip(size)
                }
                else -> error("Unsupported TAR entry $type in $tar")
            }
            skip((512 - size % 512) % 512)
        }
    }
    require(missing.isEmpty()) { "TAR missing ${missing.keys}" }
}
