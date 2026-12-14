// Per-project checks are separate from conversion diagnostics and the stock runner's exit code.
@file:Import("../../../tools/lib/common.main.kts", "sources.main.kts", "reports.main.kts", "jars.main.kts", "trial.main.kts")

import kotlinx.serialization.json.*
import java.nio.file.Files
import kotlin.io.path.*

fun compareTrial(trial: Trial, platforms: Boolean): JsonObject {
    val (name, source, port, logs) = trial
    val checks = linkedMapOf<String, JsonObject>()
    fun suite(module: String, directory: String = "", task: String = "jvmTest", independent: Boolean = false) {
        val left = source / directory / "build/test-results" / task
        val reports = if (independent) "reports-independent" else "reports"
        checks[module] = testResults(left, port / "build" / reports / module / "jvm")
    }
    fun jar(directory: String, task: String, pattern: String) {
        val left = (source / directory / "build/libs").listDirectoryEntries(pattern).single()
        val right = (port / "build/tasks" / task).listDirectoryEntries("*.jar").single()
        checks["classNamesAndVersions"] = classResults(left, right)
        checks["javaSignatures"] = signatureResults(left, right)
    }
    when (name) {
        in applications -> {
            val result = (logs / "verify.json").readJson()
            val verified = result.obj("verification")
            checks["verification"] = buildJsonObject {
                put("passed", verified.bool("passed"))
                put("accepted", result.bool("success"))
                val blocked = verified.objects("differences").filter { it.text("severity") == "blocking" }
                put("blocking", blocked.map { it.text("code") }.toSortedSet().jsonStrings())
            }
            if (name != "repo.kotlin.link") checks["jvm"] = verificationCases(verified.objects("modules"))
            if (name == "jansi-test") {
                for (jdk in listOf("jdk8", "jdk11", "jdk17", "jdk21")) {
                    checks[jdk] = testResults(source / "app/build/test-results" / jdk, port / "build/matrix" / jdk)
                }
            } else if (name == "repo.kotlin.link") {
                fun probes(side: String) = (logs / "smoke-$side.log").readLines().filter { it.startsWith("PROBE ") }
                val reference = probes("gradle")
                checks["loopback"] = buildJsonObject {
                    put("passed", reference.size == 6 && reference == probes("ktc"))
                    put("requests", reference.jsonStrings())
                }
            }
        }
        "kwasm" -> {
            for (dir in kwasmModules.keys) suite(dir, dir, if (dir == "wasm-bindgen-ksp") "test" else "jvmTest")
            val path = "io/heapy/kwasm/ValidatedStackChecks.kt"
            val original = source / "wasm-core/build/generated/validatedStackChecks/kotlin" / path
            val converted = port / "build/tasks/_wasm-core_generate@stack-checks" / path
            checks["generator"] = buildJsonObject { put("passed", Files.mismatch(original, converted) == -1L) }
            jar("wasm-core", "_wasm-core_jarJvm", "core-jvm-*.jar")
        }
        "turbine" -> {
            suite("turbine")
            jar("", "_turbine_jarJvm", "*-jvm.jar")
            if (platforms) {
                val reports = mapOf(
                    "macosArm64" to "common-native.log", "js" to "js-mocha.json",
                    "wasmJs" to "wasm-mocha.json", "wasmJsChromium" to "wasm-browser.log",
                )
                for ((target, file) in reports) {
                    checks[target] = turbinePlatform(target, source / "build/test-results", logs / file)
                }
            }
        }
        "kotlin-logging" -> {
            suite(name)
            suite("logback-tests", task = "logbackTest")
            jar("", "_kotlin-logging_modularJar@jpms", "*-jvm-*.jar")
        }
        "kotlinx.collections.immutable" -> {
            suite("core", "core")
            jar("core", "_core_modularJar@jpms", "*-jvm-*.jar")
        }
        "kotlinpoet" -> {
            suite(name, name, independent = true)
            suite("kotlin-metadata", "interop/kotlin-metadata", "test", true)
            suite("test-processor", "interop/ksp/test-processor", "test", true)
            jar(name, "_kotlinpoet_jarJvm", "kotlinpoet-jvm-*.jar")
            val warnings = (logs / "final-build.log").useLines { lines ->
                lines.count { it.startsWith("WARNING: ") &&
                    !it.startsWith("WARNING: Argument '-module-name' is passed multiple times:") }
            }
            checks["compilerWarnings"] = buildJsonObject {
                put("passed", warnings == 0)
                put("unexpected", warnings)
            }
        }
        "mockito-kotlin" -> {
            for (module in listOf(name, "tests", "no-coroutine-tests")) suite(module, module, "test", true)
            jar(name, "_mockito-kotlin_jarJvm", "mockito-kotlin-*.jar")
        }
        else -> error("No comparison for $name")
    }
    if (name in setOf("kotlinpoet", "mockito-kotlin")) {
        checks["stockRunner"] = buildJsonObject {
            put("passed", (logs / "final-stock-status.json").readJson().text("exit") == "0")
        }
    }
    return JsonObject(checks)
}

fun scopedChecksPassed(checks: JsonObject): Boolean = checks.isNotEmpty() && checks.values.all {
    val result = it.jsonObject
    result.bool(if ("passed" in result) "passed" else "matched")
}
