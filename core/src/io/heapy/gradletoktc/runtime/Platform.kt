package io.heapy.gradletoktc.runtime

import okio.Path

internal expect object Platform {
    val windows: Boolean
    fun stderr(message: String)
    fun chmod(path: Path, executable: Boolean)
    fun exit(code: Int): Nothing
    fun run(args: List<String>, cwd: Path, log: Path): Int
}

// Batch launchers require cmd.exe. Reject the metacharacters that retain meaning
// inside quotes and disable delayed expansion. Never interpolate shell fragments.
internal fun windowsCommand(args: List<String>): List<String> {
    if (!args.first().endsWith(".bat", true) && !args.first().endsWith(".cmd", true)) return args
    require(args.none { v -> v.any { it in "\"%\r\n\u0000" } }) {
        "A batch argument contains a character that cannot be passed safely to cmd.exe"
    }
    return listOf("cmd.exe", "/d", "/v:off", "/s", "/c", args.joinToString(" ", "\"", "\"") { "\"$it\"" })
}
