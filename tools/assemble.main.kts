#!/usr/bin/env kotlinr
// Omit --out to validate an already assembled release.
@file:Import("lib/common.main.kts", "lib/products.main.kts", "lib/bundle.main.kts")

val options = Arguments(args, "kotlinr tools/assemble.main.kts SOURCE [--out NEW_DIR] [--tag TAG]")
val out = options.path("--out")
val tag = options.option("--tag") ?: releaseTag
val source = kotlin.io.path.Path(options.positional(1).single())
assemble(source, tag, out)
