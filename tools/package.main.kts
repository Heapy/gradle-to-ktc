#!/usr/bin/env kotlinr
// Package one platform or the portable launchers, skill and license files.
@file:Import("lib/common.main.kts", "lib/products.main.kts", "lib/archives.main.kts")

import kotlin.io.path.*

val platforms = nativePaths.keys + listOf("jvm", "tools")
val options = Arguments(args, "kotlinr tools/package.main.kts <${platforms.joinToString("|")}> " +
    "[--out DIR] [--tag TAG] [--binary FILE]")
val out = options.path("--out") ?: repoRoot / "build/releases" / releaseTag
val tag = options.option("--tag") ?: releaseTag
val binary = options.path("--binary")
val platform = options.choice(options.positional(1).single(), platforms)
packageProduct(out, platform, tag, binary)
