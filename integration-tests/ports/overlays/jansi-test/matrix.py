#!/usr/bin/env python3
"""Run the KTC-compiled Jansi suite on each of the four upstream Amazon Corretto runtimes."""
import json
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parent


def runtime(version):
    override = os.getenv(f"CORRETTO_{version}_HOME")
    cache = Path(os.getenv("GRADLE_USER_HOME", Path.home() / ".gradle")) / "jdks"
    choices = ([Path(override) / "bin/java"] if override else
               sorted(cache.glob(f"amazon_com_inc_-{version}-*/**/bin/java")))
    for java in choices:
        if not java.is_file() or java.parent.parent.name == "jre":
            continue
        props = subprocess.check_output([java, "-XshowSettings:properties", "-version"],
                                        text=True, stderr=subprocess.STDOUT)
        vendor = re.search(r"java.vendor = (.+)", props)
        major = re.search(r"java.specification.version = (?:1\.)?(\d+)", props)
        if vendor and major and "Amazon" in vendor.group(1) and int(major.group(1)) == version:
            return java, re.search(r"java.version = (.+)", props).group(1)
    raise SystemExit(f"Set CORRETTO_{version}_HOME to the Amazon JDK {version} directory")


if __name__ == "__main__":
    subprocess.run([ROOT / "kotlin", "test", "-p", "jvm"], cwd=ROOT, check=True)
    report = ET.parse(ROOT / "build/reports/app/jvm/TEST-junit-jupiter.xml")
    cp = report.find(".//property[@name='java.class.path']").get("value").split(os.pathsep)
    jars = [p for p in cp if Path(p).parent.name != "amper-junit-listeners"]
    roots = [p for p in jars if Path(p).parent.name == "appjvmTest" and Path(p).is_dir()]
    if not roots or not any(p.endswith("junit-platform-console-standalone-1.13.4.jar") for p in jars):
        raise SystemExit("Missing test classes or the JDK 8 compatible JUnit Console")
    versions = {}
    for target in (8, 11, 17, 21):
        java, versions[target] = runtime(target)
        out = ROOT / f"build/matrix/jdk{target}"
        print(f"Testing KTC output on Amazon Corretto {versions[target]}", flush=True)
        subprocess.run([java, "-ea", "-cp", os.pathsep.join(jars),
                        "org.junit.platform.console.ConsoleLauncher", "execute", "--details=summary",
                        "--disable-banner", "--fail-if-no-tests", f"--reports-dir={out}",
                        *[f"--scan-class-path={root}" for root in roots]], cwd=ROOT / "app", check=True)
    (ROOT / "build/matrix/versions.json").write_text(json.dumps(versions, indent=2) + "\n")
