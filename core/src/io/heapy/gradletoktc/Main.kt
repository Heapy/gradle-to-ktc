package io.heapy.gradletoktc

import io.heapy.gradletoktc.model.*
import io.heapy.gradletoktc.runtime.*
import okio.Path

private const val USAGE = """gradle-to-ktc $VERSION — Gradle to Kotlin Toolchain $TARGET

Usage: gradle-to-ktc <command> [Gradle directory] [options]

  inspect    Print the evaluated Gradle snapshot as JSON
  convert    Generate KTC configuration and a migration report
  verify     Compare Gradle and KTC builds, tests, dependencies and artifacts

  --out DIR             Use a separate KTC output directory
  --from-snapshot FILE  Convert an existing inspection without executing Gradle
  --target-ktc VERSION  Use the bundled wrapper ($TARGET)
  --offline             Run Gradle in offline mode
  --dry-run             Plan conversion without writing KTC files
  --json                Print a machine-readable result
  --help, --version

Examples:
  gradle-to-ktc convert . --out ../ktc-copy --dry-run
  gradle-to-ktc convert . --out ../ktc-copy
  gradle-to-ktc verify . --out ../ktc-copy

Use trusted builds. Gradle evaluation and KTC verification execute project code.
Edit the generated build directly and run verify again to check changes.
Exit codes: 0 success, 1 incomplete migration or failed parity, 2 setup or usage error."""

internal data class Options(
    val command: String,
    val source: Path,
    val output: Path?,
    val snapshot: Path?,
    val dryRun: Boolean,
    val offline: Boolean,
    val asJson: Boolean,
)

internal fun parse(args: List<String>): Options {
    val command = args.first()
    require(command in setOf("inspect", "convert", "verify")) { "Unknown command '$command'. See --help." }
    var root: String? = null
    val options = mutableMapOf<String, String>()
    var index = 1
    while (index < args.size) {
        val token = args[index++]
        if (!token.startsWith("-")) {
            require(root == null) { "Expected a single project directory" }
            root = token
            continue
        }
        val name = token.substringBefore('=')
        require(name !in options) { "Repeated option $name" }
        options[name] = when (name) {
            "--out", "--target-ktc", "--from-snapshot" -> {
                val value = if ('=' in token) token.substringAfter('=') else args.getOrNull(index++)
                require(!value.isNullOrBlank() && !value.startsWith("-")) { "Missing value for $name" }
                value
            }
            "--offline", "--dry-run", "--json" -> {
                require('=' !in token) { "Unexpected value for $name" }
                "true"
            }
            else -> error("Unknown option $token")
        }
    }
    require(command == "convert" || options.keys.none { it in setOf("--from-snapshot","--dry-run") }) {
        "--from-snapshot and --dry-run apply only to convert."
    }
    require(command != "inspect" || "--out" !in options) { "inspect writes to stdout. Redirect it to a JSON file." }
    require((options["--target-ktc"] ?: TARGET) == TARGET) { "Only KTC $TARGET is bundled in $VERSION." }
    val source = fs.canonicalize(absolute(root ?: "."))
    require(fs.metadata(source).isDirectory) { "Expected a directory: $source" }
    return Options(command, source, options["--out"]?.let(::absolute), options["--from-snapshot"]?.let(::absolute),
        "--dry-run" in options, "--offline" in options, "--json" in options)
}

internal fun execute(args: List<String>): Int {
    if (args.isEmpty() || "--help" in args || "-h" in args) {
        println(USAGE)
        return 0
    }
    if (args == listOf("--version")) {
        println(VERSION)
        return 0
    }
    val options = parse(args)
    val gradle = Gradle(options.source, options.offline)
    when (options.command) {
        "inspect" -> {
            println(json.encodeToString(gradle.inspect()))
            return 0
        }
        "convert" -> {
            val snapshot = options.snapshot?.decode<Snapshot>() ?: gradle.inspect()
            val migration = generate(options.source, options.output, snapshot, options.dryRun)
            if (options.asJson) println(json.encodeToString(migration.report))
            else {
                if (options.dryRun) println("Dry run. No migration files written.")
                println(migration.describe())
                migration.report.files.forEach { println("  $it") }
            }
            return if (migration.report.blocked || migration.report.modules.isEmpty()) 1 else 0
        }
        else -> return verifyMigration(options, loadMigration(options.source, options.output))
    }
}

fun mainCli(args: Array<String>) {
    val code = try {
        execute(args.toList())
    } catch (e: Exception) {
        Platform.stderr("gradle-to-ktc: ${e.message ?: e::class.simpleName}")
        2
    }
    if (code != 0) Platform.exit(code)
}
