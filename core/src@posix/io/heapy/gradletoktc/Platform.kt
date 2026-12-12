@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.heapy.gradletoktc.runtime

import kotlinx.cinterop.convert
import okio.Path
import platform.posix.fputs
import platform.posix.system

internal actual object Platform {
    actual val windows = false
    actual fun stderr(message: String) {
        fputs("$message\n", platform.posix.stderr)
    }
    actual fun chmod(path: Path, executable: Boolean) {
        val mode = if (executable) 448 else 384 // 0700 / 0600
        check(platform.posix.chmod(path.toString(), mode.convert()) == 0) { "Cannot set permissions for $path" }
    }
    actual fun run(args: List<String>, cwd: Path, log: Path): Int {
        fun quote(value: String): String {
            require('\u0000' !in value)
            return "'" + value.replace("'", "'\\''") + "'"
        }
        val command = "cd ${quote(cwd.toString())} && exec " + args.joinToString(" ", transform = ::quote) +
            " < /dev/null > ${quote(log.toString())} 2>&1"
        val status = system(command)
        return when {
            status == -1 -> 127
            status and 127 == 0 -> status shr 8
            else -> 128 + (status and 127)
        }
    }
    actual fun exit(code: Int): Nothing {
        platform.posix.exit(code)
        error("unreachable")
    }
}
