#!/usr/bin/env kotlinr
// Run the linked KTC tests with upstream's Mocha installation on Node.
import java.nio.file.Files
import kotlin.io.path.*
import kotlin.system.exitProcess

require(args.size == 3 && args[0] in listOf("js", "wasmJs")) {
    "Usage: kotlinr web-tests.main.kts <js|wasmJs> PATH_TO_MOCHA_JS REPORT_JSON"
}
val root = Path("web-tests.main.kts").toRealPath().parent
val mocha = Path(args[1]).toRealPath()
val output = Path(args[2]).absolute()
val build = root / "build"
val wasm = args[0] == "wasmJs"
val tests = if (wasm) build / "tasks/_turbine_buildWasmJsAppWasmJsTestDebug/turbine_test.mjs"
    else build / "artifacts/CompiledWebArtifact/turbinejsTestrelease/kotlin-output/turbine_test.mjs"
check(tests.isRegularFile()) { "Link the ${args[0]} tests first. Missing $tests" }

// JS registers tests on import. Wasm exports an initializer that must run inside
// Mocha after its globals are installed. Keep this tiny ESM entry point disposable.
val entry = if (wasm) Files.createTempFile(build, "mocha-", ".mjs") else tests
val status = try {
    if (wasm) entry.writeText("""
        globalThis.kotlinTest = {}
        const { startUnitTests } = await import('./${tests.relativeTo(build).invariantSeparatorsPathString}')
        startUnitTests()
    """.trimIndent())
    ProcessBuilder("node", mocha.toString(), "--no-config", "--no-package", "--fail-zero", "--timeout", "5s",
        "--reporter", "json", "--reporter-option", "output=$output", entry.toString())
        .directory(root.toFile()).inheritIO().start().waitFor()
} finally {
    if (wasm) entry.deleteIfExists()
}
exitProcess(status)
