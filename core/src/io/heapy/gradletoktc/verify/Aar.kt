package io.heapy.gradletoktc.verify

import io.heapy.gradletoktc.runtime.*
import kotlinx.serialization.Serializable
import okio.*
import okio.Path.Companion.toPath

@Serializable
internal data class Aar(
    val namespace: String,
    val minSdk: String?,
    val targetSdk: String?,
    val manifestEntries: List<String>,
    val classes: Map<String, Int>,
    val resources: Map<String, String>,
    val api: Map<String, String> = emptyMap(),
)

/** AGP stores classes in classes.jar. KTC stores them under libs/<module>-jvm.jar. */
internal fun aar(file: Path, work: Path): Aar = fs.openZip(file).use { zip ->
    val root = "/".toPath()
    val manifest = zip.read(root / "AndroidManifest.xml") { readUtf8() }
    fun attribute(key: String) = Regex("""\s$key\s*=\s*["']([^"']+)["']""").find(manifest)?.groupValues?.get(1)
    val entries = Regex("""<([\w-]+)\b([^>]*?)>""").findAll(manifest)
        .filter { it.groupValues[1] !in setOf("manifest", "uses-sdk") }.map {
            it.groupValues[1] + " " + it.groupValues[2].trim().trimEnd('/').trim().digest()
        }.sorted().toList()
    val classes = linkedMapOf<String, Int>()
    val api = linkedMapOf<String, String>()
    val resources = linkedMapOf<String, String>()
    for (entry in zip.listRecursively(root)) {
        if (!zip.metadata(entry).isRegularFile) continue
        val name = entry.relativeTo(root).stringPath()
        when {
            name == "classes.jar" || name.startsWith("libs/") && name.endsWith(".jar") -> {
                val nested = work / "aar-classes.jar"
                fs.write(nested) { zip.source(entry).use { writeAll(it) } }
                val jar = archive(nested)
                require(jar.classes.keys.none { it in classes }) { "Duplicate class in $name" }
                classes.putAll(jar.classes)
                api.putAll(jar.api)
                resources.putAll(jar.resources.mapKeys { "classpath/${it.key}" })
            }
            name in setOf("AndroidManifest.xml", "META-INF/com/android/build/gradle/aar-metadata.properties") -> Unit
            name == "R.txt" && zip.metadata(entry).size == 0L -> Unit
            else -> {
                val hash = HashingSource.sha256(zip.source(entry))
                hash.buffer().use { it.readAll(blackholeSink()) }
                resources[name] = hash.hash.hex()
            }
        }
    }
    Aar(requireNotNull(attribute("package")), attribute("android:minSdkVersion"), attribute("android:targetSdkVersion"),
        entries, classes, resources, api)
}
