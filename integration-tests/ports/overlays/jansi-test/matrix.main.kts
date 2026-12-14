#!/usr/bin/env kotlinr
// Run the KTC-compiled Jansi suite on all four upstream Amazon Corretto runtimes.
@file:Repository("https://repo.maven.apache.org/maven2/")
@file:Repository("https://repo1.maven.org/maven2/")
@file:DependsOn("org.jetbrains.kotlinx:kotlinx-serialization-json-jvm:1.11.0")
@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.*

val root = Path("matrix.main.kts").toRealPath().parent
val suffix = if (File.separatorChar == '\\') ".exe" else ""

fun runtime(version: Int): Pair<Path, String> {
    val variable = "CORRETTO_${version}_HOME"
    val override = System.getenv(variable)
    val cache = Path(System.getenv("GRADLE_USER_HOME") ?: (System.getProperty("user.home") + "/.gradle")) / "jdks"
    val choices = when {
        override != null -> listOf(Path(override) / "bin/java$suffix")
        cache.isDirectory() -> cache.listDirectoryEntries("amazon_com_inc_-$version-*").flatMap { dir ->
            Files.walk(dir).use { paths ->
                paths.filter { it.name == "java$suffix" && it.parent.name == "bin" }.toList()
            }
        }.sorted()
        else -> emptyList()
    }
    for (java in choices) {
        if (!java.isRegularFile() || java.parent.parent.name == "jre") continue
        val process = ProcessBuilder(java.toString(), "-XshowSettings:properties", "-version")
            .redirectErrorStream(true).start()
        val props = process.inputStream.bufferedReader().useLines { lines ->
            lines.filter { " = " in it }.associate { it.substringBefore(" = ").trim() to it.substringAfter(" = ").trim() }
        }
        check(process.waitFor() == 0) { "Cannot inspect $java" }
        if ("Amazon" in props.getValue("java.vendor") &&
            props.getValue("java.specification.version").removePrefix("1.") == version.toString()) {
            return java to props.getValue("java.version")
        }
    }
    error("Set $variable to the Amazon JDK $version directory")
}

fun run(cwd: Path, args: List<String>) {
    check(ProcessBuilder(args).directory(cwd.toFile()).inheritIO().start().waitFor() == 0) { "Failed: $args" }
}

run(root, listOf((root / if (suffix.isEmpty()) "kotlin" else "kotlin.bat").toString(), "test", "-p", "jvm"))
val parser = DocumentBuilderFactory.newInstance().apply {
    setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
}.newDocumentBuilder()
val report = parser.parse((root / "build/reports/app/jvm/TEST-junit-jupiter.xml").toFile())
val properties = report.getElementsByTagName("property")
val classpath = (0 until properties.length).map { properties.item(it) as org.w3c.dom.Element }
    .first { it.getAttribute("name") == "java.class.path" }.getAttribute("value")
val jars = classpath.split(File.pathSeparator).map { Path(it) }.filterNot { it.parent?.name == "amper-junit-listeners" }
val roots = jars.filter { it.parent?.name == "appjvmTest" && it.isDirectory() }
// KTC prefixes cached downloads with a repository hash.
check(roots.isNotEmpty() && jars.any { it.name.endsWith("junit-platform-console-standalone-1.13.4.jar") }) {
    "Missing test classes or the JDK 8 compatible JUnit Console"
}
val versions = buildJsonObject {
    for (target in listOf(8, 11, 17, 21)) {
        val (java, version) = runtime(target)
        put(target.toString(), version)
        val out = root / "build/matrix/jdk$target"
        println("Testing KTC output on Amazon Corretto $version")
        run(root / "app", listOf(java.toString(), "-ea", "-cp", jars.joinToString(File.pathSeparator),
            "org.junit.platform.console.ConsoleLauncher", "execute", "--details=summary",
            "--disable-banner", "--fail-if-no-tests", "--reports-dir=$out") + roots.map { "--scan-class-path=$it" })
    }
}
val json = Json { prettyPrint = true; prettyPrintIndent = "  " }
(root / "build/matrix/versions.json").writeText(json.encodeToString(JsonObject.serializer(), versions) + "\n")
