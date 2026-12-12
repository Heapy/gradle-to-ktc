package io.heapy.gradletoktc.runtime

import io.heapy.gradletoktc.convert.safeRelative
import io.heapy.gradletoktc.model.json
import kotlin.uuid.Uuid
import okio.*
import okio.Path.Companion.toPath

internal val fs = FileSystem.SYSTEM
internal val cwd: Path get() = fs.canonicalize(".".toPath())
internal fun absolute(value: String): Path = cwd.resolve(value.toPath(), normalize = true)
internal fun Path.stringPath() = toString().replace('\\', '/')
internal fun Path.read() = fs.read(this) { readUtf8() }
internal inline fun <reified T> Path.decode(): T = json.decodeFromString(read())
internal fun Path.digest(): String = fs.source(this).use { source ->
    val hashed = HashingSource.sha256(source)
    hashed.buffer().readAll(blackholeSink())
    hashed.hash.hex()
}
internal fun String.digest() = okio.ByteString.Companion.run { encodeUtf8() }.sha256().hex()

internal fun Path.child(name: String): Path {
    require(safeRelative(name)) { "Unsafe path '$name'" }
    var dir = this
    for (segment in name.split('/')) {
        dir /= segment
        require(fs.metadataOrNull(dir)?.symlinkTarget == null) { "Refusing to follow symlink $dir" }
    }
    return dir
}

internal fun Path.atomicWrite(content: String, executable: Boolean = false) {
    val directory = requireNotNull(parent)
    fs.createDirectories(directory)
    val temporary = directory / ".gradle-to-ktc-${Uuid.random()}.tmp"
    try {
        fs.write(temporary, mustCreate = true) { writeUtf8(content) }
        Platform.chmod(temporary, executable)
        fs.atomicMove(temporary, this)
    } finally {
        fs.delete(temporary)
    }
}

internal fun <T> temporary(block: (Path) -> T): T {
    val dir = fs.canonicalize(FileSystem.SYSTEM_TEMPORARY_DIRECTORY) / "gradle-to-ktc-${Uuid.random()}"
    fs.createDirectory(dir, mustCreate = true)
    try {
        Platform.chmod(dir, true)
        return block(dir)
    } finally {
        fs.deleteRecursively(dir)
    }
}

internal fun Path.regularFiles(): Sequence<Path> = sequence {
    val meta = fs.metadataOrNull(this@regularFiles) ?: return@sequence
    require(meta.symlinkTarget == null) { "Refusing to follow symlink ${this@regularFiles}" }
    if (meta.isRegularFile) yield(this@regularFiles)
    if (meta.isDirectory) for (file in fs.listRecursively(this@regularFiles)) {
        val info = fs.metadata(file)
        require(info.symlinkTarget == null) { "Refusing to follow symlink $file" }
        if (info.isRegularFile) yield(file)
    }
}

internal fun Path.metadataDir(): Path {
    val dir = this / ".gradle-to-ktc"
    val meta = fs.metadataOrNull(dir)
    require(meta == null || meta.isDirectory && meta.symlinkTarget == null) { "Unsafe metadata directory $dir" }
    return dir
}
