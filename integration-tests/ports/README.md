# Public Gradle projects ported to KTC

These are reproducible experiments with KTC **0.15.0**. [The manifest](projects.json) pins six Heapy repositories and five Kotlin libraries by commit, source SHA-256, Gradle wrapper JAR and Gradle distribution. The original source trees stay in the local work directory. All build adjustments are in [overlays.main.kts](overlays.main.kts) and [overlays/](overlays/). They leave application code and test bodies unchanged.

## Replay a port

Use [Kotlin scripting](../../CONTRIBUTING.md#build-and-test) with `kotlinr`, `gh` with GitHub access, and a JDK on `PATH`. Set `JAVA_17_HOME` and `JAVA_25_HOME` to switch JDKs automatically, or set `JAVA_HOME` for one project. The manifest lists the launcher JDK. Upstream Gradle builds may provision additional toolchains. Use a disposable workspace and review the pinned sources. Running these commands executes third-party Gradle and KTC code and can download compilers, dependencies and browser runtimes.

From the converter checkout, build the JAR or use the local native executable as `--binary`.

```sh
./kotlin package -m jvm
cli="$PWD/build/tasks/_jvm_executableJarJvm/jvm-jvm-executable.jar"

# See exactly what the converter produces before any project-specific edits.
kotlinr integration-tests/ports/run.main.kts kodkod --binary "$cli" --work build/raw --raw

# Get a separate KTC project and compare the selected checks with Gradle.
kotlinr integration-tests/ports/run.main.kts kodkod --binary "$cli" --work build/trials --test
kotlinr integration-tests/ports/run.main.kts turbine --binary "$cli" --work build/trials --platforms
```

The default mode converts and applies the recorded edits. `--test` adds JVM checks. `--platforms` includes the JVM checks and runs Turbine on Apple Silicon, Node and Chromium. Use Node 24, an Apple Silicon Mac with Xcode tools, and access to Kotlin/Native and Playwright downloads for that run. Kwasm needs Android SDK 36. For Jansi, the [runtime matrix](overlays/jansi-test/matrix.main.kts) uses the Corretto JDKs that Gradle provisions or you can set `CORRETTO_8_HOME`, `CORRETTO_11_HOME`, `CORRETTO_17_HOME` and `CORRETTO_21_HOME`. The experiments ran on macOS ARM64.

Every project needs an unused destination. Reuse a work directory for different projects. To replay from a previously downloaded tarball, pass `--archive path/to/source.tar.gz`. A mismatched digest stops before extraction. Kotlin Logging's scratch wrapper receives the missing distribution checksum before it runs. The script does not publish artifacts or use service credentials.

* `original/<project>` contains the Gradle baseline.
* `converted/<project>` contains the source-inclusive port and KTC wrappers.
* `results/<project>` contains the model, initial diagnostics, command statuses, logs and `checks.json`. The five small Heapy projects also have the converter's `verify.json`. Keep raw logs private. They can contain local paths and environment information.

An exit of 0 from a test run means its **scoped checks** passed. An unresolved comparison or a failing standard test runner returns 1, even when an independent runner passes. Check the initial conversion diagnostics separately. `verification.passed` covers observed comparisons, while `accepted` also requires clearing blocking diagnostics. Neither a scoped comparison nor a successful rerun certifies all targets or publication.

## Results on 12 December 2026

Across the ten projects with tests, the selected JVM suites produced **2,718 passes and 71 skips** on each side. The total counts a test once per original invocation, including parameterized cases. KotlinPoet and Mockito-Kotlin required separate runners for the KTC-compiled tests. Eight projects passed their selected JVM suites with the standard KTC runner. The remaining project, repo.kotlin.link, had no upstream tests.

| Upstream at the tested revision | JVM results | Port and remaining work |
| --- | ---: | --- |
| [Heapy/argo-workflows-mcp](https://github.com/Heapy/argo-workflows-mcp/tree/7f96273033f2d8953c291da3a4bad3b3a43682bc) | 33 passed | Pinned four dependencies. The two-module build, JVM API and application distributions passed the verifier. Detekt needs a separate port. |
| [Heapy/jansi-test](https://github.com/Heapy/jansi-test/tree/894ba83c7f516ab3b412e442c9d1c3b50d29136b) | 1 passed | Chose JUnit Platform 1.13.4 for Java 8. The same test also passed on Corretto 8, 11, 17 and 21. The verifier flags these additional suite targets. |
| [Heapy/kodkod](https://github.com/Heapy/kodkod/tree/c53168a8819031f6b852cff0dc348609d678e88e) | 307 passed | No overlay. Local test fixtures compile as test sources. The verifier passed for the observed application. Fixture publication and the Docker end-to-end suite remain outside the check. |
| [Heapy/kwasm](https://github.com/Heapy/kwasm/tree/9befb46203e776379ed1b0aca8a4118bd2086177) | 224 passed | Built the JVM CLI and tested five modules. A local source plugin reproduced the generated stack check byte for byte. TCK, generated Wasm contracts, native targets, Gradle plugin and benchmarks remain unverified. |
| [Heapy/repo.kotlin.link](https://github.com/Heapy/repo.kotlin.link/tree/e4a8ef2bf06d4f966b5f0872d89fc261ca41f258) | No suite | Both packaged handlers passed six loopback probes. Verification fails on a WildFly compile dependency and additional Prometheus runtime JARs. |
| [Heapy/snowflake-mcp](https://github.com/Heapy/snowflake-mcp/tree/bc9f4313d0534352b98e44bebe1c300cb483ebf1) | 39 passed | Pinned serialization 1.9.0. Production artifacts and launchers matched. KTC chose `kotlin-test` 2.3.10 where Gradle used 2.1.21. No live Snowflake calls. |
| [cashapp/turbine](https://github.com/cashapp/turbine/tree/4f3a926107b07e68bc2d8ab4a973fc1418ca91dd) | 144 passed | Also matched 142 tests each on macOS ARM64, JS on Node and WasmJS on Node. KTC's Chromium runner passed the same 142 WasmJS tests. Other targets remain unverified. |
| [Kotlin/kotlinx.collections.immutable](https://github.com/Kotlin/kotlinx.collections.immutable/tree/8699d779641e740fe38a713a866002a2dbe56958) | 258 passed | Preserved JVM module name and restored the Java 9 multi-release descriptor. Core only. No benchmarks or other platforms. |
| [oshai/kotlin-logging](https://github.com/oshai/kotlin-logging/tree/eebf59ecc69d970901b63d3ccd02aa94cfd1ba96) | 68 passed | Used Kotlin 2.2.20 with language and API 2.0. Restored Java 17 module descriptor, Java 8 production classes, Java 17 tests and isolated Logback tests. JVM only. |
| [square/kotlinpoet](https://github.com/square/kotlinpoet/tree/e6133202a47d4c9f67f4602e92ea7f4a1fb5690e) | 1,146 passed, 68 skipped | All four JVM modules built. Restored the JVM module name and processor test dependency. The standard test runner fails. Separate execution matched the three suites. |
| [mockito/mockito-kotlin](https://github.com/mockito/mockito-kotlin/tree/6d67f6686c7b36b5898705922f16898bc188bade) | 498 passed, 3 skipped | Used Kotlin 2.2.20 with language and API 2.1. Brought both included test builds into the KTC project. The standard runner fails. Direct JUnit 4 matched all three suites. |

## What the checks prove

The [comparison code](lib/reports.main.kts) matches multisets of class, method, outcome and occurrence count. It normalizes Gradle's platform suffixes, JUnit invocation labels and the object identity in KotlinPoet's `TaggableTest` parameter names. Missing reports, empty suites and mismatched counts fail. `checks.json` includes separate identity digests for comparison.

Compare two existing JUnit XML directories with `kotlinr integration-tests/ports/compare.main.kts GRADLE_REPORTS KTC_REPORTS`. Add `--jars GRADLE_JAR KTC_JAR` to check bytecode and Java signatures as well. The command prints JSON and exits with status 1 for differences or failed tests.

For the scoped library projects, the selected JVM JARs are Turbine, KotlinPoet core, Mockito-Kotlin, Kotlin Logging, immutable collections core and Kwasm core. The checks compare class names and bytecode versions, then compare public and protected declarations and descriptors with `javap`. These checks do not prove Kotlin metadata, annotations, behavioral compatibility or publication parity. The five applications and test projects that run `verify` use the [CLI evidence rules](../../docs/architecture.md). See the individual reports for warnings about extra dependencies, manifests and artifact names.

* Turbine uses whole-module JS test output to preserve the exception name in stack traces. [The Mocha adapter](overlays/turbine/web-tests.main.kts) uses Node and the upstream Mocha installation. It loads the compiled JS tests directly and creates a temporary ES module to start the WasmJS suite inside Mocha. The browser check compares Chromium results with the upstream WasmJS Node suite.
* The [JPMS plugin](overlays/jpms) compiles the original descriptors with `javac` on `PATH`. The JVM checks do not exercise older Apple targets omitted from the generated projects. Kotlin Logging and Mockito-Kotlin require compiler upgrades because the original Kotlin 2.1 compilers are below KTC's minimum.
* KotlinPoet's original JVM module name affects 35 classes. KTC also passes a module name, and Kotlin 2.5 makes the duplicate argument fatal with warnings as errors. The overlay relaxes this setting on that module's JVM compilation only. The replay separately checks for other compiler warnings.
* In KotlinPoet the KTC test listener puts Kotlin stdlib 2.4.21 ahead of the project's 2.5.0. In Mockito-Kotlin JUnit Console adds OpenTest4J, changing the expected exception type, and repeats some nested tests. [The independent runner](overlays/isolated/retest.main.kts) reads the actual KTC test classpaths, removes the conflicting infrastructure and runs the compiled suites again. Original failures stay in the report.
* [The HTTP probes](RepoSmoke.java) start the packaged handler on an ephemeral loopback port and check the home page, health methods, redirect, missing path and metric name. Redirects are never followed. This does not check remote backends.

Signing, publishing, full release pipelines and external deployments were outside these trials. No upstream repository was modified.
