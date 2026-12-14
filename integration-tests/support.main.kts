// Process handling for the integration fixtures and pinned projects.
@file:Import("../tools/lib/common.main.kts")

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.TimeUnit
import kotlin.io.path.*

val integrationRoot = repoRoot / "integration-tests"
val batchSuffix = if (windows) ".bat" else ""

fun copyTree(source: Path, target: Path, include: (Path) -> Boolean = { true }) {
    Files.walk(source).use { paths ->
        for (path in paths) {
            require(!path.isSymbolicLink()) { "Unexpected link $path" }
            val dest = target / path.relativeTo(source)
            if (path.isDirectory()) dest.createDirectories()
            else if (include(path)) Files.copy(path, dest, REPLACE_EXISTING)
        }
    }
}

fun command(vararg args: Any) = args.map { it.toString() }
fun converter(binary: Path, java: String = "java") =
    if (binary.extension == "jar") command(java, "-jar", binary) else command(binary)

data class Execution(val code: Int, val output: String)

// Redirect to files so a large build cannot block on a full pipe while the parent waits.
fun execute(
    command: List<String>,
    cwd: Path,
    env: Map<String, String> = System.getenv(),
    timeout: Long = 1800,
    stdout: Path? = null,
    stderr: Path? = null,
    mergeErrors: Boolean = false,
): Execution {
    val capture = stdout ?: Files.createTempFile("gradle-to-ktc-", ".out")
    try {
        val builder = ProcessBuilder(command).directory(cwd.toFile()).redirectOutput(capture.toFile())
        builder.environment().apply {
            clear()
            putAll(env)
            remove("KOTLIN_RUNNER")
            if (windows) {
                // kotlinc.bat appends its command line to the inherited KOTLIN_OPTS.
                remove("_KOTLIN_RUNNER")
                remove("KOTLIN_OPTS")
            }
        }
        when {
            mergeErrors -> builder.redirectErrorStream(true)
            stderr != null -> builder.redirectError(stderr.toFile())
            else -> builder.redirectError(ProcessBuilder.Redirect.INHERIT)
        }
        val process = builder.start()
        process.outputStream.close()
        try {
            check(process.waitFor(timeout, TimeUnit.SECONDS)) { "Timed out after ${timeout}s: $command" }
        } finally {
            if (process.isAlive) {
                process.descendants().use { children -> children.toList().asReversed().forEach { it.destroyForcibly() } }
                process.destroyForcibly().waitFor()
            }
        }
        return Execution(process.exitValue(), if (stdout == null) capture.readText() else "")
    } finally {
        if (stdout == null) capture.deleteIfExists()
    }
}

fun Execution.expect(code: Int, args: List<String>): String {
    check(this.code == code) { "Expected exit $code, got ${this.code} for $args\n${output.takeLast(5000)}" }
    return output
}
