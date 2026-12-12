package io.heapy.gradletoktc.model

import kotlinx.serialization.Serializable

@Serializable
internal enum class Severity { info, warning, blocking }

@Serializable
internal data class Diagnostic(
    val module: String,
    val severity: Severity,
    val code: String,
    val source: String,
    val message: String,
    val suggestion: String,
    val task: String? = null,
    val outputs: List<String> = emptyList(),
)

@Serializable
internal data class ModuleRecord(
    val gradlePath: String,
    val directory: String,
    val product: String,
    val platforms: List<String>,
    val tests: Boolean,
)

@Serializable
internal data class Copy(val from: String, val to: String)

@Serializable
internal data class MigrationReport(
    val gradleVersion: String,
    val modules: List<ModuleRecord>,
    val files: List<String>,
    val copies: List<Copy>,
    val diagnostics: List<Diagnostic>,
    val schema: Int = SCHEMA,
    val converter: String = VERSION,
    val targetKtc: String = TARGET,
    val output: String? = null,
) {
    val blocked get() = diagnostics.any { it.severity == Severity.blocking }
}

internal const val APPLICATION_PLUGIN = "ktc-plugins/gradle-application"

internal data class Plan(val files: Map<String, String>, val report: MigrationReport, val distribution: Boolean = false)
