package io.heapy.gradletoktc

import io.heapy.gradletoktc.model.*
import io.heapy.gradletoktc.verify.*
import kotlin.test.*

class VerificationTest {
    @Test fun resolvesSelectedVersionsWithoutReDeclaringTransitives() {
        val text = """
            Dependencies of module app:

            Module app
            │ - main
            │ - scope = COMPILE
            │ - platforms = [jvm]
            ├─── app:main:org.example:foo:1.0, implicit
            │    ╰─── org.example:foo:1.0 -> 1.1
            │         ╰─── org.example:bar:2.4.0-RC (*)
            ╰─── org.example:bar:2.4.0-RC
            Module app
            │ - test
            │ - scope = RUNTIME
            │ - platforms = [jvm]
            ╰─── junit:junit:4.13.2
            Module other
            │ - test
            │ - scope = RUNTIME
            │ - platforms = [linuxX64]
            ╰─── unrelated:artifact:1
        """.trimIndent()
        assertEquals(mapOf("app" to mapOf(
            "compileClasspath" to listOf("org.example:bar:2.4.0-RC","org.example:foo:1.1"),
            "testRuntimeClasspath" to listOf("junit:junit:4.13.2"),
        )), dependencyGraphs(text))
    }

    @Test fun junitMethodsRespectStatusAndDuplicateCounts() {
        val tests = methods("""
            <testsuite name="JUnit" tests="3">
            <testcase name="first()" classname="demo.Foo" time="1"/>
            <testcase classname="demo.Foo" name="test &amp; verify"><skipped/></testcase>
            <testcase classname="demo.Foo" name="duplicate"><failure message="foo"/></testcase>
            <system-out><![CDATA[<testcase name="pretend"/>]]></system-out></testsuite>
        """.trimIndent())
        assertEquals(listOf(Method("demo.Foo#first()","SUCCESS"), Method("demo.Foo#test & verify","SKIPPED"),
            Method("demo.Foo#duplicate","FAILURE")),tests)
        assertFails { methods("""<testsuite tests="4"></testsuite>""") }
        val a = Evidence(listOf(tests.first(),tests.first()),emptyMap())
        val b = Evidence(listOf(tests.first()),emptyMap())
        assertEquals("TEST_MISMATCH",compare(":a",a,b).single().code)
    }

    @Test fun noExecutedTestsCannotCertifyTestSources() {
        val skipped = Evidence(listOf(Method("disabled", "SKIPPED")), emptyMap())
        val empty = Evidence(emptyList(), emptyMap())
        val ran = skipped.copy(tests = skipped.tests + Method("ran", "SUCCESS"))
        for (original in listOf(empty, skipped)) {
            val diff = compare(":", original, original, hasTestSources = true).single()
            assertEquals("NO_TESTS", diff.code)
            assertEquals(Severity.blocking, diff.severity)
        }
        assertTrue(compare(":", empty, empty, hasTestSources = false).isEmpty())
        assertTrue(compare(":", ran, ran, hasTestSources = true).isEmpty())
    }

    @Test fun classpathVersionChangeFailsEvenWithMatchingCounts() {
        val a = Evidence(emptyList(),mapOf("compileClasspath" to listOf("a:b:1")))
        val b = Evidence(emptyList(),mapOf("compileClasspath" to listOf("a:b:2")))
        val changes = compare(":foo",a,b)
        assertEquals(listOf("MISSING_DEPENDENCY","ADDED_DEPENDENCY"),changes.map { it.code })
        assertEquals(Severity.blocking,changes.first().severity)
        assertEquals("MISSING_CLASSPATH",compare(":foo",a,b.copy(dependencies = emptyMap())).single().code)
    }

    @Test fun artifactChangesDifferentiateFilenamesAndLostContent() {
        val archive = Archive("foo.jar",mapOf("A.class" to 61,"B.class" to 61),mapOf("config" to "abc"),
            listOf("foo.kotlin_module"),mapOf("Main-Class" to "A"))
        val a = Evidence(emptyList(),emptyMap(),archive)
        val b = a.copy(jar = archive.copy(file = "new.jar",metadata = listOf("bar.kotlin_module")))
        assertTrue(compare(":",a,b).all { it.severity == Severity.info })
        val c = a.copy(jar = archive.copy(classes = mapOf("B.class" to 65),resources = emptyMap(),manifest = emptyMap()))
        assertEquals(setOf("MISSING_CLASS","BYTECODE_VERSION","RESOURCE_MISMATCH","MANIFEST_MISMATCH"),
            compare(":",a,c).map { it.code }.toSet())
    }

    @Test fun verificationNeedsPassingChecksAndNoBlockingDiagnostics() {
        val issue = Diagnostic(":",Severity.blocking,"PLUGIN_REVIEW","build.gradle","Plugin","Review")
        val pass = Verification(emptyList(),emptyList(),emptyList(),true)
        val blocked = Outcome("out", pass, listOf(issue))
        assertFalse(blocked.success)
        assertContains(json.encodeToString(blocked), "\"success\": false")
        assertTrue(blocked.copy(diagnostics = listOf(issue.copy(severity = Severity.warning))).success)
        assertFalse(Outcome("out", pass.copy(passed = false), emptyList()).success)
    }
}
