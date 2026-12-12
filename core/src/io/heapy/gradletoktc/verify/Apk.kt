package io.heapy.gradletoktc.verify

import io.heapy.gradletoktc.runtime.*
import kotlinx.serialization.Serializable
import okio.*
import okio.Path.Companion.toPath

@Serializable
internal data class Apk(
    val applicationId: String,
    val versionCode: String?,
    val versionName: String?,
    val minSdk: String?,
    val targetSdk: String?,
    val compileSdk: String?,
    val behavior: List<String>,
    val resources: Map<String, String>,
    val packagedFiles: Map<String, String>,
    val dexFiles: Int,
)

/** Use the Gradle project's own Android SDK tool on both debug APKs. Do not install or sign. */
internal fun apk(file: Path, aapt: String, work: Path): Apk {
    fun dump(name: String): String {
        val log = work / "apk-$name.log"
        val status = Platform.run(listOf(aapt, "dump", name, file.toString()), work, log)
        require(status == 0) { "aapt2 dump $name failed for ${file.name}: ${log.tail()}" }
        return log.read()
    }
    val lines = dump("badging").lineSequence().map { it.trim() }.toList()
    val pkg = lines.single { it.startsWith("package: ") }
    fun field(key: String) = Regex("""(?:^|\s)$key='([^']*)'""").find(pkg)?.groupValues?.get(1)
    fun sdk(name: String) = lines.firstOrNull { it.startsWith("$name:") }?.substringAfter(':')?.trim('\'')
    val behavior = lines.filter {
        it.startsWith("uses-permission") || it.startsWith("launchable-activity:") ||
            it.startsWith("uses-feature:") || it.startsWith("native-code:") || it == "application-debuggable"
    }.sorted()
    val extras = linkedMapOf<String, String>()
    var dex = 0
    fs.openZip(file).use { zip ->
        val root = "/".toPath()
        val classes = Regex("""classes\d*\.dex""")
        // zipalign may pad a local header with 1–3 raw bytes. Read the central directory
        // and file streams directly, without interpreting alignment as an extra field.
        for (entry in zip.list(root).filter { classes.matches(it.name) }) {
            require(zip.read(entry) { readUtf8(4) } == "dex\n") { "Invalid DEX file $entry" }
            dex++
        }
        val pending = ArrayDeque<Path>()
        for (folder in listOf("assets", "lib", "res")) pending.addAll(zip.listOrNull(root / folder).orEmpty())
        while (pending.isNotEmpty()) {
            val entry = pending.removeFirst()
            val children = zip.listOrNull(entry).orEmpty()
            if (children.isNotEmpty()) {
                pending.addAll(children)
                continue
            }
            val hash = HashingSource.sha256(zip.source(entry))
            hash.buffer().use { it.readAll(blackholeSink()) }
            extras[entry.relativeTo(root).stringPath()] = hash.hash.hex()
        }
    }
    return Apk(requireNotNull(field("name")), field("versionCode"), field("versionName"),
        sdk("minSdkVersion"), sdk("targetSdkVersion"), field("compileSdkVersion"), behavior,
        resourceHashes(dump("resources")), extras, dex)
}

internal fun resourceHashes(text: String): Map<String, String> {
    val resources = linkedMapOf<String, StringBuilder>()
    var current: StringBuilder? = null
    for (line in text.lineSequence().map { it.trim() }) {
        when {
            line.startsWith("resource 0x") -> {
                val name = line.substringAfter("resource ").substringAfter(' ').substringBefore(' ')
                current = resources.getOrPut(name) { StringBuilder() }
            }
            line.startsWith("type ") || line.startsWith("Package ") -> current = null
            line.isNotEmpty() -> current?.appendLine(line)
        }
    }
    return resources.mapValues { it.value.toString().digest() }
}
