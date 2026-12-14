// Support shared by the standalone maintainer and test scripts.
@file:Repository("https://repo.maven.apache.org/maven2/")
@file:Repository("https://repo1.maven.org/maven2/")
@file:DependsOn("org.jetbrains.kotlinx:kotlinx-serialization-json-jvm:1.11.0")
@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.io.path.*
import kotlin.system.exitProcess

// A cached main-kts script can retain the first checkout's __FILE__ across invocations.
val repoRoot: Path by lazy {
    generateSequence(Path("").toRealPath()) { it.parent }
        .firstOrNull { (it / "project.yaml").isRegularFile() && (it / "tools/lib/common.main.kts").isRegularFile() }
        ?: error("Run this script from the gradle-to-ktc checkout")
}
val windows = System.getProperty("os.name").startsWith("Windows")
val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

fun String.parseJson() = Json.parseToJsonElement(this).jsonObject
fun Path.readJson() = readText().parseJson()
fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
fun JsonObject.obj(key: String) = getValue(key).jsonObject
fun JsonObject.array(key: String) = getValue(key).jsonArray
fun JsonObject.objects(key: String) = array(key).map { it.jsonObject }
fun JsonObject.bool(key: String) = getValue(key).jsonPrimitive.boolean
fun JsonElement.pretty() = prettyJson.encodeToString(JsonElement.serializer(), this)
fun Path.save(data: JsonElement) = writeText(data.pretty() + "\n")
fun Iterable<String>.jsonStrings() = JsonArray(map { JsonPrimitive(it) })

fun ByteArray.sha256(): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(this))

fun Path.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().buffered().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return HexFormat.of().formatHex(digest.digest())
}

fun Path.makeExecutable() {
    if (!windows) setPosixFilePermissions(java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"))
}

@OptIn(ExperimentalPathApi::class)
fun <T> temporary(prefix: String, parent: Path? = null, block: (Path) -> T): T {
    val dir = (if (parent == null) Files.createTempDirectory(prefix) else Files.createTempDirectory(parent, prefix))
        .toRealPath()
    try {
        return block(dir)
    } finally {
        dir.deleteRecursively()
    }
}

// Read named options first. Validate the remaining positional arguments before doing any work.
class Arguments(args: Array<String>, val usage: String) {
    private val rest = args.toMutableList()
    init {
        if ("--help" in rest || "-h" in rest) {
            println("Usage: $usage")
            exitProcess(0)
        }
    }

    fun invalid(message: String): Nothing {
        System.err.println("$message\nUsage: $usage")
        exitProcess(2)
    }

    fun flag(name: String) = rest.remove(name)

    fun values(name: String, count: Int): List<String>? {
        val i = rest.indexOfFirst { it == name || it.startsWith("$name=") }
        if (i < 0) return null
        val opt = rest.removeAt(i)
        if (opt != name) rest.add(i, opt.substringAfter('='))
        return List(count) {
            if (i >= rest.size || rest[i].startsWith("--") || rest[i].isEmpty()) invalid("Missing value for $name")
            rest.removeAt(i)
        }
    }

    fun option(name: String) = values(name, 1)?.single()
    fun path(name: String) = option(name)?.let { Path(it).absolute().normalize() }
    fun requiredPath(name: String) = path(name) ?: invalid("Missing $name")

    fun positional(count: Int): List<String> {
        if (rest.any { it.startsWith("-") } || rest.size != count) invalid("Unexpected arguments: $rest")
        return rest
    }

    fun choice(value: String, choices: Collection<String>): String {
        if (value !in choices) invalid("Expected one of ${choices.joinToString()}, got $value")
        return value
    }
}
