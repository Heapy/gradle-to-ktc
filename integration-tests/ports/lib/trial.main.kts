// Run one pinned project with an isolated environment and a durable command log.
@file:Import("../../../tools/lib/common.main.kts", "../../support.main.kts", "sources.main.kts", "../overlays.main.kts")

import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

val applications = setOf("argo-workflows-mcp", "kodkod", "jansi-test", "repo.kotlin.link", "snowflake-mcp")
val kwasmModules = mapOf(
    "wasm-core" to "core", "wasm-wasi" to "wasi", "wasm-snapshot" to "snapshot",
    "wasm-wat" to "test-support-wat", "wasm-bindgen-ksp" to "bindgen-ksp",
)

fun trialEnvironment(pin: JsonObject, getenv: (String) -> String? = System::getenv): Map<String, String> {
    val allowed = setOf(
        "PATH", "HOME", "USER", "LOGNAME", "TMPDIR", "LANG", "LC_ALL", "JAVA_HOME", "GRADLE_USER_HOME",
        "ANDROID_HOME", "ANDROID_SDK_ROOT", "CORRETTO_8_HOME", "CORRETTO_11_HOME", "CORRETTO_17_HOME",
        "CORRETTO_21_HOME", "SystemRoot", "USERPROFILE", "TEMP", "TMP", "PATHEXT", "ComSpec", "LOCALAPPDATA",
    )
    // On Windows a lookup for PATH also finds Path, whereas iterating the map preserves its spelling.
    val env = mutableMapOf<String, String>()
    for (name in allowed) getenv(name)?.let { env[name] = it }
    val java = getenv("JAVA_${pin.text("jdk")}_HOME") ?: env["JAVA_HOME"]
    if (java != null) {
        env["JAVA_HOME"] = java
        env["PATH"] = Path(java, "bin").toString() + File.pathSeparator + env.getValue("PATH")
    }
    env["TERM"] = "dumb"
    env["PLAYWRIGHT_SKIP_BROWSER_GC"] = "1"
    env["GRADLE_OPTS"] = "-Dorg.gradle.workers.max=3 -Dorg.gradle.daemon.idletimeout=60000"
    return env
}

// ProcessBuilder can resolve a bare "java" using the parent JVM's PATH before applying the child environment.
fun trialJava(env: Map<String, String>): String = env["JAVA_HOME"]?.let {
    Path(it, "bin", if (windows) "java.exe" else "java").toString()
} ?: "java"

class Replay(trial: Trial, binary: Path) {
    val name = trial.name
    val source = trial.source
    val port = trial.port
    val logs = trial.logs
    val pin = projects.obj(name)
    val env = trialEnvironment(pin)
    val java = trialJava(env)
    val program = converter(binary, java)

    fun run(label: String, args: List<String>, cwd: Path = source, report: Boolean = false, review: Boolean = false): String {
        println("$name · $label")
        val log = logs / "$label.log"
        val result = execute(args, cwd, env, timeout = 2400,
            stdout = if (report) null else log, stderr = log, mergeErrors = !report)
        (logs / "$label-status.json").save(buildJsonObject {
            put("command", args.jsonStrings())
            put("exit", result.code)
        })
        check(result.code == 0 || review && result.code == 1) { "$label exited ${result.code}. See $log" }
        return result.output
    }

    fun cli(verb: String, vararg options: String): JsonObject {
        val dest = if (verb == "inspect") emptyList() else command("--out", port)
        val args = program + command(verb, source, "--json") + options + dest
        val data = run(verb, args, report = true, review = verb != "inspect").parseJson()
        (logs / "$verb.json").save(data)
        return data
    }

    fun convert(archive: Path?, raw: Boolean) {
        (logs / "source.json").save(pin)
        fetch(pin, source, archive)
        val snapshot = cli("inspect")
        check(snapshot.text("gradleVersion") == pin.text("gradle")) { "Unexpected Gradle version" }
        port.parent.createDirectories()
        val plan = cli("convert", "--from-snapshot", (logs / "inspect.json").toString())
        if (!raw) applyOverlay(name, source, port)
        for (file in source.listDirectoryEntries()) {
            if (file.isRegularFile() && listOf("license", "notice", "copying").any { file.name.startsWith(it, true) }) {
                file.copyTo(port / file.name, overwrite = true)
            }
        }
        val blocked = plan.objects("diagnostics").filter { it.text("severity") == "blocking" }.map { it.text("code") }
        println("Generated $port\nBlocking diagnostics before overlays ${blocked.toSortedSet()}")
    }

