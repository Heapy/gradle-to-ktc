# Architecture and evidence

## One converter across Gradle versions

```text
project gradlew + embedded model.gradle
               │
               ▼
     schema 1 Gradle snapshot ──┐
                                ▼
source inventory + hints ──► normalize ──► interpret ──► render ──► staged write
                                                                       │
      fresh Gradle baseline ───────────────► compare ◄── KTC build ◄────┘
                                               │
                                report → edit KTC files → verify again
```

The native binary launches the project's wrapper with an init script in a private temporary directory. Version-specific Gradle, Kotlin and Android classes stay in Gradle's process. The script uses public Gradle types and optional plugin properties where capabilities vary. For example, project dependencies use `path` when present and fall back to the older project API. A wrapper version is recorded in every snapshot.

The init script runs after project configuration with configuration caching and configure-on-demand disabled for that invocation. It does not install a user-wide init script. Build scripts and convention plugins still execute. Inspection records declarations. Verification is a separate invocation that requests selected tests, artifacts and resolved dependency graphs.

Verification respects parallel Gradle builds. Each participating project registers its own `gradleToKtcCollectBaseline` task. Its action resolves that project's classpaths while Gradle holds the owning project lock. The root `gradleToKtcBaseline` task waits for all collectors, checks that each one reported and writes rows in project-path order.

## Contract

The [snapshot types](../core/src/io/heapy/gradletoktc/model/Snapshot.kt) define the wire format. Schema 1 requires `schema`, `gradleVersion`, `rootName` and `projects`. Each project needs its logical `path`, physical `dir` and root-relative build `file`. The root has `path: ":"` and `dir: "."`. Module source roots are relative to their project directory. Snapshot and report file names always use forward slashes.

A minimal replayable JVM snapshot has this shape.

```json
{
  "schema": 1,
  "gradleVersion": "9.9.3",
  "rootName": "sample",
  "projects": [{
    "path": ":",
    "dir": ".",
    "file": "build.gradle.kts",
    "plugins": ["org.jetbrains.kotlin.jvm"],
    "kotlinVersion": "2.4.20",
    "jvm": {"jdk": 17, "release": 17},
    "repositories": ["https://repo.maven.apache.org/maven2"],
    "sources": [{"name": "main", "kotlin": ["src/main/kotlin"]}],
    "dependencies": [{"configuration": "implementation", "coordinate": "com.squareup.okio:okio:3.18.2"}]
  }]
}
```

Save the JSON and pass it to `convert DIR --from-snapshot FILE`. Replay uses the source tree to map actual files, version catalogs, layout collisions and script hints. Unsupported schema versions, duplicate project identities and paths outside the source root fail validation. Changing the wire contract requires updating both the exporter and Kotlin types, plus replay tests.

## Translation stages

| Stage | Responsibility |
| --- | --- |
| [Exporter](../exporter/model.gradle) | Observe applied plugins, repositories, source roots, Kotlin targets, compiler and test settings, declared dependencies, publication information, Android identity and generator outputs. |
| [Normalize](../core/src/io/heapy/gradletoktc/convert/Normalize.kt) | Separate products from aggregators. Resolve logical project IDs to physical paths. Translate source sets, configurations, scopes, exports, BOMs and platform groups. Record unsupported semantics. |
| [Interpret](../core/src/io/heapy/gradletoktc/convert/Interpret.kt) | Select KTC products, settings, built-in technologies and shared template values. Use evaluated dependency coordinates and preserve unambiguous aliases when a version catalog is available. |
| [Layout](../core/src/io/heapy/gradletoktc/convert/Layout.kt) | Keep standard JVM roots or map sources and resources to KTC directories. Report collisions instead of silently choosing a file. |
| [Render](../core/src/io/heapy/gradletoktc/convert/Render.kt) | Emit deterministic YAML with type-aware scalar quoting, root-relative module links and scoped dependencies. |
| [Writer](../core/src/io/heapy/gradletoktc/runtime/Writer.kt) | Preflight destinations, reject symlinks in project paths and conflicting files, stage content, verify hashes and move each file into place. |
| [Verifier](../core/src/io/heapy/gradletoktc/verify/Verifier.kt) | Reinspect the source, run Gradle and KTC, collect evidence, compare outputs and report failures. |

The conversion stages accept data and return values. Process execution, filesystem access and mutable workspace state stay at the edges. JVM, macOS, Linux and Windows share the same conversion and verification implementations.

## Verification coverage

The verifier runs Gradle's injected `:gradleToKtcBaseline` task with `--rerun-tasks --no-build-cache`. The KTC wrapper receives a fresh `--build-dir` for each pass so old reports cannot satisfy a new check. The original source wrapper may update its ordinary caches and build outputs.

