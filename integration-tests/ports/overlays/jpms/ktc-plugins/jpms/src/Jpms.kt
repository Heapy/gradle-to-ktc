package port.jpms

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import org.jetbrains.amper.plugins.Classpath
import org.jetbrains.amper.plugins.CompilationArtifact
import org.jetbrains.amper.plugins.Configurable
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction

@Configurable
interface JpmsSettings {
    val moduleName: String
    val release: Int
    val multiRelease: Boolean get() = false
    val vendor: String?
}

// Keep the Java 8 library classes intact. javac compiles only the upstream module
// descriptor with the main JAR patched in, just as in the two Gradle builds.
@TaskAction
fun modularJar(
    settings: JpmsSettings,
    artifactId: String?,
    version: String?,
    @Input descriptor: Path,
    @Input compileClasspath: Classpath,
    @Input jar: CompilationArtifact,
    @Output output: Path,
) {
    requireNotNull(artifactId)
    requireNotNull(version)
    require(listOf(artifactId, version).all { it.matches(Regex("[a-zA-Z0-9._-]+")) })
    val dir = Files.createDirectories(output.resolve("descriptor"))
    val args = mutableListOf(
        "-proc:none", "--release", settings.release.toString(),
        "--module-path", compileClasspath.resolvedFiles.filter { it != jar.artifact && it.toString().endsWith(".jar") }
            .joinToString(File.pathSeparator),
        "--patch-module", "${settings.moduleName}=${jar.artifact}", "-d", dir.toString(),
    )
    if (settings.multiRelease) args += listOf("--module-version", version)
    args += descriptor.toString()
    // The JRE hosting KTC plugins has no system compiler. Use the build JDK on PATH.
    val javac = ProcessBuilder(listOf("javac") + args).inheritIO().start()
    check(javac.waitFor() == 0) { "Could not compile module-info.java" }

    val target = output.resolve("$artifactId-jvm-$version.jar")
    val prefix = if (settings.multiRelease) "META-INF/versions/${settings.release}/" else ""
    JarFile(jar.artifact.toFile()).use { original ->
        val manifest = original.manifest ?: Manifest()
        with(manifest.mainAttributes) {
            put(Attributes.Name.MANIFEST_VERSION, "1.0")
            if (settings.multiRelease) put(Attributes.Name.MULTI_RELEASE, "true")
            else putValue("Automatic-Module-Name", settings.moduleName)
            settings.vendor?.let {
                put(Attributes.Name.IMPLEMENTATION_TITLE, artifactId)
                put(Attributes.Name.IMPLEMENTATION_VENDOR, it)
                put(Attributes.Name.IMPLEMENTATION_VERSION, version)
            }
        }
        JarOutputStream(Files.newOutputStream(target)).use { out ->
            fun add(path: String, write: () -> Unit) {
                out.putNextEntry(JarEntry(path).apply { time = 0 })
                write()
                out.closeEntry()
            }
            add("META-INF/MANIFEST.MF") { manifest.write(out) }
            add(prefix + "module-info.class") { Files.copy(dir.resolve("module-info.class"), out) }
            original.entries().asSequence().filterNot { it.isDirectory || it.name == "META-INF/MANIFEST.MF" }
                .sortedBy { it.name }.forEach { entry ->
                    add(entry.name) { original.getInputStream(entry).use { it.copyTo(out) } }
                }
        }
    }
    println("Created $target")
}
