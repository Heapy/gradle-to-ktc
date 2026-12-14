#!/usr/bin/env kotlinr
// Local regression checks for the evidence and download checks used by the public project trials.
@file:Import("../../tools/lib/common.main.kts", "../../tools/lib/testing.main.kts", "../support.main.kts",
    "lib/sources.main.kts", "lib/reports.main.kts", "lib/jars.main.kts", "lib/trial.main.kts",
    "lib/compare-trial.main.kts")

import kotlinx.serialization.json.*
import org.apache.commons.compress.archivers.tar.*
import java.nio.ByteBuffer
import java.nio.file.Path
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.*

fun fixture(name: String, run: (Path) -> Unit) = test(name) {
    temporary("replay-", block = run)
}

test("all upstream pins are complete") {
    for (name in projects.keys) {
        val pin = projects.obj(name)
        check(name == pin.text("repository").substringAfter('/'))
        check(pin.text("commit").matches(Regex("[0-9a-f]{40}")))
        for (key in listOf("archiveSha256", "wrapperSha256", "distributionSha256")) {
            check(pin.text(key).matches(Regex("[0-9a-f]{64}")))
        }
        check(pin.text("jdk") in setOf("17", "25"))
    }
}

test("select the requested JDK and pass only the allowed environment to builds") {
    val host = sortedMapOf(String.CASE_INSENSITIVE_ORDER,
        "Path" to "tools", "JAVA_HOME" to "default", "JAVA_25_HOME" to "selected", "GH_TOKEN" to "private")
    val env = trialEnvironment(buildJsonObject { put("jdk", "25") }, host::get)
    check(env["JAVA_HOME"] == "selected")
    check(Path(trialJava(env)).parent == Path("selected", "bin"))
    check(env["PATH"] == Path("selected", "bin").toString() + java.io.File.pathSeparator + "tools")
    check("GH_TOKEN" !in env && "JAVA_25_HOME" !in env)
}

fun archive(file: Path, entries: Map<String, String>) {
    TarArchiveOutputStream(GZIPOutputStream(file.outputStream())).use { tar ->
        for ((path, text) in entries) {
            val content = text.toByteArray()
            tar.putArchiveEntry(TarArchiveEntry(path).apply { size = content.size.toLong() })
            tar.write(content)
            tar.closeArchiveEntry()
        }
    }
}

fixture("check archive, wrapper and distribution before starting a build") { dir ->
    val wrapper = "fixture"
    val hash = "distribution".toByteArray().sha256()
    val file = dir / "source.tar.gz"
    fun writeArchive(props: String) = archive(file, mapOf(
        "project-1234567/gradle/wrapper/gradle-wrapper.jar" to wrapper,
        "project-1234567/gradle/wrapper/gradle-wrapper.properties" to props,
    ))
    writeArchive("distributionUrl=example")
    fun pin(archiveHash: String = file.sha256(), wrapperHash: String = wrapper.toByteArray().sha256()) =
        buildJsonObject {
            put("commit", "1234567")
            put("archiveSha256", archiveHash)
            put("wrapperSha256", wrapperHash)
            put("distributionSha256", hash)
        }
    expectFailure("source.tar.gz") { fetch(pin(archiveHash = "bad"), dir / "bad-archive", file) }
    expectFailure("gradle-wrapper.jar") { fetch(pin(wrapperHash = "bad"), dir / "bad-wrapper", file) }
    fetch(pin(), dir / "extracted", file)
    val props = dir / "extracted/gradle/wrapper/gradle-wrapper.properties"
    check("distributionSha256Sum=$hash" in props.readText())
    writeArchive("distributionSha256Sum=wrong")
    expectFailure("distribution checksum") { fetch(pin(), dir / "bad-distribution", file) }
    check(listOf("bad-archive", "bad-wrapper", "bad-distribution").none { (dir / it).exists() })
}

fixture("reject paths outside the pinned archive root") { dir ->
    val file = dir / "source.tar.gz"
    archive(file, mapOf("project-1234567/../unexpected" to "unsafe"))
    expectFailure("archive layout") { unpackSource(file, dir / "extract", "1234567") }
    check(!(dir / "unexpected").exists())
}

fixture("each replay requires fresh output") { dir ->
    newTrial(dir, "turbine")
    expectFailure("new --work") { newTrial(dir, "turbine") }
}

fixture("a cached independent runner reads reports only from its own port") { dir ->
    val cache = (dir / "cache").createDirectory()
    val env = System.getenv() + ("KOTLIN_MAIN_KTS_COMPILED_SCRIPTS_CACHE_DIR" to cache.toString())
    val script = portsRoot / "overlays/isolated/retest.main.kts"
    for (name in listOf("mockito-kotlin", "kotlinpoet")) {
        val port = (dir / name).createDirectory()
        val copy = script.copyTo(port / script.name)
        val result = execute(command("kotlinr$batchSuffix", copy), port, env, mergeErrors = true, timeout = 120)
        check(result.code != 0 && "No KTC test reports under ${port / "build/reports"}." in result.output) {
            result.output
        }
    }
}

