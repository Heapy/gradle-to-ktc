#!/usr/bin/env kotlinr
// Run from the converter checkout. Each pinned project and its helper scripts get a fresh working directory.
@file:Import("../../tools/lib/common.main.kts", "lib/sources.main.kts", "lib/trial.main.kts", "lib/compare-trial.main.kts")

import kotlin.io.path.*
import kotlin.system.exitProcess

val options = Arguments(args, "kotlinr integration-tests/ports/run.main.kts PROJECT --binary FILE " +
    "[--work DIR] [--archive FILE] [--raw | --test | --platforms]\nProjects: ${projects.keys.sorted().joinToString()}")
val binary = options.requiredPath("--binary").toRealPath()
val work = options.path("--work") ?: Path("build/port-replay").absolute()
val archive = options.path("--archive")
val raw = options.flag("--raw")
val runTests = options.flag("--test")
val platforms = options.flag("--platforms")
val name = options.choice(options.positional(1).single(), projects.keys)
if (listOf(raw, runTests, platforms).count { it } > 1) options.invalid("Choose only one replay mode")
if (platforms && name != "turbine") options.invalid("--platforms applies to turbine")

val trial = newTrial(work, name)
val replay = Replay(trial, binary)
replay.convert(archive, raw)
if (runTests || platforms) {
    replay.test()
    if (platforms) replay.platforms()
    val checks = compareTrial(trial, platforms)
    (trial.logs / "checks.json").save(checks)
    println(checks.pretty())
    // An independent runner cannot erase a stock test failure.
    if (!scopedChecksPassed(checks)) exitProcess(1)
}
