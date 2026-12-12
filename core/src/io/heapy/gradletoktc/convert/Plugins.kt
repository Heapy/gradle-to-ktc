package io.heapy.gradletoktc.convert

import io.heapy.gradletoktc.model.Diagnostic
import io.heapy.gradletoktc.model.GradleProject
import io.heapy.gradletoktc.model.Severity

private val candidates = mapOf(
    "org.jetbrains.dokka" to "ktc-dokka",
    "org.jetbrains.kotlinx.kover" to "ktc-kover",
    "org.jlleitschuh.gradle.ktlint" to "ktc-ktlint",
    "org.jmailen.kotlinter" to "ktc-ktlint",
    "com.diffplug.spotless" to "ktc-spotless",
    "com.google.cloud.tools.jib" to "ktc-jib",
    "org.jetbrains.kotlinx.binary-compatibility-validator" to "ktc-bcv",
    "app.cash.sqldelight" to "ktc-sqldelight",
    "io.gitlab.arturbosch.detekt" to "detekt-config",
    "dev.detekt" to "detekt-config",
    "me.champeau.jmh" to "ktc-benchmark",
    "io.quarkus" to "ktc-quarkus",
)
private val unsupported = setOf(
    "org.jetbrains.kotlin.kapt","java-test-fixtures","jacoco","com.gradleup.shadow",
    "com.github.johnrengelman.shadow","org.jetbrains.kotlin.plugin.noarg","org.jetbrains.kotlin.plugin.allopen",
    "org.jetbrains.kotlin.plugin.spring","org.jetbrains.kotlin.plugin.jpa","signing",
)

internal fun pluginDiagnostics(p: GradleProject, diagnostics: MutableList<Diagnostic>) {
    for (id in p.plugins) {
        val candidate = candidates[id]
        val coveredBySpring = id in setOf("org.jetbrains.kotlin.plugin.spring", "org.jetbrains.kotlin.plugin.jpa") &&
            "org.springframework.boot" in p.plugins
        if (candidate == null && (id !in unsupported || coveredBySpring)) continue
        val advice = if (candidate != null) {
            "Compare Heapy/$candidate features and pin a compatible source with ktc-plugins."
        } else "Port the relevant behavior to KTC settings or a local plugin and compare its outputs."
        diagnostics += Diagnostic(p.path, Severity.blocking, "PLUGIN_REVIEW", p.file,
            "Plugin $id needs manual translation.", advice)
    }
    p.pluginClasses.filterNot { name ->
        listOf("org.gradle.", "org.jetbrains.kotlin.", "com.android.", "org.jetbrains.compose.",
            "com.google.devtools.ksp.", "org.jetbrains.dokka.", "org.springframework.boot.", "io.ktor.").any(name::startsWith)
    }.forEach { name ->
        diagnostics += Diagnostic(p.path, Severity.warning, "PLUGIN_IMPLEMENTATION", p.file,
            "Applied plugin class $name.", "Inspect convention sources for checks or generated outputs beyond evaluated settings.")
    }
}
