#!/usr/bin/env python3
"""Assemble tested release artifacts, or recheck a completed bundle for a given tag."""
import argparse
import hashlib
from pathlib import Path
import shutil
import tarfile
import zipfile

from package import NAME, NATIVE, ROOT, SKILL_FILES, TAG, TOOLS

PRODUCTS = sorted((*TOOLS, f"{NAME}.jar", f"{NAME}-skill.zip",
                   *(f"{NAME}-{platform}.tar.gz" for platform in NATIVE)))
FILES = {name + suffix for name in PRODUCTS for suffix in ("", ".sha256")}
SUMS = "SHA256SUMS"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def inventory(directory, complete=False):
    expected = FILES | ({SUMS} if complete else set())
    result = {}
    for path in directory.rglob("*"):
        require(not path.is_symlink(), f"Unexpected symlink {path}")
        if path.is_dir() and not complete:
            continue
        require(path.is_file() and path.name in expected, f"Unexpected entry {path}")
        require(path.name not in result, f"Duplicate artifact {path.name}")
        result[path.name] = path
    require(result.keys() == expected, f"Missing artifacts: {sorted(expected - result.keys())}")
    return result


def verify_artifacts(files):
    sums = []
    for name in PRODUCTS:
        file = files[name]
        require(file.stat().st_size > 0, f"Empty artifact {name}")
        line = f"{hashlib.sha256(file.read_bytes()).hexdigest()}  {name}\n".encode()
        require(files[name + ".sha256"].read_bytes() == line, f"Bad checksum for {name}")
        sums.append(line)
    for name in TOOLS:
        require(files[name].read_bytes() == (ROOT / name).read_bytes(), f"Unexpected contents of {name}")
    with zipfile.ZipFile(files[NAME + "-skill.zip"]) as skill:
        members = {f"{NAME}/{f}": ROOT / "skills" / NAME / f for f in SKILL_FILES}
        members.update({f"{NAME}/{f}": ROOT / f for f in ("LICENSE", "NOTICE")})
        require(sorted(skill.namelist()) == sorted(members), "Unexpected skill contents")
        for path, source in members.items():
            require(skill.read(path) == source.read_bytes(), f"Stale skill file {path}")
    with zipfile.ZipFile(files[NAME + ".jar"]) as jar:
        require(jar.testzip() is None and b"Main-Class: " in jar.read("META-INF/MANIFEST.MF"),
                "Invalid executable JAR")
    for platform in NATIVE:
        binary = NAME + (".exe" if platform == "windows-x64" else "")
        data = ["LICENSE", "NOTICE", "third-party/ktc-application/UPSTREAM"]
        with tarfile.open(files[f"{NAME}-{platform}.tar.gz"], "r:gz") as tar:
            require(sorted(tar.getnames()) == sorted([binary, *data]) and all(m.isfile() for m in tar),
                    f"Unexpected {platform} archive contents")
            require(tar.getmember(binary).mode == 0o755 and tar.getmember(binary).size > 0,
                    f"Missing {platform} executable")
            for path in data:
                require(tar.extractfile(path).read() == (ROOT / path).read_bytes(), f"Stale {platform} {path}")
    return b"".join(sums)


def assemble(source, tag, output=None):
    require(tag == TAG, f"Expected tag {TAG}, got {tag}")
    files = inventory(source, complete=output is None)
    manifest = verify_artifacts(files)
    if output is None:
        require(files[SUMS].read_bytes() == manifest, "Incorrect SHA256SUMS")
    else:
        output.mkdir(parents=True, exist_ok=False)
        for name, file in files.items():
            shutil.copyfile(file, output / name)
        (output / SUMS).write_bytes(manifest)
    print(f"Verified {len(PRODUCTS)} products for {tag}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("--out", type=Path, help="Omit to verify an assembled release")
    parser.add_argument("--tag", default=TAG)
    args = parser.parse_args()
    assemble(args.source, args.tag, args.out)
