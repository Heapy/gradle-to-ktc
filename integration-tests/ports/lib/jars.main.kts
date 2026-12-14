// Compare bytecode levels and Java declarations without loading the upstream classes.
@file:Import("../../../tools/lib/common.main.kts", "../../support.main.kts", "reports.main.kts")

import kotlinx.serialization.json.*
import java.io.DataInputStream
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.io.path.*

data class Bytecode(val name: String, val major: Int) {
    fun json() = buildJsonArray { add(name); add(major) }
}

fun classes(jar: Path): Map<Bytecode, Int> {
    val versions = mutableMapOf<Bytecode, Int>()
    ZipFile(jar.toFile()).use { archive ->
        for (entry in archive.entries()) {
            if (!entry.name.endsWith(".class")) continue
            DataInputStream(archive.getInputStream(entry)).use { input ->
                require(input.readInt() == 0xCAFEBABE.toInt()) { "Bad class file in $jar at ${entry.name}" }
                input.readUnsignedShort() // minor
                versions.merge(Bytecode(entry.name, input.readUnsignedShort()), 1, Int::plus)
            }
        }
    }
    require(versions.isNotEmpty()) { "No classes in $jar" }
    return versions
}

fun classResults(original: Path, port: Path) = buildJsonObject {
    val left = classes(original)
    val right = classes(port)
    put("matched", left == right)
    put("gradle", left.values.sum())
    put("ktc", right.values.sum())
    put("onlyGradle", difference(left, right) { it.json() })
    put("onlyKtc", difference(right, left) { it.json() })
}

fun signatures(jar: Path): Map<String, List<String>> {
    val names = classes(jar).keys.map { it.name }
        .filterNot { it.startsWith("META-INF/") || it == "module-info.class" }
        .map { it.removeSuffix(".class").replace('/', '.') }
    require(names.isNotEmpty() && names.none { it.startsWith("-") || it.startsWith("@") }) {
        "Unexpected class names in $jar"
    }
    val java = System.getenv("JAVA_17_HOME") ?: System.getenv("JAVA_HOME")
    val javap = if (java == null) "javap" else Path(java, "bin", "javap").toString()
    val result = mutableMapOf<String, List<String>>()
    // javap prints an unindented declaration per class, followed by its indented members.
    val declarations = Regex("""(?ms)^(\S[^\n]* \{)\n(.*?)^\}""")
    for (batch in names.chunked(100)) {
        val cmd = command(javap, "-protected", "-s", "-constants", "-classpath", jar) + batch
        val text = execute(cmd, Path("."), timeout = 120).expect(0, cmd).replace("\r\n", "\n")
        val blocks = declarations.findAll(text).toList()
        require(blocks.size == batch.size) { "Incomplete javap output for $jar" }
        for ((name, block) in batch.zip(blocks)) {
            val (declaration, body) = block.destructured
            if (declaration.startsWith("public ") || declaration.startsWith("protected ")) {
                result[name] = listOf(declaration) + body.lines().map { it.trim() }.filter { it.isNotEmpty() }.sorted()
            }
        }
    }
    require(result.isNotEmpty()) { "No public classes in $jar" }
    return result
}

fun signatureResults(original: Path, port: Path) = buildJsonObject {
    val left = signatures(original)
    val right = signatures(port)
    val changed = (left.keys + right.keys).filter { left[it] != right[it] }.sorted()
    put("matched", changed.isEmpty())
    put("gradle", left.size)
    put("ktc", right.size)
    put("changed", changed.size)
    put("examples", changed.take(8).jsonStrings())
}
