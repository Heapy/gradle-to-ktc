#!/usr/bin/env kotlinr
// Verify that the native converter does not pass caller-owned handles to Gradle.
@file:Repository("https://repo.maven.apache.org/maven2/")
@file:Repository("https://repo1.maven.org/maven2/")
@file:DependsOn("net.java.dev.jna:jna-platform:5.18.1")
@file:Import("../tools/lib/common.main.kts")

import com.sun.jna.Function
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.*
import com.sun.jna.ptr.IntByReference
import java.nio.file.Path
import kotlin.io.path.*

fun observe(handle: Long) {
    // A child can reuse the number. Compare the path behind the handle instead.
    val buffer = CharArray(32768)
    val getPath = Function.getFunction("kernel32", "GetFinalPathNameByHandleW", Function.ALT_CONVENTION)
    val size = getPath.invokeInt(arrayOf(Pointer(handle), buffer, buffer.size, 0))
    check(size < buffer.size)
    Path("observed.txt").writeText(buffer.concatToString(0, size))
}

fun probe(root: Path, binary: Path) {
    val api = Kernel32.INSTANCE
    val project = (root / "handle check").createDirectory()
    val sentinel = (root / "caller-only.txt").createFile()
    val log = root / "probe.log"
    val security = WinBase.SECURITY_ATTRIBUTES().apply { bInheritHandle = true }
    fun open(name: String, access: Int, mode: Int): WinNT.HANDLE {
        val handle = api.CreateFile(name, access, WinNT.FILE_SHARE_READ, security, mode, WinNT.FILE_ATTRIBUTE_NORMAL, null)
        check(handle != WinBase.INVALID_HANDLE_VALUE) { "Cannot open $name (${Native.getLastError()})" }
        return handle
    }
    val caller = open(sentinel.toString(), WinNT.GENERIC_READ, WinNT.OPEN_EXISTING)
    val input = open("NUL", WinNT.GENERIC_READ, WinNT.OPEN_EXISTING)
    try {
        val id = Pointer.nativeValue(caller.pointer)
        val script = repoRoot / "integration-tests/windows-handles.main.kts"
        // CreateProcess inherits this script's batch environment, including its arguments.
        (project / "gradlew.bat").writeText(
            "@echo off\r\nset \"KOTLIN_OPTS=\"\r\n" +
                "call kotlinr.bat \"$script\" --read $id\r\n" +
                "if errorlevel 1 exit /b 84\r\nexit /b 83\r\n"
        )
        val observation = project / "observed.txt"
        fun launch(line: String, expected: Int): Boolean {
            observation.deleteIfExists()
            val output = open(log.toString(), WinNT.GENERIC_WRITE, WinNT.CREATE_ALWAYS)
            val exit = IntByReference()
            try {
                val startup = WinBase.STARTUPINFO().apply {
                    dwFlags = WinBase.STARTF_USESTDHANDLES
                    hStdInput = input
                    hStdOutput = output
                    hStdError = output
                }
                val info = WinBase.PROCESS_INFORMATION()
                check(api.CreateProcess(null, line, null, null, true, WinDef.DWORD(0), null,
                    project.toString(), startup, info)) { "CreateProcess failed (${Native.getLastError()})" }
                try {
                    if (api.WaitForSingleObject(info.hProcess, 90000) != WinBase.WAIT_OBJECT_0) {
                        api.TerminateProcess(info.hProcess, 1)
                        error("Timed out waiting for $line")
                    }
                    check(api.GetExitCodeProcess(info.hProcess, exit))
                } finally {
                    api.CloseHandle(info.hThread)
                    api.CloseHandle(info.hProcess)
                }
            } finally {
                api.CloseHandle(output)
            }
            check(exit.value == expected) { "Exit ${exit.value}: ${log.readText()}" }
            return observation.readText().endsWith(sentinel.name, ignoreCase = true)
        }
        check(launch("cmd.exe /d /c gradlew.bat", 83)) { "Control process did not inherit the sentinel" }
        check(!launch("\"$binary\" inspect \"$project\"", 2)) { "A caller handle leaked to the wrapper" }
        check("Gradle exited 83" in log.readText()) { log.readText() }
    } finally {
        api.CloseHandle(input)
        api.CloseHandle(caller)
    }
}

if (args.size == 2 && args[0] == "--read") {
    observe(args[1].toLong())
} else {
    val options = Arguments(args, "kotlinr integration-tests/windows-handles.main.kts EXE")
    val binary = Path(options.positional(1).single()).toRealPath()
    require(windows) { "Requires Windows" }
    temporary("gradle-to-ktc-handles-") { probe(it, binary) }
    println("PASS Windows child handle isolation")
}
