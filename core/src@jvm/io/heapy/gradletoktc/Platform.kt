package io.heapy.gradletoktc.runtime

import okio.Path
import kotlin.system.exitProcess

internal actual object Platform {
    actual val windows = java.io.File.separatorChar == '\\'
    actual fun stderr(message: String) = System.err.println(message)
    actual fun chmod(path: Path, executable: Boolean) {
        if (!windows) {
            val file = path.toFile()
            check(file.setReadable(false, false) && file.setWritable(false, false) &&
                file.setExecutable(false, false) && file.setReadable(true, true) && file.setWritable(true, true) &&
                file.setExecutable(executable, true)) { "Cannot set permissions for $path" }
        }
    }

    actual fun run(args: List<String>, cwd: Path, log: Path): Int {
        val command = if (windows) windowsCommand(args) else args
        return ProcessBuilder(command).directory(cwd.toFile())
            .redirectInput(java.io.File(if (windows) "NUL" else "/dev/null"))
            .redirectErrorStream(true).redirectOutput(log.toFile()).start().waitFor()
    }
    actual fun exit(code: Int): Nothing = exitProcess(code)
}