fixture("comparison requires matching suites with actual passes") { dir ->
    val ok = mapOf(TestId("C", "foo", "passed") to 2)
    check(compareCases(ok, ok).bool("passed"))
    for (status in listOf("failure", "error", "skipped")) {
        val other = mapOf(TestId("C", "foo", status) to 2)
        check(!compareCases(other, other).bool("passed"))
        check(!compareCases(ok, other).bool("matched"))
    }
    val fewer = mapOf(TestId("C", "foo", "passed") to 1)
    check(compareCases(ok, fewer).obj("onlyGradle").text("count") == "1")
    check(summarize(ok).text("identitiesSha256") != summarize(fewer).text("identitiesSha256"))
    check(!verificationCases(emptyList()).bool("passed"))
    expectFailure("No test cases") { testCases(dir) }
}

test("each module must report its own tests") {
    val event = """{"name":"C#foo","status":"SUCCESS"}"""
    val modules = listOf(
        """{"module":":a","gradle":{"tests":[$event]},"ktc":{"tests":[]}}""".parseJson(),
        """{"module":":b","gradle":{"tests":[]},"ktc":{"tests":[$event]}}""".parseJson(),
    )
    check(!verificationCases(modules).bool("matched"))
}

test("an independent match cannot erase a failing stock runner") {
    check(!scopedChecksPassed("""{"suite":{"matched":true},"stockRunner":{"passed":false}}""".parseJson()))
    check(!scopedChecksPassed("""{"jvm":{"matched":true,"passed":false}}""".parseJson()))
    check(!scopedChecksPassed(JsonObject(emptyMap())))
    check(scopedChecksPassed("""{"jvm":{"passed":true},"classNamesAndVersions":{"matched":true}}""".parseJson()))
}

fixture("normalize dynamic invocations and require complete reports") { dir ->
    val xml = """
        <testsuite>
          <testcase classname="C" name="foo(Int)[1]"><system-out>
        [test-template-invocation:#1]
        display-name: foo &gt; first
          </system-out></testcase>
          <testcase classname="C" name="skipped"><skipped/></testcase>
          <testcase classname="C" name="replay()[1]"><system-out>
        [dynamic-test:#1]
        display-name: replay() &gt; docker / restart
          </system-out></testcase>
          <testcase classname="com.squareup.kotlinpoet.TaggableTest" name="case[Example${'$'}Builder@c03d]"/>
        </testsuite>
    """.trimIndent()
    val file = dir / "TEST-example.xml"
    file.writeText(xml)
    check(testCases(dir) == mapOf(
        TestId("C", "first", "passed") to 1,
        TestId("C", "skipped", "skipped") to 1,
        TestId("C", "docker / restart", "passed") to 1,
        TestId("com.squareup.kotlinpoet.TaggableTest", "case[Example\$Builder]", "passed") to 1,
    ))
    file.writeText(xml.replace("<testsuite>", "<testsuite tests=\"5\">"))
    expectFailure("Incomplete JUnit") { testCases(dir) }
}

fixture("Mocha counts and Chromium test names") { dir ->
    val reports = (dir / "wasmJsNodeTest").createDirectory()
    (reports / "TEST-a.xml").writeText("""
        <testsuite>
          <testcase classname="wasmJsNodeTest.app.cash.turbine.FlowTest" name="run[wasmJs, node]"/>
        </testsuite>
    """.trimIndent())
    val result = dir / "report"
    result.writeText("Started app.cash.turbine\nStarted FlowTest\nStarted run\nPassed run\nCompleted FlowTest\n")
    check(turbinePlatform("wasmJsChromium", dir, result).bool("passed"))
    fun mocha(count: Int) = """
        {"stats":{"tests":$count},"passes":[{"title":"run","fullTitle":"app.cash.turbine FlowTest run"}],
         "failures":[],"pending":[]}
    """.trimIndent()
    result.writeText(mocha(1))
    check(turbinePlatform("wasmJs", dir, result).bool("passed"))
    result.writeText(mocha(2))
    expectFailure("Incomplete Mocha") { turbinePlatform("wasmJs", dir, result) }
}

fun jar(file: Path, entry: String, data: ByteArray): Path {
    ZipOutputStream(file.outputStream()).use {
        it.putNextEntry(ZipEntry(entry))
        it.write(data)
        it.closeEntry()
    }
    return file
}

fixture("detect class version changes") { dir ->
    fun sample(version: Int) = jar(dir / "$version.jar", "a/C.class",
        ByteBuffer.allocate(8).putInt(0xCAFEBABE.toInt()).putShort(0).putShort(version.toShort()).array())
    val result = classResults(sample(52), sample(61))
    check(!result.bool("matched") && result.obj("onlyKtc").text("count") == "1")
}

fixture("detect Java API changes even if the class names match") { dir ->
    val jars = listOf("same", "same", "renamed").mapIndexed { i, name ->
        val source = dir / "Sample.java"
        source.writeText("public class Sample { protected void $name() {} private int detail$i; }")
        val cmd = command("javac", "-proc:none", source)
        execute(cmd, dir, timeout = 30).expect(0, cmd)
        jar(dir / "sample-$i.jar", "Sample.class", (dir / "Sample.class").readBytes())
    }
    check(classResults(jars[0], jars[2]).bool("matched"))
    check(signatureResults(jars[0], jars[1]).bool("matched"))
    check(signatureResults(jars[0], jars[2]).array("examples") == listOf("Sample").jsonStrings())
}

println("Passed $completed replay tests")
