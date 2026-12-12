package port.kwasm

import java.nio.file.Files
import java.nio.file.Path
import org.jetbrains.amper.plugins.Configurable
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction

@Configurable
interface StackChecks {
    val validatedStackChecks: Boolean get() = false
}

@TaskAction
fun writeStackChecks(settings: StackChecks, @Output output: Path) {
    val file = output.resolve("io/heapy/kwasm/ValidatedStackChecks.kt")
    Files.createDirectories(file.parent)
    Files.writeString(file, "package io.heapy.kwasm\n\n" +
        "internal const val CHECK_VALIDATED_TYPED_STACK_TAGS: Boolean = ${settings.validatedStackChecks}\n")
}
