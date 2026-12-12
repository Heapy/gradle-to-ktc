# gradle-to-ktc

[![CI](https://github.com/Heapy/gradle-to-ktc/actions/workflows/ci.yml/badge.svg)](https://github.com/Heapy/gradle-to-ktc/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/Heapy/gradle-to-ktc)](https://github.com/Heapy/gradle-to-ktc/releases/latest)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)

Convert a Gradle project to [Kotlin Toolchain](https://github.com/JetBrains/kotlin-toolchain) (KTC) and check what changed. The CLI reads the build through the project's own Gradle wrapper, writes KTC configuration and compares tests, dependencies and artifacts. You can keep both builds side by side while you work through differences.

The CLI runs on its own. An [optional skill](skills/gradle-to-ktc/SKILL.md) helps your existing coding agent review diagnostics, edit the generated build and rerun verification.

## Install

Choose a [v0.1.0 download](https://github.com/Heapy/gradle-to-ktc/releases/tag/v0.1.0). Each file has a SHA-256 checksum. Extract the native executable and put it on your PATH, or use the JAR with Java 17 or newer.

| Host | Download |
| --- | --- |
| Linux with glibc | [x64](https://github.com/Heapy/gradle-to-ktc/releases/download/v0.1.0/gradle-to-ktc-linux-x64.tar.gz) · [ARM64](https://github.com/Heapy/gradle-to-ktc/releases/download/v0.1.0/gradle-to-ktc-linux-arm64.tar.gz) |
| macOS on Apple silicon | [ARM64](https://github.com/Heapy/gradle-to-ktc/releases/download/v0.1.0/gradle-to-ktc-macos-arm64.tar.gz) |
| Windows | [x64](https://github.com/Heapy/gradle-to-ktc/releases/download/v0.1.0/gradle-to-ktc-windows-x64.tar.gz) |
| JVM, including Intel Macs | [Executable JAR](https://github.com/Heapy/gradle-to-ktc/releases/download/v0.1.0/gradle-to-ktc.jar) · run with `java -jar gradle-to-ktc.jar --help` |

Prefer a script? See [installers, checksum verification and offline setup](docs/distribution.md). The native packages are unsigned by Apple and Microsoft.

## Convert a project

Start at the root of a **trusted** Gradle build with a working wrapper and matching JDK. Android projects also need their SDK. Inspection and live conversion run Gradle code, including during a dry run. Verification runs both builds and their tests.

```sh
gradle-to-ktc convert . --out ../ktc-copy --dry-run
gradle-to-ktc convert . --out ../ktc-copy
gradle-to-ktc verify . --out ../ktc-copy
```

The first command previews the plan. The second creates a separate project with sources, resources, `module.yaml` files, KTC 0.15.0 wrappers and any required project configuration. The third compares it with a fresh Gradle baseline. Use the same `--out` each time. Omitting it allows conversion **in place** for compatible layouts.

Open `../ktc-copy/.gradle-to-ktc/` to investigate a difference.

- `migration-report.json` lists module mappings, generated files, unsupported settings and suggestions.
- `result.json` records verification steps, per-module differences and overall `success`.
- After editing the generated build, run `verify` again. Conversion refuses to overwrite edited files. To regenerate from changed inputs, use a fresh destination.

For a reproducible plan, save `gradle-to-ktc inspect .` as UTF-8 JSON, then pass `--from-snapshot FILE` to `convert`. Replay reads the source tree and skips Gradle execution. Treat snapshots and reports as private until reviewed.

## Use with an agent

Unpack the [skill ZIP](https://github.com/Heapy/gradle-to-ktc/releases/download/v0.1.0/gradle-to-ktc-skill.zip) in your agent's skills directory. The folder contains `SKILL.md` and versioned shell and PowerShell launchers. The skill can also use an installed CLI. Try this request in the project.

> Use gradle-to-ktc to port this build into a sibling directory. Keep the Gradle project intact, fix the generated configuration where possible, and show me the checks that passed and any remaining blockers.

## What verification covers

| Project | Evidence compared |
| --- | --- |
| Java and Kotlin/JVM | Test identities and outcomes, resolved classpaths, JVM signatures, bytecode targets, JAR resources and manifests |
| JVM applications | Distribution archives, launchers, entry point and runtime JARs using the bundled [application plugin](third-party/ktc-application/UPSTREAM) |
| Kotlin Multiplatform | Mapped source sets, JVM checks, supported native library metadata and Android library outputs |
| Android | Host tests, AAR contents, debug APK identity, resources and packaged assets |

CI exercises Gradle **7.6.4, 8.14.5 and 9.9.3** across a set of Kotlin and Groovy fixtures. Custom tasks, generators, additional test runtimes, publishing, device behavior, release signing and untested targets need separate review. The [11 real project trials](integration-tests/ports/README.md) show the adjustments and remaining differences for each port.

For CI, use `--json` for machine-readable output. Exit `0` means the requested command succeeded. A successful conversion still needs verification. Exit `1` indicates an incomplete migration or failed comparison. Exit `2` indicates a usage or setup error. `--offline` applies only to Gradle resolution.

[Architecture and evidence](docs/architecture.md) · [Build and contribute](CONTRIBUTING.md) · [Security](SECURITY.md) · [Apache 2.0](LICENSE)
