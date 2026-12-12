package io.heapy.gradletoktc.runtime

import io.heapy.gradletoktc.convert.plan
import io.heapy.gradletoktc.convert.join
import io.heapy.gradletoktc.convert.safeRelative
import io.heapy.gradletoktc.model.*
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonIgnoreUnknownKeys
import okio.Path
import kotlin.uuid.Uuid

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonIgnoreUnknownKeys // Older local builds stored additional bookkeeping alongside generated hashes.
internal data class Ownership(
    val generated: Map<String, String>,
    val schema: Int = SCHEMA,
    val source: String? = null,
    val snapshotHash: String? = null,
    val reportHash: String? = null,
)

internal data class Migration(val source: Path, val output: Path, val snapshot: Snapshot, val report: MigrationReport) {
    val metadata get() = output.metadataDir()

    fun ownership(): Ownership? {
        val path = metadata.child("state.json")
        if (!fs.exists(path)) return null
        return path.decode<Ownership>().also {
            require(it.schema == SCHEMA) { "Unsupported conversion state in $path" }
            require(it.source == null || it.source == source.toString()) { "This output belongs to a different source project." }
        }
    }

    fun saveState(state: Ownership) = metadata.child("state.json").atomicWrite(json.encodeToString(state))

    fun invalidateEvidence() {
        for (name in listOf("result", "verification")) {
            val file = metadata.child("$name.json")
            if (fs.metadataOrNull(file)?.isRegularFile == true) fs.delete(file)
        }
    }

    fun describe() = buildString {
        appendLine("KTC $TARGET in $output")
        appendLine("${report.modules.size} modules, ${report.files.size} generated files, ${report.copies.size} source and resource copies")
        report.diagnostics.forEach { appendLine("${it.severity} ${it.module} ${it.code} — ${it.message} ${it.suggestion}") }
    }.trimEnd()
}

private data class Entry(val content: String? = null, val source: Path? = null) {
    val hash: String by lazy { content?.digest() ?: requireNotNull(source).digest() }
}

private fun destination(source: Path, requested: Path): Path {
    if (source != requested && source in requested.ancestors())
        source.child(requested.relativeTo(source).stringPath())
    val existing = requested.ancestors().first { fs.metadataOrNull(it) != null }
    if (existing == requested || source in existing.ancestors())
        require(fs.metadata(existing).symlinkTarget == null) { "Output must not be a symlink: $existing" }
    require(fs.metadata(fs.canonicalize(existing)).isDirectory) { "Output must be a directory: $existing" }
    val output = requested.ancestors().takeWhile { it != existing }.toList().asReversed()
        .fold(fs.canonicalize(existing)) { path, segment -> path / segment.name }
    if (source == output) return output
    require(!source.ancestors().contains(output)) { "Output cannot be an ancestor of the Gradle project." }
    val nested = output.ancestors().takeWhile { it != source }.lastOrNull()
    if (nested?.parent == source) require(nested.name !in setOf("src","build","gradle",".gradle",".git",".gradle-to-ktc")) {
        "Output would overlap Gradle input or build state"
    }
    return output
}

private fun Path.ancestors() = generateSequence(this) { it.parent }

