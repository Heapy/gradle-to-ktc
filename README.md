# gradle-to-ktc

[![CI](https://github.com/Heapy/gradle-to-ktc/actions/workflows/ci.yml/badge.svg)](https://github.com/Heapy/gradle-to-ktc/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/Heapy/gradle-to-ktc)](https://github.com/Heapy/gradle-to-ktc/releases/latest)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)

Migrate a Gradle project to [Kotlin Toolchain](https://github.com/JetBrains/kotlin-toolchain) (KTC) with your coding agent. Keep both builds side by side and see which tests, dependencies and artifacts match.

The [gradle-to-ktc skill](plugins/gradle-to-ktc/skills/gradle-to-ktc/SKILL.md) runs **only when you [invoke it explicitly](#migrate-a-project)**. It downloads the CLI and uses [Kortex's kotlin-toolchain skill](https://github.com/Heapy/kortex/tree/main/plugins/kortex/skills/kotlin-toolchain) to help repair the generated build. For scripts and CI, use the [standalone CLI](#standalone-cli).

## Install the skills

Choose **one** installation method. The [plugins](#agent-plugins) include the Kortex suite. For Codex and Claude Code, [npx](#individual-skills-with-npx) can install just the two skills. If you already use Kortex, update it to 0.17.12 or newer and skip the Kortex installation steps.

Already installed the converter? [Update the workflow](docs/distribution.md#updating-the-migration-workflow) for manual invocation. The original v0.1.0 skill ZIP predates this change.

### Agent plugins

Run the commands for your agent. Each host keeps the plugins in its own cache.

**Codex** — run in your terminal.

```sh
codex plugin marketplace add Heapy/kortex
codex plugin add kortex@kortex
codex plugin marketplace add Heapy/gradle-to-ktc
codex plugin add gradle-to-ktc@gradle-to-ktc
```

**Claude Code** — run inside Claude Code.

```text
/plugin marketplace add Heapy/kortex
/plugin install kortex@kortex
/plugin marketplace add Heapy/gradle-to-ktc
/plugin install gradle-to-ktc@gradle-to-ktc
```

**Junie** — run inside Junie.

```text
/extensions marketplace add Heapy/kortex
/extensions install kortex
/extensions marketplace add Heapy/gradle-to-ktc
/extensions install gradle-to-ktc
```

Junie exposes the migration as a slash command. If `/skills` also lists `gradle-to-ktc` from a shared installation, run `/skills gradle-to-ktc disable` in Junie. The extension command stays available.

### Individual skills with npx

With Node.js installed, run the [Skills CLI](https://skills.sh/docs/cli) in your terminal and select Codex or Claude Code. The `-g` flag installs the two skills for your user account. Omit it for a project-only install.

```sh
npx skills add Heapy/kortex --skill kotlin-toolchain -g
npx skills add Heapy/gradle-to-ktc --skill gradle-to-ktc -g
```

## Migrate a project

Open a **trusted** Gradle project with a working wrapper, a compatible JDK and any SDKs your build uses. Even a live dry run evaluates Gradle code. Start a new agent session after installing or updating.

Start your request with the command for your installation. Asking a general migration question or using `kotlin-toolchain` alone leaves the converter idle.

| Agent | Plugin or extension | Individual skill |
| --- | --- | --- |
| Codex | `$gradle-to-ktc:gradle-to-ktc` | `$gradle-to-ktc` |
| Claude Code | `/gradle-to-ktc:gradle-to-ktc` | `/gradle-to-ktc` |
| Junie | `/gradle-to-ktc` | Use the extension |

For example, with the Codex plugin you can send this request.

> $gradle-to-ktc:gradle-to-ktc Migrate this project into a new sibling directory. Keep the Gradle build intact. Fix the generated configuration, rerun verification and report what passed, what changed and what remains unverified.

On first use the skill verifies the CLI's SHA-256 digest and caches the executable. Automatic download works on Linux with glibc (x64 or ARM64), macOS on Apple silicon and Windows x64. On other hosts, give the agent the path to the [JAR](#standalone-cli) and use Java 17 or newer.

The CLI reads the Gradle model through your wrapper and writes a KTC project. Your agent can then repair the generated files and compare both builds. Review the [verification coverage](#what-verification-covers) and any remaining blockers before retiring Gradle.

## Standalone CLI

Choose a [v0.1.0 download](https://github.com/Heapy/gradle-to-ktc/releases/tag/v0.1.0). Each file has a SHA-256 checksum. Extract the native executable and put it on your PATH, or use the JAR with Java 17 or newer.

| Host | Download |
| --- | --- |
| Linux with glibc | [x64](https://github.com/Heapy/gradle-to-ktc/releases/download/v0.1.0/gradle-to-ktc-linux-x64.tar.gz) · [ARM64](https://github.com/Heapy/gradle-to-ktc/releases/download/v0.1.0/gradle-to-ktc-linux-arm64.tar.gz) |
| macOS on Apple silicon | [ARM64](https://github.com/Heapy/gradle-to-ktc/releases/download/v0.1.0/gradle-to-ktc-macos-arm64.tar.gz) |
| Windows | [x64](https://github.com/Heapy/gradle-to-ktc/releases/download/v0.1.0/gradle-to-ktc-windows-x64.tar.gz) |
| JVM, including Intel Macs | [Executable JAR](https://github.com/Heapy/gradle-to-ktc/releases/download/v0.1.0/gradle-to-ktc.jar) · run with `java -jar gradle-to-ktc.jar --help` |

Prefer a script? See [installers, checksum verification and offline setup](docs/distribution.md). The native packages are unsigned by Apple and Microsoft.

### Convert and verify

Run these commands at the root of a trusted Gradle build. Verification runs both builds and their tests.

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
