# Contributing

For a conversion issue, include the CLI version, Gradle wrapper version, OS, JDK, a minimal example and the diagnostic code. Explain which Gradle behavior must be preserved. Redact local paths and secrets. See [Security](SECURITY.md) for private reports.

## Build and test

Use the checked-in Kotlin Toolchain wrapper and a JDK 17 for the Gradle fixtures. Substitute `.\kotlin.bat` and `python` on Windows. The port replay scripts require Python 3.12 or newer.

```sh
python3 tools/embed.py --check
python3 -m unittest discover -s tools
python3 -m unittest discover -s integration-tests/ports
./kotlin test -m core -p jvm
./kotlin package -m jvm
java -jar build/tasks/_jvm_executableJarJvm/jvm-jvm-executable.jar --help
python3 integration-tests/run.py --binary build/tasks/_jvm_executableJarJvm/jvm-jvm-executable.jar --case repair
```

The `repair` case creates a two-module project, confirms a test fails with a missing environment override, edits the generated configuration and verifies the repaired port. It also checks that a second conversion preserves manual edits. Use `--case jvm` for the standard path. See the [CI matrix](.github/workflows/ci.yml) for Gradle versions and additional fixtures.

## Make a change

* Start with a focused regression test in `core/test`, a JVM filesystem test in `core/test@jvm` or a real build in `integration-tests/fixtures`. Keep conversion logic shared across targets.
* For a change to the model, update the [exporter](exporter/model.gradle), [snapshot contract](core/src/io/heapy/gradletoktc/model/Snapshot.kt) and [replay example](docs/architecture.md) together. Reject unsupported semantics explicitly.
* After editing embedded assets, wrappers, `run.sh` or `run.ps1`, run `python3 tools/embed.py`. Commit the generated changes. Review the original sources of encoded assets.
* Edit the [migration skill](plugins/gradle-to-ktc/skills/gradle-to-ktc/SKILL.md) in the plugin. Both `npx` and the release ZIP use this tree. Bump the [portable manifest](plugins/gradle-to-ktc/plugin.json) version for plugin changes and run `python3 tools/embed.py`. It updates the host manifests and both marketplace indexes. Codex and Claude Code share the Claude marketplace index. Junie uses its own index.
* Keep migration user-invoked. Codex reads `policy.allow_implicit_invocation` in `agents/openai.yaml` and Claude Code reads `disable-model-invocation` in `SKILL.md`. Junie's extension root is the skill directory itself so it registers `commands/gradle-to-ktc.md` without discovering a nested `skills/` directory. Test an ordinary migration question and an explicit command separately.
* Keep downloaded projects, logs, caches and credentials out of commits. The [project trials](integration-tests/ports/README.md) run separately from CI and execute pinned third-party builds.

See [distribution](docs/distribution.md) for native builds, installer tests and the release process.
