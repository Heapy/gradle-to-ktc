// Compare multisets of test identities, including repeated invocations and skipped tests.
@file:Import("../../../tools/lib/common.main.kts")

import kotlinx.serialization.json.*
import org.w3c.dom.Element
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.*

data class TestId(val suite: String, val method: String, val outcome: String) {
    fun parts() = listOf(suite, method, outcome)
}

fun testCases(directory: Path, gradle: Boolean = false): Map<TestId, Int> {
    val tests = mutableListOf<TestId>()
    val parser = DocumentBuilderFactory.newInstance().apply {
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }.newDocumentBuilder()
    val reports = if (directory.isDirectory()) directory.listDirectoryEntries("TEST-*.xml").sorted() else emptyList()
    for (path in reports) {
        val suite = parser.parse(path.toFile()).documentElement
        val cases = suite.getElementsByTagName("testcase")
        require(!suite.hasAttribute("tests") || cases.length == suite.getAttribute("tests").toInt()) {
            "Incomplete JUnit report $path"
        }
        for (i in 0 until cases.length) {
            val case = cases.item(i) as Element
            require(case.hasAttribute("classname") && case.hasAttribute("name")) { "Incomplete test identity in $path" }
            val cls = case.getAttribute("classname")
            var name = case.getAttribute("name")
            if (gradle) {
                name = name.removeSuffix("[jvm]")
            } else {
                // ConsoleLauncher records the actual dynamic invocation label in system-out.
                val output = case.getElementsByTagName("system-out").item(0)?.textContent.orEmpty()
                if ("[test-template-invocation:" in output || "[dynamic-test:" in output) {
                    output.lineSequence().firstOrNull { it.startsWith("display-name: ") }?.let {
                        name = it.removePrefix("display-name: ").substringAfterLast(" > ")
                    }
                }
            }
            if (cls == "com.squareup.kotlinpoet.TaggableTest") {
                name = name.replace(Regex("""(?<=\${'$'}Builder)@[0-9a-f]+(?=\]$)"""), "")
            }
            val outcome = listOf("error", "failure", "skipped").firstOrNull {
                case.getElementsByTagName(it).length > 0
            } ?: "passed"
            tests += TestId(cls, name, outcome)
        }
    }
    require(tests.isNotEmpty()) { "No test cases found under $directory" }
    return tests.groupingBy { it }.eachCount()
}

// Retain the published identitiesSha256 format, including ASCII escapes and comma spacing.
fun quoted(text: String): String = buildString {
    for (char in JsonPrimitive(text).toString()) {
        if (char.code < 127) append(char)
        else append("\\u").append(char.code.toString(16).padStart(4, '0'))
    }
}

fun summarize(events: Map<TestId, Int>) = buildJsonObject {
    val counts = mutableMapOf<String, Int>()
    val ordered = events.toSortedMap(compareBy(TestId::suite, TestId::method, TestId::outcome))
    val records = buildString {
        for ((event, n) in ordered) {
            counts.merge(event.outcome, n, Int::plus)
            append(event.parts().joinToString(", ", "[", ", ") { quoted(it) }).append(n).append("]\n")
        }
    }
    put("total", counts.values.sum())
    putJsonObject("outcomes") { for ((status, n) in counts) put(status, n) }
    put("identitiesSha256", records.toByteArray().sha256())
}

fun <T> difference(left: Map<T, Int>, right: Map<T, Int>, key: (T) -> JsonArray) = buildJsonObject {
    val missing = left.mapValues { (id, count) -> count - right.getOrDefault(id, 0) }.filterValues { it > 0 }
    put("count", missing.values.sum())
    putJsonArray("examples") {
        for ((id, count) in missing.entries.take(8)) addJsonArray { add(key(id)); add(count) }
    }
}

fun compareCases(left: Map<TestId, Int>, right: Map<TestId, Int>) = buildJsonObject {
    put("matched", left == right)
    put("passed", left == right && left.keys.all { it.outcome in setOf("passed", "skipped") } &&
        left.keys.any { it.outcome == "passed" })
    put("gradle", summarize(left))
    put("ktc", summarize(right))
    put("onlyGradle", difference(left, right) { it.parts().jsonStrings() })
    put("onlyKtc", difference(right, left) { it.parts().jsonStrings() })
}

fun testResults(original: Path, port: Path) = compareCases(testCases(original, gradle = true), testCases(port))

fun verificationCases(modules: List<JsonObject>): JsonObject {
    fun side(key: String) = modules.flatMap { module ->
        module.obj(key).objects("tests").map { test ->
            val (cls, method) = test.text("name").split('#', limit = 2)
            val status = when (test.text("status")) {
                "SUCCESS" -> "passed"
                "SKIPPED" -> "skipped"
                "FAILURE" -> "failure"
                else -> error("Unknown test status $test")
            }
            TestId(module.text("module") + "/" + cls, method, status)
        }
    }.groupingBy { it }.eachCount()
    return compareCases(side("gradle"), side("ktc"))
}

fun turbinePlatform(target: String, gradle: Path, report: Path): JsonObject {
    // Upstream runs the same WasmJS sources on Node. KTC's own task uses Chromium.
    val browser = target == "wasmJsChromium"
    val platform = if (browser) "wasmJs" else target
    val task = when (platform) {
        "macosArm64" -> "macosArm64Test"
        "js" -> "jsNodeTest"
        "wasmJs" -> "wasmJsNodeTest"
        else -> error("Unknown Turbine platform $platform")
    }
    val suffix = if (platform == "macosArm64") "[$platform]" else "[$platform, node]"
    val left = mutableMapOf<TestId, Int>()
    for ((id, n) in testCases(gradle / task)) {
        left.merge(TestId(id.suite.removePrefix("$task."), id.method.removeSuffix(suffix), id.outcome), n, Int::plus)
    }
    val events = mutableListOf<TestId>()
    if (platform == "macosArm64" || browser) {
        var suite: String? = null
        report.forEachLine { line ->
            val action = line.substringBefore(' ')
            val label = line.substringAfter(' ', "")
            when (action) {
                "Started" -> when {
                    browser && label.matches(Regex("""[A-Z]\w*Test""")) -> suite = "app.cash.turbine.$label"
                    label.startsWith("app.cash.turbine.") -> suite = label
                }
                "Completed" -> if (suite == label || suite == "app.cash.turbine.$label") suite = null
                "Passed", "Failed", "Skipped" -> suite?.let { events += TestId(it, label, action.lowercase()) }
            }
        }
    } else {
        val mocha = report.readJson()
        for ((group, outcome) in mapOf("passes" to "passed", "failures" to "failure", "pending" to "skipped")) {
            for (case in mocha.objects(group)) {
                val method = case.text("title")
                val suite = case.text("fullTitle").removeSuffix(" $method").replace(' ', '.')
                events += TestId(suite, method, outcome)
            }
        }
        require(events.size == mocha.obj("stats").text("tests").toInt()) { "Incomplete Mocha report $report" }
    }
    return compareCases(left, events.groupingBy { it }.eachCount())
}
