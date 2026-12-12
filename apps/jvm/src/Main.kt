import io.heapy.gradletoktc.mainCli
import java.io.PrintStream

fun main(args: Array<String>) {
    // Keep piped JSON and diagnostics lossless even on JDK 17 with a legacy console encoding.
    System.setOut(PrintStream(System.out, true, Charsets.UTF_8))
    System.setErr(PrintStream(System.err, true, Charsets.UTF_8))
    mainCli(args)
}
