package io.heapy.gradletoktc.convert

import io.heapy.gradletoktc.model.*

internal fun layout(m: Module, files: Set<String>, diagnostics: MutableList<Diagnostic>): Pair<Boolean, List<Copy>> {
    val prefix = if (m.directory == ".") "" else "${m.directory}/"
    val roots = m.sources.sortedByDescending { it.path.length }
    val observed = files.asSequence().filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
        .mapNotNull { relative ->
            val owner = roots.firstOrNull { root ->
                (relative == root.path || relative.startsWith(root.path + "/")) &&
                    (root.kind != SourceKind.CODE || relative.endsWith(".kt") || relative.endsWith(".java"))
            } ?: return@mapNotNull null
            relative to owner
        }.toList()
    val maven = m.kind in setOf(Kind.JVM_LIBRARY, Kind.JVM_APPLICATION) && observed.all { (_, root) ->
        val scope = if (root.facet.test) "test" else "main"
        when (root.kind) {
            SourceKind.CODE -> root.path == "src/$scope/kotlin" || root.path == "src/$scope/java"
            SourceKind.RESOURCE -> root.path == "src/$scope/resources"
            else -> false
        }
    }
    val copies = observed.map { (relative, root) ->
        val test = root.facet.test
        val qualifier = root.facet.platform?.let { "@$it" }.orEmpty()
        val dir = when (root.kind) {
            SourceKind.CODE -> if (test) "test" else "src"
            SourceKind.RESOURCE -> if (test) "testResources" else "resources"
            SourceKind.ANDROID_RES -> "res"
            SourceKind.ANDROID_ASSET -> "assets"
            SourceKind.ANDROID_MANIFEST -> "src"
        }
        val tail = if (root.kind == SourceKind.ANDROID_MANIFEST) "AndroidManifest.xml" else relative.removePrefix("${root.path}/")
        val output = if (maven) relative else "$dir$qualifier/$tail"
        Copy(prefix + relative, prefix + output)
    }.sortedBy { it.to }
    val groups = copies.groupBy { it.to.lowercase() }
    groups.values.filter { it.size > 1 }.forEach { conflict ->
        diagnostics += Diagnostic(m.id, Severity.blocking, "SOURCE_COLLISION", m.buildFile,
            "Several inputs would overwrite ${conflict.first().to}: ${conflict.joinToString { it.from }}.",
            "Separate the sources or choose distinct packages before converting.")
    }
    return maven to groups.values.mapNotNull { it.singleOrNull() }
}
