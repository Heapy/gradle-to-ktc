# Distribution

For an agent-assisted migration, [install the plugins or individual skills](../README.md#install-the-skills). [Invoke the migration explicitly](../README.md#migrate-a-project) to start it. The shell and PowerShell launchers fetch the native CLI on first use and leave your PATH unchanged. Kortex supplies the companion `kotlin-toolchain` skill.

To run the converter by itself, use the same CLI as the skill or the JVM JAR. Both embed the Gradle exporter, KTC wrappers and application plugin sources.

## Install from a release

Download the files you intend to use from [v0.1.0](https://github.com/Heapy/gradle-to-ktc/releases/tag/v0.1.0). Each file has a companion `.sha256` file. The release includes `SHA256SUMS` and a GitHub attestation. For example, verify the Unix installer with the GitHub CLI and its companion checksum.

```sh
gh release download v0.1.0 --repo Heapy/gradle-to-ktc --pattern 'install.sh*'
gh attestation verify install.sh --repo Heapy/gradle-to-ktc
shasum -a 256 -c install.sh.sha256
sh install.sh
"$HOME/.local/bin/gradle-to-ktc" --version
```

Linux also supports `sha256sum -c install.sh.sha256`. The installer uses `curl`, `tar` and either `sha256sum` or `shasum`. On Windows x64, use Windows PowerShell 5.1 or PowerShell 7 with `tar.exe`.

```powershell
gh release download v0.1.0 --repo Heapy/gradle-to-ktc --pattern 'install.ps1*'
gh attestation verify install.ps1 --repo Heapy/gradle-to-ktc
if ($LASTEXITCODE -ne 0) { throw 'Attestation failed' }
$expected = (Get-Content .\install.ps1.sha256).Split(' ')[0]
if ((Get-FileHash .\install.ps1 -Algorithm SHA256).Hash -ne $expected) { throw 'Checksum mismatch' }
.\install.ps1
& "$HOME\.local\bin\gradle-to-ktc.exe" --version
```

Add `~/.local/bin` to your PATH if needed. Installers leave shell profiles unchanged. The PowerShell installer also accepts `-Version`, `-InstallDir`, `-DownloadRoot` and `-Sha256`. To run without installing, download and verify `run.sh` or `run.ps1` and invoke it with CLI arguments. On other platforms use `java -jar gradle-to-ktc.jar --help` with JDK 17+.

A checksum from the same source detects download corruption. To pin an archive independently, obtain its trusted digest separately and set `GRADLE_TO_KTC_SHA256`. The launchers verify the downloaded archive before extraction, recheck the cached binary before use, and keep each mirror, version and pin separate. A warm cache works without a network connection. Build wrappers, SDKs and dependencies may still need downloads. macOS and Windows binaries have no Apple Developer ID or Authenticode signature.

| Variable | Purpose |
| --- | --- |
| `GRADLE_TO_KTC_VERSION` | Release version such as `0.1.0` or `v0.1.0` |
| `GRADLE_TO_KTC_DOWNLOAD_ROOT` | HTTPS base URL or local `file:///` mirror above the `v0.1.0` directory |
| `GRADLE_TO_KTC_SHA256` | Trusted lowercase SHA-256 for the platform archive |
| `GRADLE_TO_KTC_INSTALL_DIR` | Installer destination, default `~/.local/bin` |
| `XDG_CACHE_HOME` | Launcher cache parent, default `~/.cache` on Unix or `%LOCALAPPDATA%` on Windows |

## Updating the migration workflow

The user-only invocation policy starts with plugin **0.1.1** and Kortex **0.17.12**. Update both and open a fresh session. The standalone CLI remains at v0.1.0. The skill ZIP attached to that CLI release predates these settings.

* **Codex** — run `codex plugin marketplace upgrade gradle-to-ktc` and `codex plugin marketplace upgrade kortex`. Check the installed versions with `codex plugin list`. If needed, repeat the [plugin add commands](../README.md#agent-plugins).
* **Claude Code** — update each marketplace under `/plugin`, then update both installed plugins.
* **Junie** — run `/extensions update gradle-to-ktc` and `/extensions update kortex`. Confirm `/commands` lists `/gradle-to-ktc`. If `/skills` shows an enabled copy from a shared skills directory, run `/skills gradle-to-ktc disable`. This preserves the extension command.
* **Individual skills** — repeat the [npx installation](../README.md#individual-skills-with-npx) for the same scope and replace the old copies.

## Offline skill installation

From a reviewed checkout, copy the complete [skill directory](../plugins/gradle-to-ktc/skills/gradle-to-ktc) into the Codex or Claude Code skills directory. Include `agents/openai.yaml` alongside `SKILL.md` so the invocation policy travels with it. For a transferable ZIP, [set up Kotlin scripting](../CONTRIBUTING.md#build-and-test), run `kotlinr tools/package.main.kts tools --out build/offline` and extract `build/offline/gradle-to-ktc-skill.zip` on the target machine.

For Junie, copy the checkout and use `/extensions marketplace add <absolute-path-to-checkout>` followed by `/extensions install gradle-to-ktc`. Supply a verified local CLI or JAR and make the project's build dependencies available locally.

## Build a local release

Set up [the script runner and build prerequisites](../CONTRIBUTING.md#build-and-test) and build the target that matches your host. Run these commands from the repository root. The CLI uses the checked-in `kotlin` wrapper. On Windows you can invoke `kotlin.bat`.

| Host for the resulting binary | Build command | Packaging argument |
| --- | --- | --- |
| macOS ARM64 | `./kotlin build -m macos -p macosArm64 -v release` | `macos-arm64` |
| Linux x64 | `./kotlin build -m linux -p linuxX64 -v release` | `linux-x64` |
| Linux ARM64 | `./kotlin build -m linux -p linuxArm64 -v release` | `linux-arm64` |
| Windows x64 | `./kotlin build -m windows -p mingwX64 -v release` | `windows-x64` |
| JVM 17+ | `./kotlin package -m jvm` | `jvm` |

For example, on an Apple Silicon Mac the following creates a binary archive, a skill ZIP and checksums, then exercises the installer in a temporary directory.

```sh
./kotlin build -m macos -p macosArm64 -v release
kotlinr tools/package.main.kts macos-arm64
kotlinr tools/package.main.kts tools
kotlinr integration-tests/release.main.kts macos-arm64
```

Artifacts go under `build/releases/v0.1.0/`. The Linux releases target glibc. CI cross-compiles Linux ARM64 on x64 and runs its archive on an ARM64 runner. Use the JVM JAR on other hosts.

For a local mirror, the directory above each release must be an absolute file URI. In a Unix checkout, after packaging the host binary, run the launcher against the local archive as follows.

```sh
export GRADLE_TO_KTC_DOWNLOAD_ROOT="$(kotlinr -e 'print(java.nio.file.Path.of("build/releases").toUri().toASCIIString().removeSuffix("/"))')"
XDG_CACHE_HOME="$PWD/build/launcher-cache" ./run.sh --version
```

## Publish a version

1. Set the CLI version in `model/Snapshot.kt`, `run.sh` and `run.ps1`. Bump the [plugin version](../plugins/gradle-to-ktc/plugin.json) when shipping skill or launcher changes so hosts refresh their caches. Update examples and write `docs/releases/vMAJOR.MINOR.PATCH.md`. Run `kotlinr tools/embed.main.kts` and [the local checks](../CONTRIBUTING.md).
2. Push to `main` and wait for all [CI jobs](../.github/workflows/ci.yml) to pass. CI assembles the platform archives, JAR, skill, scripts, license and checksums into `release-bundle`. It tests the installers and runs a real Gradle migration on each platform.
3. Tag that exact commit with the matching version and push the tag. The [release workflow](../.github/workflows/release.yml) requires a successful main-branch CI run on that commit. It rechecks the bundle, attests it and publishes the tested files with the release notes. If the artifact expired, rerun CI for the commit first.
4. Download the release into an empty directory. Check `SHA256SUMS` and GitHub attestations, then try the published launchers with a new cache.
