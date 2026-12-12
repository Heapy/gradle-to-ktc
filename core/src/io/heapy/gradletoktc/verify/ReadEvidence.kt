package io.heapy.gradletoktc.verify

import io.heapy.gradletoktc.runtime.fs
import io.heapy.gradletoktc.runtime.stringPath
import okio.*
import okio.Path.Companion.toPath

// Only consume the resolved tree rows. "module:main:g:a:v" is a request label,
// and version selection may replace its version on the following tree row.
private val dependency = Regex("""[├╰]───\s+([^\s:,]+):([^\s:,]+):([^\s:,]+)(?: -> ([^\s,]+))?(?=\s|,|$)""")
private val ansi = Regex("\u001B\\[[0-9;]*m")

internal fun dependencyGraphs(text: String, platform: String = "jvm"): Map<String, Map<String, List<String>>> {
    val result = linkedMapOf<String, MutableMap<String, MutableSet<String>>>()
    var module = ""
    var tests = false
    var scope = ""
    var bucket: MutableSet<String>? = null
    for (line in text.replace(ansi,"").lineSequence()) {
        when {
            line.startsWith("Module ") -> {
                module = line.removePrefix("Module ").trim()
                bucket = null
                scope = ""
                tests = false
            }
            line == "│ - test" -> tests = true
            line.startsWith("│ - scope = ") -> scope = line.substringAfter(" = ").trim().lowercase()
            line.startsWith("│ - platforms = ") -> {
                val platforms = line.substringAfter('[').substringBefore(']').split(',').map { it.trim() }
                if (platform !in platforms || scope !in setOf("runtime", "compile")) {
                    bucket = null
                    continue
                }
                val name = if (tests) "test${scope.replaceFirstChar { it.uppercase() }}Classpath" else "${scope}Classpath"
                bucket = result.getOrPut(module) { linkedMapOf() }.getOrPut(name) { linkedSetOf() }
            }
            else -> {
                val row = dependency.find(line) ?: continue
                val (group, artifact, requested, selected) = row.destructured
                bucket?.add("$group:$artifact:${selected.ifEmpty { requested }}")
            }
        }
    }
    return result.mapValues { (_, scopes) -> scopes.mapValues { it.value.sorted() } }
}

private val testCase = Regex("""<testcase\b([^>]*?)(?:/>|>([\s\S]*?)</testcase\s*>)""")
private val attribute = Regex("""([A-Za-z]+)="([^"]*)"""")
private val ignoredXml = Regex("""<!\[CDATA\[[\s\S]*?]]>|<!--[\s\S]*?-->""")
private fun xmlText(value: String) = value.replace("&quot;", "\"").replace("&apos;", "'")
    .replace("&gt;", ">").replace("&lt;", "<").replace("&amp;", "&")

/** Parse only KTC's JUnit XML dialect and reject incomplete or miscounted suites. */
internal fun methods(xml: String): List<Method> {
    val clean = xml.replace(ignoredXml,"")
    val suite = requireNotNull(Regex("""<testsuite\b([^>]*)>""").find(clean)) { "Missing JUnit suite" }
    require("</testsuite>" in clean) { "Incomplete JUnit report" }
    val count = attribute.findAll(suite.groupValues[1]).first { it.groupValues[1] == "tests" }.groupValues[2].toInt()
    val results = testCase.findAll(clean).map { test ->
        val attrs = attribute.findAll(test.groupValues[1]).associate { it.groupValues[1] to xmlText(it.groupValues[2]) }
        val body = test.groupValues[2]
        val status = when {
            "<skipped" in body -> "SKIPPED"
            "<failure" in body || "<error" in body -> "FAILURE"
            else -> "SUCCESS"
        }
        Method("${attrs.getValue("classname")}#${attrs.getValue("name")}", status)
    }.toList()
    require(results.size == count) { "JUnit declared $count tests but reported ${results.size} methods" }
    return results
}

internal fun archive(file: Path): Archive {
    val root = "/".toPath()
    val classes = linkedMapOf<String, Int>()
    val api = linkedMapOf<String, String>()
    val resources = linkedMapOf<String, String>()
    val metadata = mutableListOf<String>()
    val manifest = linkedMapOf<String, String>()
    fs.openZip(file).use { zip ->
        for (entry in zip.listRecursively(root)) {
            if (!zip.metadata(entry).isRegularFile) continue
            val name = entry.relativeTo(root).stringPath()
            when {
                name.endsWith(".class") -> zip.read(entry) {
                    val info = classFile()
                    classes[name] = info.major
                    info.api?.let { api[name] = it }
                }
                name.endsWith(".kotlin_module") -> metadata.add(name)
                name == "META-INF/MANIFEST.MF" -> {
                    val text = zip.read(entry) { readUtf8() }.replace("\r\n","\n").replace("\n ","")
                    text.lineSequence().filter { ": " in it }.forEach { line ->
                        val key = line.substringBefore(": ")
                        val value = line.substringAfter(": ")
                        // Keep arbitrary manifest values (e.g. build environment) out of the report.
                        manifest[key] = if (key in setOf("Main-Class","Manifest-Version")) value else
                            okio.ByteString.Companion.run { value.encodeUtf8() }.sha256().hex()
                    }
                }
                else -> {
                    val hashed = HashingSource.sha256(zip.source(entry))
                    hashed.buffer().use { it.readAll(blackholeSink()) }
                    resources[name] = hashed.hash.hex()
                }
            }
        }
    }
    return Archive(file.name, classes, resources, metadata.sorted(), manifest, api)
}
