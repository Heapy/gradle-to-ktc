#!/usr/bin/env kotlinr
// Compare two sets of JUnit XML reports and, optionally, their JVM libraries.
@file:Import("../../tools/lib/common.main.kts", "lib/reports.main.kts", "lib/jars.main.kts")

import kotlinx.serialization.json.*
import kotlin.io.path.*
import kotlin.system.exitProcess

val options = Arguments(args, "kotlinr integration-tests/ports/compare.main.kts GRADLE_REPORTS KTC_REPORTS " +
    "[--jars GRADLE_JAR KTC_JAR]")
val jars = options.values("--jars", 2)?.map { Path(it) }
val (original, port) = options.positional(2).map { Path(it) }
val result = buildJsonObject {
    put("tests", testResults(original, port))
    if (jars != null) {
        put("classNamesAndVersions", classResults(jars[0], jars[1]))
        put("javaSignatures", signatureResults(jars[0], jars[1]))
    }
}
println(result.pretty())
if (!result.obj("tests").bool("passed") || !result.values.all { it.jsonObject.bool("matched") }) exitProcess(1)
