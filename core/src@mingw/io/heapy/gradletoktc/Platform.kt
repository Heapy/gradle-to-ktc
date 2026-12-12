@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.heapy.gradletoktc.runtime

import kotlinx.cinterop.*
import okio.Path
import platform.windows.*

internal actual object Platform {
    actual val windows = true
    actual fun stderr(message: String) {
        platform.posix.fputs("$message\n", platform.posix.stderr)
    }
    actual fun chmod(path: Path, executable: Boolean) = Unit

    actual fun run(args: List<String>, cwd: Path, log: Path): Int = memScoped {
        val command = windowsCommand(args)
        val line = if (command.first() == "cmd.exe") command.joinToString(" ") else command.joinToString(" ") { arg ->
            require('"' !in arg && '\u0000' !in arg)
            "\"" + arg + arg.takeLastWhile { it == '\\' } + "\""
        }
        val security = alloc<SECURITY_ATTRIBUTES>().apply {
            nLength = sizeOf<SECURITY_ATTRIBUTES>().toUInt()
            lpSecurityDescriptor = null
            bInheritHandle = 1
        }
        val output = CreateFileW(log.toString().wcstr.ptr, GENERIC_WRITE.toUInt(), FILE_SHARE_READ.toUInt(),
            security.ptr, CREATE_ALWAYS.toUInt(), FILE_ATTRIBUTE_NORMAL.toUInt(), null)
        check(output != INVALID_HANDLE_VALUE) { "Cannot create $log" }
        try {
            val source = CreateFileW("NUL".wcstr.ptr, GENERIC_READ, FILE_SHARE_READ.toUInt(),
                security.ptr, OPEN_EXISTING.toUInt(), FILE_ATTRIBUTE_NORMAL.toUInt(), null)
            check(source != INVALID_HANDLE_VALUE) { "Cannot open process input" }
            try {
                val startup = alloc<STARTUPINFOW>().apply {
                    platform.posix.memset(ptr, 0, sizeOf<STARTUPINFOW>().convert())
                    cb = sizeOf<STARTUPINFOW>().toUInt()
                    dwFlags = STARTF_USESTDHANDLES.toUInt()
                    hStdOutput = output
                    hStdError = output
                    hStdInput = source
                }
                val info = alloc<PROCESS_INFORMATION>()
                check(CreateProcessW(null, line.wcstr.ptr, null, null, 1, 0u, null, cwd.toString().wcstr.ptr,
                    startup.ptr, info.ptr) != 0) { "Cannot start ${args.first()} (Windows error ${GetLastError()})" }
                try {
                    check(WaitForSingleObject(info.hProcess, INFINITE) == WAIT_OBJECT_0)
                    val status = alloc<DWORDVar>()
                    check(GetExitCodeProcess(info.hProcess, status.ptr) != 0)
                    status.value.toInt()
                } finally {
                    CloseHandle(info.hThread)
                    CloseHandle(info.hProcess)
                }
            } finally { CloseHandle(source) }
        } finally { CloseHandle(output) }
    }
    actual fun exit(code: Int): Nothing {
        ExitProcess(code.toUInt())
        error("unreachable")
    }
}
