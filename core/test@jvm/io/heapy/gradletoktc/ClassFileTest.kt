package io.heapy.gradletoktc

import io.heapy.gradletoktc.runtime.*
import io.heapy.gradletoktc.verify.*
import javax.tools.ToolProvider
import kotlin.test.*
import okio.Buffer

class ClassFileTest {
    @Test fun comparesJavaSignaturesIndependentlyOfMethodBodiesAndDebugData() = temporary { dir ->
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "Run the suite on a JDK" }
        val java = dir / "Api.java"
        val source = """
            public class Api {
                public static final long VERSION = 1L;
                public static final double THRESHOLD = 0.1;
                public static final String NAME = "example";
                public java.util.List<Integer> items(String key) throws java.io.IOException {
                    return java.util.List.of(1);
                }
                protected String stable() { return "before"; }
                private String internal() { return "before"; }
            }
        """.trimIndent()
        fun inspect(text: String, debug: Boolean = false): ClassFile {
            java.atomicWrite(text)
            val exit = compiler.run(null, null, null, "--release", "17", "-parameters", if (debug) "-g" else "-g:none", java.toString())
            assertEquals(0, exit)
            return fs.read(dir / "Api.class") { classFile() }
        }
        val base = inspect(source)
        assertEquals(61, base.major)
        assertNotNull(base.api)
        assertEquals(base, inspect(source.replace("before","after").replace("internal()", "renamed()"), debug = true))
        for ((old, change) in listOf(
            "1L" to "2L", "0.1" to "0.2", "example" to "different", "List<Integer>" to "List<Number>",
            "String key" to "String other", "java.io.IOException" to "Exception", "stable()" to "changed()",
        )) assertNotEquals(base, inspect(source.replace(old,change)), "Missed a change to $old")
        assertNull(inspect(source.replace("public class", "class")).api)
    }

    @Test fun rejectsInvalidOrTruncatedClassFiles() {
        assertFails { Buffer().writeUtf8("not a class").classFile() }
        assertFails { Buffer().writeInt(0xcafebabe.toInt()).writeShort(0).writeShort(61).writeShort(3).writeByte(1).classFile() }
    }
}
