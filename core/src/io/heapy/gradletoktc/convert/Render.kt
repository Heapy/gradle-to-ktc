package io.heapy.gradletoktc.convert

import io.heapy.gradletoktc.model.*
import kotlinx.serialization.json.JsonPrimitive

// JSON-quoted strings are YAML scalars. Keep simple KTC paths, catalog links and
// Maven coordinates readable and protect ambiguous values, keys and comments.
private val plain = Regex("""[a-zA-Z0-9_$/][a-zA-Z0-9_.$/:@+~=-]*""")
private fun scalar(text: String): String =
    if (plain.matches(text) && !text.endsWith(':') && text.lowercase() !in setOf("yes","no","null","true","false","on","off") &&
        text.toDoubleOrNull() == null) text else JsonPrimitive(text).toString()

private fun StringBuilder.settings(values: Settings, prefix: String = "") {
    val indent = "  ".repeat(prefix.count { it == '.' })
    values.keys.map { it.removePrefix(prefix).substringBefore('.') }.distinct().sorted().forEach { key ->
        val path = prefix + key
        append("$indent$key:")
        when (val value = values[path]) {
            null -> {
                appendLine()
                settings(values.filterKeys { it.startsWith("$path.") }, "$path.")
            }
            is Value.Text -> appendLine(" ${scalar(value.text)}")
            is Value.Number -> appendLine(" ${value.int}")
            is Value.Flag -> appendLine(" ${value.boolean}")
            is Value.Items -> {
                appendLine()
                value.items.forEach { appendLine("$indent  - ${scalar(it)}") }
            }
            is Value.Properties -> {
                appendLine()
                value.entries.toSortedMapPortable().forEach { (k,v) -> appendLine("$indent  ${scalar(k)}: ${scalar(v)}") }
            }
        }
    }
}

private fun <V> Map<String, V>.toSortedMapPortable() = entries.sortedBy { it.key }

private fun StringBuilder.dependency(d: Dependency) {
    val ref = scalar(d.target.notation())
    val scope = when (d.scope) {
        Scope.COMPILE_AND_RUNTIME -> null
        Scope.COMPILE_ONLY -> "compile-only"
        Scope.RUNTIME_ONLY -> "runtime-only"
        Scope.KSP, Scope.JAVA_PROCESSOR -> error("Processors belong in settings")
    }
    appendLine(when {
        d.bom -> "  - bom: $ref"
        d.exported && scope != null -> "  - $ref:\n      scope: $scope\n      exported: true"
        d.exported -> "  - $ref: exported"
        scope != null -> "  - $ref: $scope"
        else -> "  - $ref"
    })
}

private fun renderModule(m: KtcModule, common: Settings): String = buildString {
    if (m.product == "kmp/lib") {
        appendLine("product:")
        appendLine("  type: kmp/lib")
        appendLine("  platforms: [${m.source.platforms.joinToString { scalar(it) }}]")
    } else appendLine("product: ${m.product}")
    if (m.mavenLayout) appendLine("layout: maven-like")
    if (common.isNotEmpty()) appendLine("\napply:\n  - //common.module-template.yaml")
    if (m.source.groups.isNotEmpty()) {
        appendLine("\naliases:")
        m.source.groups.toSortedMapPortable().forEach { (name, members) ->
            appendLine("  - ${scalar(name)}: [${members.joinToString { scalar(it) }}]")
        }
    }
    val local = m.settings - common.keys
    if (local.isNotEmpty()) {
        appendLine()
        settings(local)
    }
    val custom = m.repositories.filterNot { it in defaultRepositories }
    val disabled = defaultRepositories - m.repositories.toSet()
    if (custom.isNotEmpty() || disabled.isNotEmpty()) {
        appendLine("\nrepositories:")
        custom.forEach { appendLine("  - ${scalar(it)}") }
        disabled.forEach { (id, url) ->
            appendLine("  - id: $id")
            appendLine("    url: $url")
            appendLine("    resolve: false")
        }
    }
    m.dependencies.groupBy { it.facet.section("dependencies") }.toSortedMapPortable().forEach { (key, deps) ->
        appendLine("\n$key:")
        deps.forEach { dependency(it) }
    }
}

internal fun render(project: KtcProject, gradleVersion: String): Plan {
    val files = linkedMapOf<String, String>()
    val distribution = project.modules.any { "plugins.application.enabled" in it.settings }
    val subprojects = buildList {
        addAll(project.modules.map { it.source.directory }.filter { it != "." })
        if (distribution) add(APPLICATION_PLUGIN)
    }.sorted()
    require(subprojects.distinct().size == subprojects.size) { "Project path collides with $APPLICATION_PLUGIN" }
    if (subprojects.isNotEmpty()) files["project.yaml"] = buildString {
        appendLine("modules:")
        subprojects.forEach { appendLine("  - ${scalar(it)}") }
        if (distribution) appendLine("\nplugins:\n  - //$APPLICATION_PLUGIN")
    }
    if (project.common.isNotEmpty()) files["common.module-template.yaml"] = buildString { settings(project.common) }
    val records = project.modules.map { m ->
        files[join(m.source.directory,"module.yaml")] = renderModule(m, project.common)
        ModuleRecord(m.source.id, m.source.directory, m.product, m.source.platforms, m.copies.any { copy ->
            val relative = if (m.source.directory == ".") copy.to else copy.to.removePrefix(m.source.directory + "/")
            (relative.startsWith("test/") || relative.startsWith("test@") || relative.startsWith("src/test/")) &&
                (relative.endsWith(".kt") || relative.endsWith(".java"))
        })
    }
    return Plan(files, MigrationReport(gradleVersion, records, files.keys.sorted(),
        project.modules.flatMap { it.copies }, project.diagnostics), distribution)
}

internal fun plan(snapshot: Snapshot, hints: Hints): Plan =
    render(interpret(normalize(snapshot, hints), hints), snapshot.gradleVersion)