    fun gradle(label: String, vararg tasks: String) {
        run(label, command(source / "gradlew$batchSuffix", "--console=plain", "--no-configuration-cache",
            "--max-workers=2") + tasks)
    }

    fun ktc(label: String, vararg args: String, review: Boolean = false) {
        run(label, command(port / "kotlin$batchSuffix") + args, port, review = review)
    }

    fun script(label: String, script: String, vararg args: String) {
        run(label, command("kotlinr$batchSuffix", port / "$script.main.kts") + args, port)
    }

    fun test() {
        when (name) {
            in applications -> {
                cli("verify")
                when (name) {
                    "jansi-test" -> {
                        gradle("jdk-matrix", ":app:jdk8", ":app:jdk11", ":app:jdk17", ":app:jdk21")
                        script("matrix", "matrix")
                    }
                    "repo.kotlin.link" -> {
                        gradle("install-gradle", "installDist")
                        ktc("install", "task", ":repo.kotlin.link:installDist@application")
                        val dists = mapOf(
                            "gradle" to source / "build/install/repo",
                            "ktc" to port / "build/tasks/_repo.kotlin.link_installDist@application/repo",
                        )
                        for ((side, dist) in dists) {
                            run("smoke-$side", command(java, "-cp", (dist / "lib").toString() + File.separator + "*",
                                portsRoot / "RepoSmoke.java"))
                        }
                    }
                }
            }
            "kwasm" -> {
                val tasks = kwasmModules.values.map { ":$it:" + if (it == "bindgen-ksp") "test" else "jvmTest" }
                gradle("expanded-jvm", *tasks.toTypedArray(), ":core:jvmJar", "-Pkotlin.compiler.execution.strategy=in-process")
                for (module in kwasmModules.keys) ktc("$module-test", "test", "-p", "jvm", "-m", module)
                ktc("cli-build", "build", "-p", "jvm", "-m", "wasm-cli")
            }
            "turbine" -> {
                gradle("gradle-jvm", "jvmTest", "jvmJar")
                ktc("jvm-test", "test", "-p", "jvm")
            }
            "kotlin-logging" -> {
                gradle("gradle-jvm", "jvmTest", "logbackTest", "jvmJar")
                ktc("jpms", "task", ":kotlin-logging:modularJar@jpms")
                ktc("jvm-test", "test", "-p", "jvm")
            }
            "kotlinx.collections.immutable" -> {
                gradle("gradle-jvm", ":kotlinx-collections-immutable:jvmTest", ":kotlinx-collections-immutable:jvmJar")
                ktc("jpms", "task", ":core:modularJar@jpms")
                ktc("jvm-test", "test", "-p", "jvm", "-m", "core")
            }
            "kotlinpoet", "mockito-kotlin" -> {
                if (name == "kotlinpoet") {
                    gradle("gradle-jvm", ":kotlinpoet:jvmTest", ":kotlinpoet:jvmJar",
                        ":interop:kotlin-metadata:test", ":interop:ksp:test", ":interop:ksp:test-processor:test")
                } else {
                    gradle("gradle-jvm", ":mockito-kotlin:test", ":tests:test", ":no-coroutine-tests:test")
                }
                ktc("final-build", "build", "-p", "jvm")
                ktc("final-stock", "test", "-p", "jvm", review = true)
                script("isolated", "retest")
            }
            else -> error("No test plan for $name")
        }
    }

    fun platforms() {
        require(name == "turbine")
        gradle("gradle-platforms", "macosArm64Test", "jsNodeTest", "wasmJsNodeTest")
        ktc("common-native", "test", "-p", "macosArm64")
        ktc("link-js", "task", ":turbine:linkJsTest")
        ktc("wasm-browser", "test", "-p", "wasmJs")
        val mocha = source / "build/js/node_modules/mocha/bin/mocha.js"
        for ((target, label) in mapOf("js" to "js-mocha", "wasmJs" to "wasm-mocha")) {
            script(label, "web-tests", target, mocha.toString(), (logs / "$label.json").toString())
        }
    }
}
