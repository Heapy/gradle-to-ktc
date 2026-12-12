"""Compare scoped JVM runs when building every Gradle/KTC target is impractical."""
import argparse
from collections import Counter
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import xml.etree.ElementTree as ET
import zipfile


def cases(directory, gradle=False):
    results = Counter()
    for path in sorted(directory.glob("TEST-*.xml")):
        suite = ET.parse(path).getroot()
        tests = list(suite.iter("testcase"))
        if "tests" in suite.attrib and len(tests) != int(suite.attrib["tests"]):
            raise ValueError(f"Incomplete JUnit report {path}")
        for case in tests:
            name = case.attrib["name"]
            if gradle:
                # Kotlin Multiplatform appends the target name to each method.
                name = name.removesuffix("[jvm]")
            else:
                # Gradle reports the actual Jupiter invocation label. ConsoleLauncher
                # uses "method(Type)[n]" as the XML name but also records that label.
                output = case.findtext("system-out") or ""
                if "[test-template-invocation:" in output or "[dynamic-test:" in output:
                    label = re.search(r"(?m)^display-name: (.+)", output)
                    if label:
                        name = label.group(1).rsplit(" > ", 1)[-1]
            if case.attrib["classname"] == "com.squareup.kotlinpoet.TaggableTest":
                # Only the object identity in the builder's default toString varies.
                name = re.sub(r"(\$Builder)@[0-9a-f]+(?=\]$)", r"\1", name)
            status = next((tag for tag in ("error", "failure", "skipped") if case.find(tag) is not None), "passed")
            results[case.attrib["classname"], name, status] += 1
    if not results:
        raise ValueError(f"No test cases found under {directory}")
    return results


def summarize(results):
    counts = Counter()
    digest = hashlib.sha256()
    for (cls, method, outcome), n in sorted(results.items()):
        counts[outcome] += n
        digest.update((json.dumps([cls, method, outcome, n]) + "\n").encode())
    return dict(total=sum(counts.values()), outcomes=counts, identitiesSha256=digest.hexdigest())


def difference(a, b):
    return dict(count=sum((a - b).values()), examples=list((a - b).items())[:8])


def compare_cases(left, right):
    passed = left == right and all(outcome in ("passed", "skipped") for _, _, outcome in left)
    return dict(matched=left == right, passed=passed and any(tag == "passed" for _, _, tag in left),
                gradle=summarize(left), ktc=summarize(right),
                onlyGradle=difference(left, right), onlyKtc=difference(right, left))


def test_results(original, port):
    return compare_cases(cases(original, gradle=True), cases(port))


def verification_cases(modules):
    """Preserve both the module and the occurrence count in the CLI's observed tests."""
    def side(key):
        events = Counter()
        for module in modules:
            for test in module[key]["tests"]:
                cls, method = test["name"].split("#", 1)
                status = {"SUCCESS": "passed", "SKIPPED": "skipped", "FAILURE": "failure"}[test["status"]]
                events[(module["module"] + "/" + cls, method, status)] += 1
        return events
    return compare_cases(side("gradle"), side("ktc"))


