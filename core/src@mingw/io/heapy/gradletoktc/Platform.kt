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
                val info = alloc<PROCESS_INFORMATION>()
                start(line, cwd, source, output, info)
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

    // A long-lived Gradle daemon must never retain the caller's output pipe.
    // Constrain inheritance even when our own standard handles are inheritable.
    private fun start(line: String, cwd: Path, input: HANDLE?, output: HANDLE?, info: PROCESS_INFORMATION) = memScoped {
        val size = alloc<SIZE_TVar> { value = 0uL }
        InitializeProcThreadAttributeList(null, 1u, 0u, size.ptr)
        check(size.value > 0uL) { "Cannot size Windows handle list" }
        val attributes: LPPROC_THREAD_ATTRIBUTE_LIST = allocArray<ByteVar>(size.value.toLong()).reinterpret()
        check(InitializeProcThreadAttributeList(attributes, 1u, 0u, size.ptr) != 0) {
            "Cannot initialize Windows handle list (${GetLastError()})"
        }
        try {
            val handles = allocArray<HANDLEVar>(2)
            handles[0] = input
            handles[1] = output
            check(UpdateProcThreadAttribute(attributes, 0u, PROC_THREAD_ATTRIBUTE_HANDLE_LIST.toULong(),
                handles, (2 * sizeOf<HANDLEVar>()).toULong(), null, null) != 0) {
                "Cannot configure Windows handle inheritance (${GetLastError()})"
            }
            val startup = alloc<STARTUPINFOEXW>().apply {
                platform.posix.memset(ptr, 0, sizeOf<STARTUPINFOEXW>().convert())
                lpAttributeList = attributes
                StartupInfo.cb = sizeOf<STARTUPINFOEXW>().toUInt()
                StartupInfo.dwFlags = STARTF_USESTDHANDLES.toUInt()
                StartupInfo.hStdOutput = output
                StartupInfo.hStdError = output
                StartupInfo.hStdInput = input
            }
            check(CreateProcessW(null, line.wcstr.ptr, null, null, 1, EXTENDED_STARTUPINFO_PRESENT.toUInt(),
                null, cwd.toString().wcstr.ptr, startup.StartupInfo.ptr, info.ptr) != 0) {
                "Cannot start child process (Windows error ${GetLastError()})"
            }
        } finally {
            DeleteProcThreadAttributeList(attributes)
        }
    }

    actual fun exit(code: Int): Nothing {
        ExitProcess(code.toUInt())
        error("unreachable")
    }
}
