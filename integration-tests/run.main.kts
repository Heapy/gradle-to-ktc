#!/usr/bin/env kotlinr
// Exercise a native binary or the JVM JAR against real Gradle and Kotlin Toolchain builds.
@file:Import("../tools/lib/common.main.kts", "support.main.kts")

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import kotlin.io.path.*

val distributions = mapOf(
    "7.6.4" to "bed1da33cca0f557ab13691c77f38bb67388119e4794d113e051039b80af9bb1",
    "8.14.5" to "6f74b601422d6d6fc4e1f9a1ab6522f642c2fdcbc15ae33ebd30ba3d7198e854",
    "9.9.3" to "4f2135b741f272acc88c168a52202a0a63fceee0cd61ee753da79694cd2b1e4b",
)
val wrapperHash = "621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8"
val cases = listOf("jvm", "groovy", "java", "root-app", "kmp", "android", "kmp-android", "diagnostics", "repair")
val options = Arguments(args, "kotlinr integration-tests/run.main.kts --binary FILE " +
    "[--case ${cases.joinToString("|")}] [--gradle ${distributions.keys.joinToString("|")}] [--offline] [--work NEW_DIR]")
val program = converter(options.requiredPath("--binary").toRealPath())
val case = options.choice(options.option("--case") ?: "jvm", cases)
val gradle = options.choice(options.option("--gradle") ?: "9.9.3", distributions.keys)
val work = options.path("--work")
val offline = if (options.flag("--offline")) listOf("--offline") else emptyList()
options.positional(0)

fun project(directory: Path): Path {
    val fixtures = integrationRoot / "fixtures"
    val fixture = if (case in setOf("jvm", "groovy", "repair")) "jvm" else case
    val source = directory / if (case == "root-app") "greet" else "Gradle project"
    val ignore = if (case in setOf("groovy", "java")) ".gradle.kts" else ".gradle"
    copyTree(fixtures / fixture, source) { !it.name.endsWith(ignore) }
    when (case) {
        "jvm", "groovy" -> Files.writeString(source / "gradle.properties", "\norg.gradle.parallel=true\n", CREATE, APPEND)
        "kmp" -> {
            // A custom Gradle target name must still map to KTC's jvm platform.
            val config = source / "build.gradle.kts"
            config.writeText(config.readText().replace("jvm()", "jvm(\"desktop\")")
                .replace("jvmTest.dependencies", "getByName(\"desktopTest\").dependencies"))
            for (kind in listOf("Main", "Test")) {
                (source / "src/jvm$kind").moveTo(source / "src/desktop$kind")
            }
        }
        "kmp-android" -> for (folder in listOf("commonMain", "jvmMain", "jvmTest")) {
            copyTree(fixtures / "kmp/src" / folder, source / "src" / folder)
        }
        "repair" -> {
            val library = source / "libs/messages"
            val file = "src/test/kotlin/EnvironmentTest.kt"
            (fixtures / "repair/EnvironmentTest.kt").copyTo(library / file)
            (library / "build.gradle.kts").appendText("\ntasks.test { environment(\"MESSAGE_LANGUAGE\", \"en\") }\n")
        }
    }
    copyTree(integrationRoot / "wrapper", source)
    val wrapper = source / "gradle/wrapper"
    check((wrapper / "gradle-wrapper.jar").sha256() == wrapperHash)
    val properties = wrapper / "gradle-wrapper.properties"
    properties.writeText(properties.readText().replace("9.9.3", gradle)
        .replace(distributions.getValue("9.9.3"), distributions.getValue(gradle)))
    return source
}

fun runProgram(cwd: Path, args: List<String>, expect: Int = 0): String {
    println("+ " + args.joinToString(" "))
    return execute(args, cwd, System.getenv() - "MESSAGE_LANGUAGE").expect(expect, args)
}

// Launch only this checked-in sample. The general-purpose verifier never runs an application.
fun launch(source: Path, target: Path, dist: JsonObject) {
    runProgram(source, command(source / "gradlew$batchSuffix") + offline + ":app:installDist")
    runProgram(target, command(target / "kotlin$batchSuffix", "do", "installDist", "-m", "app"))
    val name = dist.array("launchers").first().jsonPrimitive.content + batchSuffix
    val original = (source / "app/build/install").listDirectoryEntries().map { it / name }.single { it.isRegularFile() }
    val converted = target / "build/tasks/_app_installDist@application" / dist.text("directory") / name
    for (script in listOf(original, converted)) {
        val output = runProgram(script.parent, command(script)).trim()
        check(output == "gradle → ktc") { "Unexpected greeting: $output" }
    }
}

