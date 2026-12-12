#!/usr/bin/env python3
"""Exercise the platform installers and both skill and standalone launchers in a private cache."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
from package import NAME, NATIVE, TAG, TOOLS, VERSION, native, tools


def replay(root, command, execute, source_name="Sample.kt"):
    """Check argument forwarding and the documented example without a Gradle wrapper."""
    guide = (ROOT / "docs/architecture.md").read_text(encoding="utf-8")
    example = guide.split("```json\n", 1)[1].split("\n```", 1)[0]
    root.mkdir()
    snapshot = root / "model.json"
    snapshot.write_text(example, encoding="utf-8")
    source = root / "Gradle project"
    target = root / "KTC project"
    file = Path("src/main/kotlin") / source_name
    (source / file).parent.mkdir(parents=True)
    (source / file).write_bytes(b"package example\nclass Sample\n")
    convert = [*command, "convert", source, "--from-snapshot", snapshot, "--out", target, "--json"]
    plan = json.loads(execute([*convert, "--dry-run"]))
    assert not target.exists()
    assert json.loads(execute(convert)) == plan
    assert plan["modules"][0]["product"] == "jvm/lib"
    assert file.as_posix() in {copy["from"] for copy in plan["copies"]}
    assert (target / file).read_bytes() == (source / file).read_bytes()
    assert "com.squareup.okio:okio:3.18.2" in (target / "module.yaml").read_text(encoding="utf-8")
    assert (target / "kotlin.bat").is_file() and os.access(target / "kotlin", os.X_OK)
    execute([*command, "unknown-command"], code=2)


def windows_handles(root, installed, env):
    """Only redirected input and logs should reach the Gradle process."""
    import msvcrt
    project = root / "handle check"
    project.mkdir()
    # Give the converter an inheritable handle that its wrapper must not receive.
    # Compare paths since Windows may recycle the same handle number in the child.
    sentinel = root / "caller-only.txt"
    sentinel.touch()
    (project / "check.py").write_text(
        "import ctypes, sys\n"
        "from pathlib import Path\n"
        "buf = ctypes.create_unicode_buffer(32768)\n"
        "handle = ctypes.c_void_p(int(sys.argv[1]))\n"
        "ctypes.windll.kernel32.GetFinalPathNameByHandleW(handle, buf, len(buf), 0)\n"
        "Path('observed.txt').write_text(buf.value, encoding='utf-8')\n", encoding="utf-8")
    with sentinel.open("rb") as stream:
        handle = msvcrt.get_osfhandle(stream.fileno())
        os.set_handle_inheritable(handle, True)
        startup = subprocess.STARTUPINFO()
        startup.lpAttributeList = {"handle_list": [handle]}
        (project / "gradlew.bat").write_text(
            f'@echo off\n"{sys.executable}" check.py {handle}\nexit /b 83\n', encoding="utf-8")
        probe = subprocess.run([installed, "inspect", project], env=env, cwd=root, startupinfo=startup,
                               timeout=30, capture_output=True)
    assert probe.returncode == 2 and b"Gradle exited 83" in probe.stderr, probe
    observed = (project / "observed.txt").read_text(encoding="utf-8")
    assert not observed.lower().endswith(sentinel.name), "A caller handle leaked to the wrapper"
    print("PASS Windows child handle isolation")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("platform", choices=NATIVE)
    parser.add_argument("--assets", type=Path, help="Test this exact release bundle instead of packaging locally")
    parser.add_argument("--export", type=Path, help="Keep a copy of the installed binary for a live fixture")
    args = parser.parse_args()
    windows = args.platform == "windows-x64"
    product = NAME + (".exe" if windows else "")
    filename = f"{NAME}-{args.platform}.tar.gz"
    with tempfile.TemporaryDirectory(prefix="release test ") as temp:
        root = Path(temp).resolve()
        directory = root / "releases" / TAG
        directory.mkdir(parents=True)
        if args.assets:
            for name in (*TOOLS, f"{NAME}-skill.zip", filename):
                for suffix in ("", ".sha256"):
                    shutil.copyfile(args.assets / (name + suffix), directory / (name + suffix))
        else:
            native(directory, args.platform, ROOT / "build/tasks" / NATIVE[args.platform])
            tools(directory)
        for sha in directory.glob("*.sha256"):
            expected, file = sha.read_text().split()
            assert sha.name == file + ".sha256"
            assert hashlib.sha256((directory / file).read_bytes()).hexdigest() == expected
        extension = ".ps1" if windows else ".sh"
        shell = ["powershell.exe", "-NoProfile", "-NonInteractive", "-File"] if windows else ["sh"]
        with zipfile.ZipFile(directory / f"{NAME}-skill.zip") as skill:
            assert f"{NAME}/SKILL.md" in skill.namelist()
            assert (skill.getinfo(f"{NAME}/scripts/run.sh").external_attr >> 16) & 0o111 == 0o111
            for script in ("run.sh", "run.ps1"):
                assert skill.read(f"{NAME}/scripts/{script}") == (directory / script).read_bytes()
            launcher_entry = f"{NAME}/scripts/run{extension}"
            skill_launcher = [*shell, skill.extract(launcher_entry, root / "skills")]
        installer = [*shell, directory / ("install" + extension)]
        launcher = [*shell, directory / ("run" + extension)]
        installed = root / "installed" / product
        env = {k: v for k, v in os.environ.items() if not k.startswith("GRADLE_TO_KTC_")}
        env.update(XDG_CACHE_HOME=str(root / "cache"), GRADLE_TO_KTC_INSTALL_DIR=str(installed.parent),
                   GRADLE_TO_KTC_DOWNLOAD_ROOT=(root / "releases").as_uri())

        def execute(command, *, code=0, **extra):
            result = subprocess.run(command, env={**env, **extra}, cwd=root, stdout=subprocess.PIPE,
                                    stderr=subprocess.STDOUT, encoding="utf-8", errors="replace", timeout=90)
            assert result.returncode == code, (command, result.returncode, result.stdout)
            return result.stdout.strip()

        asset = directory / filename
        saved = asset.read_bytes()
        asset.write_bytes(saved + b"injected bytes")
        assert "checksum mismatch" in execute(installer, code=1).lower()
        assert not installed.exists()
        asset.write_bytes(saved)
        execute(installer, code=1, GRADLE_TO_KTC_VERSION="../somewhere")
        execute(installer, code=1, GRADLE_TO_KTC_DOWNLOAD_ROOT="http://example.invalid")
        execute(installer, code=1, GRADLE_TO_KTC_SHA256="0" * 64)
        execute(installer)
        assert execute([installed, "--version"]) == VERSION
        replay(root / "installed binary", [installed], execute)
        if args.assets:
            jar = args.assets.resolve() / f"{NAME}.jar"
            replay(root / "JVM encoding", ["java", "-Dfile.encoding=US-ASCII", "-jar", jar], execute,
                   source_name="Grüße.kt")
        assert execute([*skill_launcher, "--version"], XDG_CACHE_HOME=str(root / "skill cache")) == VERSION
        replay(root / "agent skill", skill_launcher, execute)
        assert execute([*launcher, "--version"]) == VERSION
        cached, = list((root / "cache" / NAME / TAG / args.platform).glob("*/" + product))
        cached.write_bytes(b"damaged")
        assert execute([*launcher, "--version"]) == VERSION
        assert cached.read_bytes() == installed.read_bytes()
        if windows:
            assert execute(["pwsh", "-NoProfile", "-File", launcher[-1], "--version"]) == VERSION
            windows_handles(root, installed, env)
        if args.export:
            args.export.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy(installed, args.export)
        # A second mirror must be checked independently, even at the same version.
        mirror = root / "mirror"
        shutil.copytree(directory, mirror / TAG)
        (mirror / TAG / filename).write_bytes(b"wrong asset")
        assert "checksum mismatch" in execute(installer, code=1, GRADLE_TO_KTC_DOWNLOAD_ROOT=mirror.as_uri()).lower()
        assert installed.read_bytes() == cached.read_bytes()
        # A matching pin is sufficient without a sidecar, and a warm cache works completely offline.
        (directory / (filename + ".sha256")).unlink()
        assert execute([*launcher, "--version"], GRADLE_TO_KTC_SHA256=hashlib.sha256(saved).hexdigest()) == VERSION
        directory.rename(root / "offline")
        assert "Gradle to Kotlin Toolchain" in execute([*skill_launcher, "--help"])
        print("PASS release checks", args.platform)


if __name__ == "__main__":
    main()