internal fun generate(source: Path, requested: Path?, snapshot: Snapshot, dryRun: Boolean): Migration {
    val hints = hints(source, snapshot)
    val (yaml, initial, distribution) = plan(snapshot, hints)
    val relocates = initial.copies.any { it.from != it.to }
    val output = destination(source, requested ?: if (relocates) source / "ktc-project" else source)
    require(source != output || !relocates) { "Source relocation requires a separate --out directory." }
    if (output != source && source in output.ancestors()) for (p in snapshot.projects) {
        val roots = p.sources.flatMap { it.kotlin + it.java + it.resources + it.res + it.assets } +
            listOf("build", ".gradle", "gradle", "src")
        for (root in roots.filter(::safeRelative).distinct()) {
            require(source.child(join(p.dir,root)) !in output.ancestors()) { "Output overlaps ${p.dir}/$root" }
        }
    }
    val entries = linkedMapOf<String, Entry>()
    fun add(name: String, entry: Entry) {
        require(entries.put(name, entry) == null) { "Several inputs would overwrite $name" }
    }
    if (initial.modules.isNotEmpty()) {
        yaml.forEach { (name, value) -> add(name, Entry(content = value)) }
        if (distribution) Assets.applicationFiles.forEach { (name, value) ->
            add("$APPLICATION_PLUGIN/$name", Entry(content = value))
        }
        add("kotlin", Entry(content = Assets.unixWrapper))
        add("kotlin.bat", Entry(content = Assets.windowsWrapper))
    }
    val copies = if (output == source) emptyList() else initial.copies + listOfNotNull(hints.catalog?.let { Copy(it,it) })
    copies.forEach { copy ->
        val input = source.child(copy.from)
        require(output !in input.ancestors()) { "Output overlaps a source directory." }
        add(copy.to, Entry(source = input))
    }
    require(entries.keys.distinctBy { it.lowercase() }.size == entries.size) { "Output file names collide ignoring case." }
    val report = initial.copy(files = entries.filterValues { it.source == null }.keys.sorted(), copies = copies,
        output = output.toString())
    val migration = Migration(source, output, snapshot, report)
    if (entries.isEmpty()) return migration
    val owned = migration.ownership()
    if (output != source && owned == null)
        require(fs.listOrNull(output).isNullOrEmpty()) { "Use an empty output directory: $output" }
    if (owned == null && fs.exists(migration.metadata)) {
        require(fs.list(migration.metadata).isEmpty()) { "Unrecognized metadata in ${migration.metadata}" }
    }
    val previous = owned?.generated.orEmpty()
    val stale = previous.keys.filter { it !in entries && fs.exists(output.child(it)) }
    require(stale.isEmpty()) { "Stale generated files: ${stale.joinToString()}. Review them or use a fresh --out directory." }
    val hashes = entries.mapValues { it.value.hash }
    val pending = linkedSetOf<String>()
    for ((name, hash) in hashes) {
        val file = output.child(name)
        val meta = fs.metadataOrNull(file)
        if (meta == null) {
            pending += name
            continue
        }
        require(meta.isRegularFile) { "Expected a file at $file" }
        val actual = file.digest()
        if (actual == hash) continue
        require(actual == previous[name]) {
            "Refusing to overwrite an existing or edited file: $file. Use --out with an empty directory."
        }
        pending += name
    }
    if (dryRun) return migration
    val snapshotText = json.encodeToString(snapshot)
    val reportText = json.encodeToString(report)
    val state = Ownership(
        // An identical pre-existing file is reusable. Ownership stays with its author.
        generated = hashes.filterKeys { it in previous || it in pending },
        source = source.toString(), snapshotHash = snapshotText.digest(), reportHash = reportText.digest(),
    )
    if (!fs.exists(migration.metadata)) {
        fs.createDirectories(migration.metadata)
        Platform.chmod(migration.metadata, true)
    }
    // Stage all content and check copies before replacing any existing files.
    val stage = migration.metadata / Uuid.random().toString()
    fs.createDirectory(stage, mustCreate = true)
    try {
        for (name in pending) {
            val item = entries.getValue(name)
            val staged = stage.child(name)
            fs.createDirectories(staged.parent!!)
            if (item.content != null) staged.atomicWrite(item.content, executable = name == "kotlin")
            else fs.copy(requireNotNull(item.source), staged)
            check(staged.digest() == item.hash) { "Input changed during conversion: $name" }
        }
        if (owned != null && (pending.isNotEmpty() || state != owned)) migration.invalidateEvidence()
        for (name in pending) {
            val dest = output.child(name)
            require(!fs.exists(dest) || dest.digest() == previous[name]) { "Concurrent edit of $dest" }
            fs.createDirectories(dest.parent!!)
            fs.atomicMove(stage.child(name), dest)
        }
    } finally { fs.deleteRecursively(stage) }
    val meta = migration.metadata
    meta.child(".gitignore").atomicWrite("*\n")
    meta.child("snapshot.json").atomicWrite(snapshotText)
    meta.child("migration-report.json").atomicWrite(reportText)
    migration.saveState(state)
    return migration
}

internal fun loadMigration(source: Path, requested: Path?): Migration {
    val output = requested?.let { destination(source,it) } ?: listOf(source, source.child("ktc-project")).singleOrNull {
        fs.exists(it.metadataDir().child("state.json"))
    } ?: error("No unique migration found. Run convert first or specify --out.")
    val meta = output.metadataDir()
    val report = meta.child("migration-report.json").decode<MigrationReport>()
    require(report.schema == SCHEMA && report.targetKtc == TARGET) { "Incompatible migration report." }
    val snapshot = meta.child("snapshot.json").decode<Snapshot>()
    io.heapy.gradletoktc.convert.validate(snapshot)
    return Migration(source, output, snapshot, report).also { migration ->
        val state = requireNotNull(migration.ownership())
        require(state.snapshotHash == null || state.snapshotHash == meta.child("snapshot.json").digest()) { "Snapshot was edited. Regenerate it." }
        require(state.reportHash == null || state.reportHash == meta.child("migration-report.json").digest()) { "Migration report was edited. Regenerate it." }
    }
}