fun checkDiagnostics(snapshot: JsonObject, report: JsonObject) {
    val root = snapshot.objects("projects").first()
    val jvm = root.obj("jvm")
    check(jvm.obj("testProperties") == buildJsonObject { put("test.mode", "debug") })
    check(jvm.array("localTestProperties") == listOf("test.binaries").jsonStrings())
    check(jvm.array("additionalTestTargets") == listOf("otherRuntime").jsonStrings())
    check(root.objects("dependencies").any { it["coordinate"] == JsonPrimitive("org.junit.jupiter:junit-jupiter:5.13.4") })
    val blocked = report.objects("diagnostics").filter { it.text("severity") == "blocking" }.map { it.text("code") }
    check(blocked.containsAll(listOf("REPOSITORY", "CUSTOM_CODE_GENERATION", "DEPENDENCY_SEMANTICS",
        "TEST_INPUT_PATH", "TEST_TARGETS"))) { report }
}

fun repair(target: Path, report: JsonObject, before: JsonObject) {
    val verification = before.obj("verification")
    check(!before.bool("success") && !verification.bool("passed"))
    check(verification.objects("steps").any { it.text("name") == "KTC tests" && !it.bool("success") })
    check(report.objects("diagnostics").any { it.text("code") == "TASK_ENVIRONMENT" })
    val module = target / "libs/messages/module.yaml"
    val text = module.readText()
    check("MESSAGE_LANGUAGE" !in text)
    val setting = "  jvm:\n    test:\n      extraEnvironment:\n        MESSAGE_LANGUAGE: \"en\"\n"
    val section = "\nsettings:\n"
    module.writeText(if (section in text) {
        check("\n  jvm:\n" !in text)
        text.replaceFirst(section, section + setting)
    } else text + section + setting)
}

fun checkModules(source: Path, target: Path, report: JsonObject, verification: JsonObject) {
    val modules = verification.objects("modules").associateBy { it.text("module") }
    fun ktc(module: String = ":") = modules.getValue(module).obj("ktc")
    when (case) {
        "java" -> {
            check(modules.keys == setOf(":api", ":utils"))
            check("//utils: exported" in (target / "api/module.yaml").readText())
            check(ktc(":api").obj("jar").obj("api").text("example/Api.class").isNotEmpty())
            check(ktc(":utils").obj("jar").obj("api").text("example/Util.class").isNotEmpty())
        }
        "root-app" -> {
            check(modules.keys == setOf(":") && ktc().array("tests").size == 1)
            check(ktc().obj("jar").obj("classes").text("example/English.class") == "61")
            check(report.array("copies").isEmpty())
            runProgram(target, command(target / "kotlin$batchSuffix", "do", "installDist", "-m", "greet"))
            val installed = target / "build/tasks/_greet_installDist@application/greet/bin/greet$batchSuffix"
            check(runProgram(target, command(installed, "KTC")).trim() == "Hello, KTC")
        }
        "kmp-android" -> {
            check(modules.keys == setOf(":") && ktc().array("tests").size == 2)
            check("example/AndroidKt.class" in ktc().obj("aar").obj("classes"))
        }
        "kmp" -> {
            check(modules.keys == setOf(":") && ktc().array("tests").size == 1)
            check("allWarningsAsErrors: true" in (target / "module.yaml").readText())
            val klibs = ktc().obj("klibs")
            check(modules.getValue(":").obj("gradle").obj("klibs") == klibs)
            check(klibs.obj("linuxX64").obj("packageMetadata").array("package_example").isNotEmpty())
            for (platform in listOf("linuxX64", "jvm")) {
                check((target / "src@$platform").listDirectoryEntries("*.kt").isNotEmpty())
            }
        }
        "android" -> {
            check(modules.keys == setOf(":") && ktc().array("tests").size == 1)
            val apk = ktc().obj("apk")
            check(apk.text("applicationId") == "example.play" && apk.text("versionCode") == "3")
            check(apk.text("minSdk") == "24" && apk.text("targetSdk") == "36" && apk.text("dexFiles").toInt() > 0)
            check("string/app_name" in apk.obj("resources"))
            check("assets/messages/help.txt" in apk.obj("packagedFiles"))
            check("res/raw/example.txt" in apk.obj("packagedFiles"))
            check(ktc().obj("dependencies").array("runtimeClasspath").isNotEmpty())
            check((target / "src/AndroidManifest.xml").exists() && (target / "res/values/strings.xml").exists())
        }
        else -> {
            check(modules.keys == setOf(":app", ":core"))
            check(ktc(":core").array("tests").size == if (case == "repair") 2 else 1)
            check("greeting.txt" in ktc(":core").obj("jar").obj("resources"))
            check("\$libs.serialization.json: exported" in (target / "libs/messages/module.yaml").readText())
            val dist = ktc(":app").obj("distribution")
            check(dist == modules.getValue(":app").obj("gradle").obj("distribution"))
            check(dist.array("projects") == listOf(":app", ":core").jsonStrings())
            if (case == "groovy") {
                check(dist.array("launchers").first() == JsonPrimitive("bin/greeter"))
                check(dist.array("defaultJvmArgs") == listOf("-Dsample.message=hello world").jsonStrings())
            }
            launch(source, target, dist)
        }
    }
}

