# Contributing

For a conversion issue, include the CLI version, Gradle wrapper version, OS, JDK, a minimal example and the diagnostic code. Explain which Gradle behavior must be preserved. Redact local paths and secrets. See [Security](SECURITY.md) for private reports.

## Build and test

Use JDK 17 and the [Kotlin compiler distribution](https://github.com/JetBrains/kotlin/releases/tag/v2.4.21) with `kotlinr` on your PATH. CI uses Kotlin 2.4.21. Run the following commands at the repository root.

The checked-in `./kotlin` wrapper builds the converter. On Windows use `.\kotlin.bat`. The separate `kotlinr` command runs the standalone scripts, resolves their pinned dependencies from Maven Central and caches compiled scripts on first use.

After editing a shared `.main.kts` file, point `KOTLIN_MAIN_KTS_COMPILED_SCRIPTS_CACHE_DIR` at a fresh directory before testing. Kotlin 2.4.21 can reuse a compiled entry point after an imported script changes. CI includes all scripts in its cache key.

```sh
kotlinr tools/embed.main.kts --check
kotlinr tools/test.main.kts
kotlinr integration-tests/ports/test.main.kts
./kotlin test -m core -p jvm
./kotlin package -m jvm
java -jar build/tasks/_jvm_executableJarJvm/jvm-jvm-executable.jar --help
kotlinr integration-tests/run.main.kts --binary build/tasks/_jvm_executableJarJvm/jvm-jvm-executable.jar --case repair
```

The two script test suites print the number of passed checks. The `repair` case creates a two-module project, confirms a test fails with a missing environment override, edits the generated configuration and verifies the repaired port. It also checks that a second conversion preserves manual edits. Use `--case jvm` for the standard path. See the [CI matrix](.github/workflows/ci.yml) for Gradle versions and additional fixtures.

## Make a change

* Start with a focused regression test in `core/test`, a JVM filesystem test in `core/test@jvm` or a real build in `integration-tests/fixtures`. Keep conversion logic shared across targets.
* For a change to the model, update the [exporter](exporter/model.gradle), [snapshot contract](core/src/io/heapy/gradletoktc/model/Snapshot.kt) and [replay example](docs/architecture.md) together. Reject unsupported semantics explicitly.
* After editing embedded assets, wrappers, `run.sh` or `run.ps1`, run `kotlinr tools/embed.main.kts`. Commit the generated changes. Review the original sources of encoded assets.
* Edit the [migration skill](plugins/gradle-to-ktc/skills/gradle-to-ktc/SKILL.md) in the plugin. Both `npx` and the release ZIP use this tree. Bump the [portable manifest](plugins/gradle-to-ktc/plugin.json) version for plugin changes and run `kotlinr tools/embed.main.kts`. It updates the host manifests and both marketplace indexes. Codex and Claude Code share the Claude marketplace index. Junie uses its own index.
* Keep migration user-invoked. Codex reads `policy.allow_implicit_invocation` in `agents/openai.yaml` and Claude Code reads `disable-model-invocation` in `SKILL.md`. Junie's extension root is the skill directory itself so it registers `commands/gradle-to-ktc.md` without discovering a nested `skills/` directory. Test an ordinary migration question and an explicit command separately.
* Keep downloaded projects, logs, caches and credentials out of commits. The [project trials](integration-tests/ports/README.md) run separately from CI and execute pinned third-party builds.

See [distribution](docs/distribution.md) for native builds, installer tests and the release process.
