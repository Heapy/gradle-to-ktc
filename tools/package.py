#!/usr/bin/env python3
"""Package a release payload and adjacent checksums. No credentials or publishing."""
import argparse
import gzip
import hashlib
from pathlib import Path
import re
import shutil
import tarfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
NAME = "gradle-to-ktc"
PLUGIN = ROOT / "plugins" / NAME
SKILL = PLUGIN / "skills" / NAME
NATIVE = {
    "macos-arm64": "_macos_linkMacosArm64Release/macos.kexe",
    "linux-x64": "_linux_linkLinuxX64Release/linux.kexe",
    "linux-arm64": "_linux_linkLinuxArm64Release/linux.kexe",
    "windows-x64": "_windows_linkMingwX64Release/windows.exe",
}
JVM = "_jvm_executableJarJvm/jvm-jvm-executable.jar"
SOURCE = (ROOT / "core/src/io/heapy/gradletoktc/model/Snapshot.kt").read_text(encoding="utf-8")
VERSION = re.search(r'const val VERSION = "([0-9]+\.[0-9]+\.[0-9]+)"', SOURCE)[1]
TAG = "v" + VERSION
TOOLS = ("run.sh", "run.ps1", "install.sh", "install.ps1", "LICENSE", "NOTICE")
SKILL_FILES = ("SKILL.md", "agents/openai.yaml", "commands/gradle-to-ktc.md",
               "extension.json", "scripts/run.sh", "scripts/run.ps1")


def checksum(file):
    digest = hashlib.sha256(file.read_bytes()).hexdigest()
    file.with_name(file.name + ".sha256").write_bytes(f"{digest}  {file.name}\n".encode())
    print(digest, file)


def native(out, platform, binary):
    product = NAME + (".exe" if platform == "windows-x64" else "")
    target = out / f"{NAME}-{platform}.tar.gz"
    files = [(binary, product), (ROOT / "LICENSE", "LICENSE"), (ROOT / "NOTICE", "NOTICE"),
             (ROOT / "third-party/ktc-application/UPSTREAM", "third-party/ktc-application/UPSTREAM")]
    with target.open("wb") as stream, gzip.GzipFile(filename="", fileobj=stream, mode="wb", mtime=0) as compressed:
        with tarfile.open(fileobj=compressed, mode="w", format=tarfile.USTAR_FORMAT) as tar:
            for source, name in files:
                info = tarfile.TarInfo(name)
                info.size = source.stat().st_size
                info.mode = 0o755 if name == product else 0o644
                with source.open("rb") as file:
                    tar.addfile(info, file)
    checksum(target)


def tools(out):
    for name in TOOLS:
        source = ROOT / name
        if name.endswith((".sh", ".ps1")) and VERSION not in source.read_text():
            raise SystemExit(f"Update {name} to {VERSION}")
        target = shutil.copyfile(source, out / name)
        if target.suffix == ".sh":
            target.chmod(0o755)
        checksum(target)
    package = out / f"{NAME}-skill.zip"
    members = [(SKILL / file, file) for file in SKILL_FILES]
    members.extend((ROOT / file, file) for file in ("LICENSE", "NOTICE"))
    with zipfile.ZipFile(package, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for file, relative in members:
            info = zipfile.ZipInfo(NAME + "/" + relative)
            info.create_system = 3
            info.external_attr = (0o100755 if relative.endswith(".sh") else 0o100644) << 16
            archive.writestr(info, file.read_bytes(), compress_type=zipfile.ZIP_DEFLATED)
    checksum(package)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("platform", choices=[*NATIVE, "jvm", "tools"])
    parser.add_argument("--out", type=Path, default=ROOT / "build/releases" / TAG)
    parser.add_argument("--tag", default=TAG)
    parser.add_argument("--binary", type=Path, help="Override the Kotlin Toolchain release path")
    args = parser.parse_args()
    if args.tag != TAG:
        raise SystemExit(f"Expected tag {TAG}, got {args.tag}")
    args.out.mkdir(parents=True, exist_ok=True)
    if args.platform == "tools":
        tools(args.out)
    else:
        binary = args.binary or ROOT / "build/tasks" / NATIVE.get(args.platform, JVM)
        if not binary.is_file() or binary.stat().st_size == 0:
            raise SystemExit(f"Build the {args.platform} product first. Missing {binary}")
        if args.platform == "jvm":
            checksum(shutil.copyfile(binary, args.out / (NAME + ".jar")))
        else:
            native(args.out, args.platform, binary)


if __name__ == "__main__":
    main()