fun exercise(directory: Path) {
    val source = project(directory)
    val originals = Files.walk(source).use { paths ->
        paths.filter { it.isRegularFile() }.toList().associateWith { it.readBytes() }
    }
    val target = if (case == "root-app") source else directory / "converted"
    fun invoke(verb: String, vararg extra: String, expect: Int = 0): String {
        val dest = if (verb == "inspect" || target == source) emptyList() else command("--out", target)
        return runProgram(directory, program + command(verb, source) + dest + offline + "--json" + extra, expect)
    }
    fun read(name: String) = (target / ".gradle-to-ktc/$name.json").readJson()

    val capture = invoke("inspect")
    val snapshot = capture.parseJson()
    check(snapshot.getValue("schema") == JsonPrimitive(1) && snapshot.text("gradleVersion") == gradle)
    val file = directory / "snapshot.json"
    file.writeText(capture)
    val planned = invoke("convert", "--dry-run", "--from-snapshot", file.toString(),
        expect = if (case == "diagnostics") 1 else 0).parseJson()
    check(!(target / ".gradle-to-ktc").exists())
    if (case == "diagnostics") {
        check("never-export-this" !in capture && source.toString() !in capture)
        check(!(source / "build/generated/api").exists() && !target.exists())
        checkDiagnostics(snapshot, planned)
    } else {
        val report = invoke("convert", "--from-snapshot", file.toString()).parseJson()
        check(report == planned && report == read("migration-report"))
        if (case == "repair") repair(target, report, invoke("verify", expect = 1).parseJson())
        val result = invoke("verify").parseJson()
        check(result.keys == setOf("output", "verification", "success", "diagnostics"))
        check(result == read("result") && result.bool("success"))
        val verified = result.obj("verification")
        check(verified.bool("passed") && verified.objects("steps").all { it.bool("success") })
        checkModules(source, target, read("migration-report"), verified)

        // Re-running conversion is idempotent and must refuse to replace local edits.
        val files = read("migration-report").array("files").map { it.jsonPrimitive.content }
        val generated = files.associate { target / it to (target / it).readBytes() }
        invoke("convert", expect = if (case == "repair") 2 else 0)
        check(generated.all { (path, bytes) -> path.readBytes().contentEquals(bytes) })
        val module = target / files.first { it.endsWith("module.yaml") && !it.startsWith("ktc-plugins/") }
        val initial = module.readBytes()
        val edited = initial + "\n# edited by user\n".toByteArray()
        module.writeBytes(edited)
        try {
            invoke("convert", expect = 2)
            check(module.readBytes().contentEquals(edited))
        } finally {
            module.writeBytes(initial)
        }
    }
    check(originals.all { (path, bytes) -> path.readBytes().contentEquals(bytes) })
    println("PASS $case on Gradle $gradle")
}

if (work != null) {
    work.parent?.createDirectories()
    exercise(work.createDirectory().toRealPath())
} else {
    temporary("gradle-to-ktc-test-", block = ::exercise)
}
