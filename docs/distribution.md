# Distribution

For an agent-assisted migration, [install the plugins or individual skills](../README.md#install-the-skills). The migration skill includes shell and PowerShell launchers. They fetch the native CLI on first use and leave your PATH unchanged. Kortex supplies the companion `kotlin-toolchain` skill.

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

## Manual skill installation

The [plugin](../plugins/gradle-to-ktc) and `npx` installation follow the repository's current skill. For a fixed release or offline transfer, use the skill ZIP from that release. Its instructions may be older than the ones on `main`. Install Kortex separately if needed.

Verify `gradle-to-ktc-skill.zip` the same way, then extract the entire `gradle-to-ktc` folder under a skills directory recognized by your agent. This example uses `~/.agents/skills`. Use the corresponding location for your agent, with a new destination when upgrading.

```sh
gh release download v0.1.0 --repo Heapy/gradle-to-ktc --pattern gradle-to-ktc-skill.zip
gh attestation verify gradle-to-ktc-skill.zip --repo Heapy/gradle-to-ktc
mkdir -p "$HOME/.agents/skills"
unzip -n gradle-to-ktc-skill.zip -d "$HOME/.agents/skills"
sh "$HOME/.agents/skills/gradle-to-ktc/scripts/run.sh" --version
```

```powershell
gh release download v0.1.0 --repo Heapy/gradle-to-ktc --pattern gradle-to-ktc-skill.zip
gh attestation verify gradle-to-ktc-skill.zip --repo Heapy/gradle-to-ktc
if ($LASTEXITCODE -ne 0) { throw 'Attestation failed' }
Expand-Archive .\gradle-to-ktc-skill.zip -DestinationPath "$HOME\.agents\skills"
& "$HOME\.agents\skills\gradle-to-ktc\scripts\run.ps1" --version
```

You can also copy the checked-in [skill directory](../plugins/gradle-to-ktc/skills/gradle-to-ktc) directly. Restart or reload skills in the host agent as needed. For a fully offline first run, supply an already verified local CLI or JAR and make the project's build dependencies available locally.

## Build a local release

Build the target that matches your host. Run these commands from the repository root. The CLI uses the checked-in `kotlin` wrapper. On Windows you can invoke `kotlin.bat`.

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
python3 tools/package.py macos-arm64
python3 tools/package.py tools
python3 integration-tests/release.py macos-arm64
```

Artifacts go under `build/releases/v0.1.0/`. The Linux releases target glibc. CI cross-compiles Linux ARM64 on x64 and runs its archive on an ARM64 runner. Use the JVM JAR on other hosts.

For a local mirror, the directory above each release must be an absolute file URI. In a Unix checkout, after packaging the host binary, run the launcher against the local archive as follows.

```sh
export GRADLE_TO_KTC_DOWNLOAD_ROOT="$(python3 -c 'from pathlib import Path; print(Path("build/releases").resolve().as_uri())')"
XDG_CACHE_HOME="$PWD/build/launcher-cache" ./run.sh --version
```

## Publish a version

1. Set the CLI version in `model/Snapshot.kt`, `run.sh` and `run.ps1`. Bump the [plugin version](../plugins/gradle-to-ktc/plugin.json) when shipping skill or launcher changes so hosts refresh their caches. Update examples and write `docs/releases/vMAJOR.MINOR.PATCH.md`. Run `python3 tools/embed.py` and [the local checks](../CONTRIBUTING.md).
2. Push to `main` and wait for all [CI jobs](../.github/workflows/ci.yml) to pass. CI assembles the platform archives, JAR, skill, scripts, license and checksums into `release-bundle`. It tests the installers and runs a real Gradle migration on each platform.
3. Tag that exact commit with the matching version and push the tag. The [release workflow](../.github/workflows/release.yml) requires a successful main-branch CI run on that commit. It rechecks the bundle, attests it and publishes the tested files with the release notes. If the artifact expired, rerun CI for the commit first.
4. Download the release into an empty directory. Check `SHA256SUMS` and GitHub attestations, then try the published launchers with a new cache.