* **Inputs** — Re-export the observed configuration, compare module and diagnostic plans, compare detached source and resource sets, and check each copied file against its original.
* **Tests** — Compare multisets of class, method and outcome from Gradle test events and KTC JUnit XML. A failed test, missing occurrence or invalid suite count blocks verification. A Gradle baseline that skips every test or observes no tests despite having test sources also blocks it. JVM and Android host results are aggregated per module.
* **Graphs** — Compare selected external versions per production and applicable test classpath. A missing dependency or version change blocks the result. Additions are shown as warnings, including Kotlin compatibility artifacts that KTC supplies implicitly. Direct project links are checked through builds and module artifact evidence.
* **JVM** — Compare class entries, bytecode versions, public and protected JVM signatures, resource hashes, manifest attributes and the number of Kotlin metadata entries. The class reader resolves constant-pool references, generic signatures, declared exceptions, parameter names when present and constant fields. JAR and metadata name changes are reported. Annotations, Kotlin-specific metadata and behavioral compatibility still need review.
* **Applications** — Build ZIP and TAR on each side. Check script names and entry point, executable Unix TAR mode, packaged project JAR identities, external JAR hashes, additional files and KTC launcher JVM options. TAR file content must match the corresponding ZIP. Only the trusted integration fixtures actually execute start scripts.
* **Multiplatform** — Compare native KLIB target, compiler, ABI and metadata versions, dependency names and package metadata hashes. Compare Android libraries by namespace, selected manifest entries, resource hashes and class versions, including JARs stored in different AAR locations. Host tests and compiled KLIBs do not exercise native devices or release binaries.
* **Android apps** — Use the source build's `aapt2` on both debug APKs. Compare package identity, SDK and version fields, reported permissions and launchers, resource values, packaged files and presence of DEX bytecode. Device behavior, signing and Play delivery are outside this check.

Keep the report when a check fails. A new Gradle or KTC version may need an adapter for changed task names, dependency tree syntax or artifact layouts. Resolve the specific discrepancy before accepting equivalence.

## Lessons from public builds

The [pinned project trials](../integration-tests/ports/README.md) exercise JVM test suites, custom build logic, composite builds and multiplatform layouts. Gradle can attach several runtime targets to one suite. The default test task alone cannot prove coverage of those runtimes. The exporter reports additional target names and flags machine-local test inputs without copying their absolute values. A local test fixture can be included as test source while fixture publication and extra source sets remain review items.

Compiler options also affect the produced API. The JVM module name participates in Kotlin name mangling, so the converter preserves it when possible. KTC supplies its own module name. On compilers that treat the resulting duplicate-argument warning as an error, a project that enables warnings as errors needs an explicit decision. The KotlinPoet trial shows how to verify the resulting signatures. Other targeted checks, such as Turbine on Node and Chromium, supplement the CLI verifier and do not clear its blocking diagnostics.

## Repair and recheck

The [migration skill](../plugins/gradle-to-ktc/skills/gradle-to-ktc/SKILL.md) starts only on [explicit user invocation](../README.md#migrate-a-project). Its launcher downloads a versioned CLI and verifies the archive before extraction. Kortex's [kotlin-toolchain skill](https://github.com/Heapy/kortex/tree/main/plugins/kortex/skills/kotlin-toolchain) helps the agent interpret the generated wrapper version and repair settings or build logic. It never starts the migration itself. The CLI runs independently of the agent and needs no model credentials.

After editing the generated configuration, rerun `verify` against the same output directory. The verifier checks the bundled launcher before each invocation, reruns the builds and records the differences. Measured parity and blocking translation diagnostics are reported separately. Both must be clear for an overall success.

Each generated file is replaced atomically. An interrupted multi-file write can still leave a partial migration. Conversion refuses to replace conflicting files or edited output. Use a new destination to regenerate and review changes side by side.

## Metadata lifetime

| File under `.gradle-to-ktc/` | Meaning |
| --- | --- |
| `snapshot.json` | Versioned Gradle declarations used for conversion |
| `migration-report.json` | Selected output, modules, copies, generated files and diagnostics |
| `state.json` | Source identity, generated file hashes, snapshot and report hashes |
| `verification.json` | Most recent machine checks |
| `result.json` | Overall status, evidence, diagnostics and the success flag |

Metadata is local to the conversion and excluded from Git. Hashes detect ordinary edits and stale inputs. They are not signatures. A new verification replaces the current verdict. Reconvert to update changed Gradle inputs, or choose a fresh target if ownership checks detect conflicts.
