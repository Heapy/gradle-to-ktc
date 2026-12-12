#!/usr/bin/env python3
"""Recheck the compiled KTC tests with the project's runtime. Keep the stock reports."""
from pathlib import Path
import os
import subprocess
import sys
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parent


def retest(report):
    module = report.parents[1].name
    suite = ET.parse(report)
    props = {p.get("name"): p.get("value") for p in suite.iter("property")}
    cwd = Path(props["user.dir"]).resolve()
    if not cwd.is_relative_to(ROOT):
        raise ValueError(f"Stale KTC report from {cwd}. Run ./kotlin test -p jvm first.")
    cp = [Path(p) for p in props["java.class.path"].split(os.pathsep)]
    out = ROOT / "build/reports-independent" / module / "jvm"
    out.mkdir(parents=True, exist_ok=True)
    java = ["java", "-ea", "-Dfile.encoding=UTF-8", "-cp"]
    runner = ROOT / "JUnit4Report.java"
    if runner.exists():
        # JUnit Console bundles OpenTest4J. Its presence changes Mockito's exception
        # type. Use the actual JUnit 4 dependency from each module's KTC runtime.
        cp = [p for p in cp if "junit-platform-console-standalone" not in p.name
              and p.parent.name != "amper-junit-listeners"]
        if not any(p.name == "junit-4.13.2.jar" for p in cp):
            raise ValueError("Missing JUnit 4 dependency")
        classes = sorted({t.attrib["classname"] for t in suite.iter("testcase")})
        args = [runner, out / "TEST-junit4.xml", *classes]
    else:
        # Preserve the same JUnit console and listeners. Remove only the shadow
        # Kotlin stdlib bundled with the KTC 0.15.0 listeners.
        old = [p for p in cp if p.parent.name == "amper-junit-listeners" and p.name == "kotlin-stdlib-2.4.21.jar"]
        if len(old) != 1 or not any(p.name == "kotlin-stdlib-2.5.0.jar" for p in cp):
            raise ValueError("The expected duplicate Kotlin runtime was not present")
        cp.remove(old[0])
        roots = [p for p in cp if p.is_dir() and p.parent.name == module + "jvmTest"]
        if not roots:
            raise ValueError("Missing compiled KTC tests")
        args = ["org.junit.platform.console.ConsoleLauncher", "execute", "--disable-banner",
                f"--reports-dir={out}", *[f"--scan-class-path={p}" for p in roots],
                "--details=summary", "--fail-if-no-tests"]
    print(f"Running {module} in {cwd}", flush=True)
    return subprocess.run([*java, os.pathsep.join(map(str, cp)), *args], cwd=cwd).returncode


if __name__ == "__main__":
    reports = sorted((ROOT / "build/reports").glob("*/jvm/TEST-junit-vintage.xml"))
    if not reports:
        sys.exit("Run ./kotlin test -p jvm first. The KTC test reports supply the classpaths.")
    results = [retest(p) for p in reports if ET.parse(p).find(".//testcase") is not None]
    sys.exit(0 if results and all(rc == 0 for rc in results) else 1)
