package io.heapy.gradletoktc.verify

import io.heapy.gradletoktc.runtime.fs
import io.heapy.gradletoktc.runtime.stringPath
import kotlinx.serialization.Serializable
import okio.*
import okio.Path.Companion.toPath

@Serializable
internal data class Klib(
    val target: String,
    val compiler: String,
    val abi: String,
    val metadataVersion: String,
    val dependencies: List<String>,
    val packageMetadata: Map<String, List<String>>,
)

/** KGP usually emits an unpacked KLIB, KTC a ZIP. Ignore module names and IR source paths. */
internal fun klib(path: Path): Klib {
    fun inspect(files: FileSystem, root: Path): Klib {
        val fields = files.read(root / "default/manifest") { readUtf8() }.lineSequence()
            .filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
        val linkdata = root / "default/linkdata"
        val entries = files.listRecursively(linkdata).filter { it.name.endsWith(".knm") }
            .groupBy { it.parent!!.relativeTo(linkdata).stringPath() }
            .mapValues { (_, fragments) ->
                fragments.map { fragment ->
                    val hash = HashingSource.sha256(files.source(fragment))
                    hash.buffer().use { it.readAll(blackholeSink()) }
                    hash.hash.hex()
                }.sorted()
            }
        return Klib(fields.getValue("native_targets"), fields.getValue("compiler_version"), fields.getValue("abi_version"),
            fields.getValue("metadata_version"), fields["depends"].orEmpty().split(' ').filter(String::isNotEmpty).sorted(), entries)
    }
    return if (fs.metadata(path).isDirectory) inspect(fs, path)
        else fs.openZip(path).use { inspect(it, "/".toPath()) }
}
