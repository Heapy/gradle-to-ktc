@file:Import("common.main.kts")

import kotlin.io.path.*

val productName = "gradle-to-ktc"
val pluginRoot = repoRoot / "plugins" / productName
val skillRoot = pluginRoot / "skills" / productName
val nativePaths = mapOf(
    "macos-arm64" to "_macos_linkMacosArm64Release/macos.kexe",
    "linux-x64" to "_linux_linkLinuxX64Release/linux.kexe",
    "linux-arm64" to "_linux_linkLinuxArm64Release/linux.kexe",
    "windows-x64" to "_windows_linkMingwX64Release/windows.exe",
)
val jvmPath = "_jvm_executableJarJvm/jvm-jvm-executable.jar"
val versionSource = repoRoot / "core/src/io/heapy/gradletoktc/model/Snapshot.kt"
val cliVersion = Regex("""const val VERSION = "(\d+\.\d+\.\d+)""" + '"')
    .find(versionSource.readText())?.groupValues?.get(1) ?: error("Missing CLI version in $versionSource")
val releaseTag = "v$cliVersion"
val toolFiles = listOf("run.sh", "run.ps1", "install.sh", "install.ps1", "LICENSE", "NOTICE")
val skillFiles = listOf(
    "SKILL.md", "agents/openai.yaml", "commands/gradle-to-ktc.md", "extension.json",
    "scripts/run.sh", "scripts/run.ps1",
).associateWith { skillRoot / it } + mapOf("LICENSE" to repoRoot / "LICENSE", "NOTICE" to repoRoot / "NOTICE")
val notices = listOf("LICENSE", "NOTICE", "third-party/ktc-application/UPSTREAM")
fun executable(platform: String) = productName + if (platform == "windows-x64") ".exe" else ""
