#!/usr/bin/env kotlinr
// Recheck compiled KTC suites with the project's runtime. Preserve the stock runner's reports.
import org.w3c.dom.Element
import java.io.File
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.*
import kotlin.system.exitProcess

// Identical copies share a compiled script cache, so resolve this port at runtime.
val root = Path("retest.main.kts").toRealPath().parent
val parser = DocumentBuilderFactory.newInstance().apply {
    setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
}.newDocumentBuilder()

fun Element.childrenNamed(tag: String): List<Element> {
    val nodes = getElementsByTagName(tag)
    return (0 until nodes.length).map { nodes.item(it) as Element }
}

fun retest(report: Path): Int? {
    val module = report.parent.parent.name
    val suite = parser.parse(report.toFile()).documentElement
    val tests = suite.childrenNamed("testcase")
    if (tests.isEmpty()) return null
    val props = suite.childrenNamed("property").associate { it.getAttribute("name") to it.getAttribute("value") }
    val cwd = Path(props.getValue("user.dir")).absolute().normalize()
    require(cwd.startsWith(root) && cwd.toRealPath().startsWith(root)) {
        "Stale KTC report from $cwd. Run ./kotlin test -p jvm first."
    }
    val cp = props.getValue("java.class.path").split(File.pathSeparator).map { Path(it) }.toMutableList()
    val out = (root / "build/reports-independent" / module / "jvm").createDirectories()
    val runner = root / "JUnit4Report.java"
    val arguments = if (runner.exists()) {
        // The bundled OpenTest4J changes Mockito's expected exception type.
        cp.removeAll { "junit-platform-console-standalone" in it.name || it.parent?.name == "amper-junit-listeners" }
        check(cp.any { it.name == "junit-4.13.2.jar" }) { "Missing JUnit 4 dependency" }
        val classes = tests.map { it.getAttribute("classname") }.toSortedSet()
        listOf(runner.toString(), (out / "TEST-junit4.xml").toString()) + classes
    } else {
        // Keep ConsoleLauncher and its listeners. Remove only the shadow Kotlin stdlib.
        val old = cp.filter { it.parent?.name == "amper-junit-listeners" && it.name == "kotlin-stdlib-2.4.21.jar" }
        check(old.size == 1 && cp.any { it.name == "kotlin-stdlib-2.5.0.jar" }) {
            "The expected duplicate Kotlin runtime was not present"
        }
        cp.remove(old.single())
        val roots = cp.filter { it.isDirectory() && it.parent?.name == "${module}jvmTest" }
        check(roots.isNotEmpty()) { "Missing compiled KTC tests" }
        listOf("org.junit.platform.console.ConsoleLauncher", "execute", "--disable-banner", "--reports-dir=$out") +
            roots.map { "--scan-class-path=$it" } + listOf("--details=summary", "--fail-if-no-tests")
    }
    println("Running $module in $cwd")
    val java = listOf("java", "-ea", "-Dfile.encoding=UTF-8", "-cp", cp.joinToString(File.pathSeparator))
    return ProcessBuilder(java + arguments).directory(cwd.toFile()).inheritIO().start().waitFor()
}

val reports = root / "build/reports"
val files = if (reports.isDirectory()) reports.listDirectoryEntries().sorted()
    .map { it / "jvm/TEST-junit-vintage.xml" }.filter { it.isRegularFile() } else emptyList()
check(files.isNotEmpty()) { "No KTC test reports under $reports. Run ./kotlin test -p jvm first." }
val results = files.mapNotNull { retest(it) }
exitProcess(if (results.isNotEmpty() && results.all { it == 0 }) 0 else 1)