def turbine_platform(platform, gradle, result):
    browser = platform == "wasmJsChromium"
    if browser:
        # Upstream runs the same WasmJS sources on Node. KTC's own task uses Chromium.
        platform = "wasmJs"
    task = {"macosArm64": "macosArm64Test", "js": "jsNodeTest", "wasmJs": "wasmJsNodeTest"}[platform]
    suffix = f"[{platform}]" if platform == "macosArm64" else f"[{platform}, node]"
    left = Counter()
    right = Counter()
    for (cls, name, status), n in cases(gradle / task).items():
        left[cls.removeprefix(task + "."), name.removesuffix(suffix), status] += n
    if platform == "macosArm64" or browser:
        # KTC emits events on stdout. The browser reports the package separately.
        suite = None
        for line in result.read_text().splitlines():
            action, _, label = line.partition(" ")
            if browser and action == "Started" and re.fullmatch(r"[A-Z]\w*Test", label):
                suite = "app.cash.turbine." + label
            elif action == "Started" and label.startswith("app.cash.turbine."):
                suite = label
            elif action == "Completed" and suite in (label, "app.cash.turbine." + label):
                suite = None
            elif action in ("Passed", "Failed", "Skipped") and suite:
                right[suite, label, action.lower()] += 1
    else:
        mocha = json.loads(result.read_text())
        for group, status in (("passes", "passed"), ("failures", "failure"), ("pending", "skipped")):
            for case in mocha[group]:
                method = case["title"]
                suite = case["fullTitle"].removesuffix(" " + method).replace(" ", ".")
                right[suite, method, status] += 1
        if sum(right.values()) != mocha["stats"]["tests"]:
            raise ValueError(f"Incomplete Mocha report {result}")
    return compare_cases(left, right)


def classes(jar):
    versions = Counter()
    with zipfile.ZipFile(jar) as contents:
        for entry in contents.infolist():
            if entry.filename.endswith(".class"):
                with contents.open(entry) as stream:
                    magic, _, major = struct.unpack(">IHH", stream.read(8))
                if magic != 0xCAFEBABE:
                    raise ValueError(f"Bad class file in {jar} at {entry.filename}")
                versions[entry.filename, major] += 1
    if not versions:
        raise ValueError(f"No classes in {jar}")
    return versions


def class_results(original, port):
    left, right = classes(original), classes(port)
    return dict(matched=left == right, gradle=sum(left.values()), ktc=sum(right.values()),
                onlyGradle=difference(left, right), onlyKtc=difference(right, left))


def signatures(jar):
    """Compare visible Java declarations and descriptors without loading project classes."""
    names = [name[:-6].replace("/", ".") for name, _ in classes(jar)
             if not name.startswith("META-INF/") and name != "module-info.class"]
    if not names or any(n.startswith(("-", "@")) for n in names):
        raise ValueError(f"Unexpected class names in {jar}")
    java = os.getenv("JAVA_17_HOME") or os.getenv("JAVA_HOME")
    javap = Path(java) / "bin/javap" if java else "javap"
    result = {}
    for start in range(0, len(names), 100):
        batch = names[start:start + 100]
        text = subprocess.check_output([javap, "-protected", "-s", "-constants", "-classpath", jar, *batch],
                                       text=True, timeout=120)
        # javap emits one unindented declaration per class, with indented members.
        blocks = re.findall(r"(?ms)^(\S[^\n]* \{)\n(.*?)^\}", text)
        if len(blocks) != len(batch):
            raise ValueError(f"Incomplete javap output for {jar}")
        for name, (decl, body) in zip(batch, blocks):
            if decl.startswith(("public ", "protected ")):
                members = [line.strip() for line in body.splitlines() if line.strip()]
                result[name] = [decl, *sorted(members)]
    if not result:
        raise ValueError(f"No public classes in {jar}")
    return result


def signature_results(original, port):
    left, right = signatures(original), signatures(port)
    changed = sorted(name for name in set(left) | set(right) if left.get(name) != right.get(name))
    return dict(matched=not changed, gradle=len(left), ktc=len(right), changed=len(changed), examples=changed[:8])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("gradle_reports", type=Path)
    parser.add_argument("ktc_reports", type=Path)
    parser.add_argument("--jars", type=Path, nargs=2, metavar=("GRADLE", "KTC"))
    args = parser.parse_args()
    result = {"tests": test_results(args.gradle_reports, args.ktc_reports)}
    if args.jars:
        result["classNamesAndVersions"] = class_results(*args.jars)
        result["javaSignatures"] = signature_results(*args.jars)
    print(json.dumps(result, indent=2))
    raise SystemExit(0 if result["tests"]["passed"] and all(r["matched"] for r in result.values()) else 1)
