#!/usr/bin/env python3
"""Reproduce a pinned public Gradle-to-KTC port in a new directory."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import tempfile

from compare import class_results, signature_results, test_results, turbine_platform, verification_cases
from overlays import apply

HERE = Path(__file__).resolve().parent
PROJECTS = json.loads((HERE / "projects.json").read_text())
APPLICATIONS = {"argo-workflows-mcp", "kodkod", "jansi-test", "repo.kotlin.link", "snowflake-mcp"}
KWASM = {"wasm-core": "core", "wasm-wasi": "wasi", "wasm-snapshot": "snapshot",
         "wasm-wat": "test-support-wat", "wasm-bindgen-ksp": "bindgen-ksp"}


def save(path, data):
    path.write_text(json.dumps(data, indent=2) + "\n")


def check_hash(path, sha256):
    if hashlib.sha256(path.read_bytes()).hexdigest() != sha256:
        raise ValueError(f"Unexpected SHA-256 for {path}")


def fetch(pin, source, archive):
    source.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=source.parent) as temp:
        if archive is None:
            archive = Path(temp, "source.tar.gz")
            with archive.open("wb") as stream:
                subprocess.run(["gh", "api", f"repos/{pin['repository']}/tarball/{pin['commit']}"],
                               stdout=stream, check=True)
        check_hash(archive, pin["archiveSha256"])
        with tarfile.open(archive, "r:gz") as tar:
            members = tar.getmembers()
            prefix = members[0].name.split("/")[0]
            if not prefix.endswith(pin["commit"][:7]) or any(
                not (m.isfile() or m.isdir()) or m.name.split("/")[0] != prefix for m in members
            ):
                raise ValueError("Unexpected GitHub archive layout")
            tar.extractall(temp, filter="data")
        root = Path(temp, prefix)
        wrapper = root / "gradle/wrapper"
        check_hash(wrapper / "gradle-wrapper.jar", pin["wrapperSha256"])
        props = wrapper / "gradle-wrapper.properties"
        checksum = "distributionSha256Sum=" + pin["distributionSha256"]
        if "distributionSha256Sum" not in props.read_text():
            # Kotlin Logging omitted this check in the pinned revision.
            with props.open("a") as out:
                out.write("\n" + checksum + "\n")
        if checksum not in props.read_text().splitlines():
            raise ValueError("Unexpected Gradle distribution checksum")
        root.rename(source)


class Trial:
    def __init__(self, work, name, binary):
        self.name = name
        self.pin = PROJECTS[name]
        self.source = work / "original" / name
        self.port = work / "converted" / name
        self.logs = work / "results" / name
        if any(p.exists() or p.is_symlink() for p in (self.source, self.port, self.logs)):
            raise FileExistsError(f"Use a new --work directory for {name}")
        self.logs.mkdir(parents=True)
        self.binary = (["java", "-jar"] if binary.suffix == ".jar" else []) + [binary]
        self.env = {k: os.environ[k] for k in (
            "PATH", "HOME", "USER", "LOGNAME", "TMPDIR", "LANG", "LC_ALL", "JAVA_HOME", "GRADLE_USER_HOME",
            "ANDROID_HOME", "ANDROID_SDK_ROOT", "CORRETTO_8_HOME", "CORRETTO_11_HOME", "CORRETTO_17_HOME",
            "CORRETTO_21_HOME",
        ) if k in os.environ}
        java = os.getenv(f"JAVA_{self.pin['jdk']}_HOME", self.env.get("JAVA_HOME"))
        if java:
            self.env.update(JAVA_HOME=java, PATH=java + "/bin" + os.pathsep + self.env["PATH"])
        self.env.update(TERM="dumb", PLAYWRIGHT_SKIP_BROWSER_GC="1",
                        GRADLE_OPTS="-Dorg.gradle.workers.max=3 -Dorg.gradle.daemon.idletimeout=60000")

    def run(self, label, args, cwd=None, *, report=False, review=False, **env):
        print(f"{self.name} · {label}", flush=True)
        with (self.logs / f"{label}.log").open("wb") as log:
            result = subprocess.run(args, cwd=cwd or self.source, env={**self.env, **env},
                                    stdout=subprocess.PIPE if report else log, stderr=log, timeout=2400)
        save(self.logs / f"{label}-status.json", {"command": list(map(str, args)), "exit": result.returncode})
        if result.returncode != 0 and not (review and result.returncode == 1):
            raise RuntimeError(f"{label} exited {result.returncode}. See {self.logs / (label + '.log')}")
        if report:
            data = json.loads(result.stdout)
            save(self.logs / f"{label}.json", data)
            return data
        return result.returncode

    def cli(self, verb, *options):
        args = [*self.binary, verb, self.source, "--json", *options]
        if verb != "inspect":
            args.extend(["--out", self.port])
        return self.run(verb, args, report=True, review=verb != "inspect")

    def convert(self, archive, raw):
        save(self.logs / "source.json", self.pin)
        fetch(self.pin, self.source, archive)
        snapshot = self.cli("inspect")
        if snapshot["gradleVersion"] != self.pin["gradle"]:
            raise ValueError("Unexpected Gradle version")
        self.port.parent.mkdir(exist_ok=True, parents=True)
        plan = self.cli("convert", "--from-snapshot", self.logs / "inspect.json")
        if not raw:
            apply(self.name, self.source, self.port)
        for file in self.source.iterdir():
            if file.is_file() and file.name.lower().startswith(("license", "notice", "copying")):
                shutil.copyfile(file, self.port / file.name)
        blocked = sorted({d["code"] for d in plan["diagnostics"] if d["severity"] == "blocking"})
        print(f"Generated {self.port}\nBlocking diagnostics before overlays {blocked}")

    def gradle(self, label, *tasks):
        self.run(label, [self.source / "gradlew", "--console=plain", "--no-configuration-cache",
                         "--max-workers=2", *tasks])

    def ktc(self, label, *args, review=False):
        return self.run(label, [self.port / "kotlin", *args], self.port, review=review)

    def test(self):
        if self.name in APPLICATIONS:
            self.cli("verify")
            if self.name == "jansi-test":
                self.gradle("jdk-matrix", ":app:jdk8", ":app:jdk11", ":app:jdk17", ":app:jdk21")
                self.run("matrix", [sys.executable, "matrix.py"], self.port)
            elif self.name == "repo.kotlin.link":
                self.gradle("install-gradle", "installDist")
                self.ktc("install", "task", ":repo.kotlin.link:installDist@application")
                for side, dist in (("gradle", self.source / "build/install/repo"),
                                   ("ktc", self.port / "build/tasks/_repo.kotlin.link_installDist@application/repo")):
                    self.run("smoke-" + side, ["java", "-cp", dist / "lib/*", HERE / "RepoSmoke.java"])
        elif self.name == "kwasm":
            tasks = [f":{suffix}:{'test' if suffix == 'bindgen-ksp' else 'jvmTest'}" for suffix in KWASM.values()]
            self.gradle("expanded-jvm", *tasks, ":core:jvmJar", "-Pkotlin.compiler.execution.strategy=in-process")
            for module in KWASM:
                self.ktc(module + "-test", "test", "-p", "jvm", "-m", module)
            self.ktc("cli-build", "build", "-p", "jvm", "-m", "wasm-cli")
        elif self.name == "turbine":
            self.gradle("gradle-jvm", "jvmTest", "jvmJar")
            self.ktc("jvm-test", "test", "-p", "jvm")
        elif self.name in ("kotlin-logging", "kotlinx.collections.immutable"):
            logging = self.name == "kotlin-logging"
            module = "kotlin-logging" if logging else "core"
            tasks = (["jvmTest", "logbackTest", "jvmJar"] if logging else
                     [":kotlinx-collections-immutable:jvmTest", ":kotlinx-collections-immutable:jvmJar"])
            self.gradle("gradle-jvm", *tasks)
            self.ktc("jpms", "task", f":{module}:modularJar@jpms")
            self.ktc("jvm-test", "test", "-p", "jvm", *([] if logging else ["-m", module]))
        elif self.name in ("kotlinpoet", "mockito-kotlin"):
            if self.name == "kotlinpoet":
                self.gradle("gradle-jvm", ":kotlinpoet:jvmTest", ":kotlinpoet:jvmJar",
                            ":interop:kotlin-metadata:test", ":interop:ksp:test", ":interop:ksp:test-processor:test")
            else:
                self.gradle("gradle-jvm", ":mockito-kotlin:test", ":tests:test", ":no-coroutine-tests:test")
            self.ktc("final-build", "build", "-p", "jvm")
            self.ktc("final-stock", "test", "-p", "jvm", review=True)
            self.run("isolated", [sys.executable, "retest.py"], self.port)

    def platforms(self):
        self.gradle("gradle-platforms", "macosArm64Test", "jsNodeTest", "wasmJsNodeTest")
        self.ktc("common-native", "test", "-p", "macosArm64")
        self.ktc("link-js", "task", ":turbine:linkJsTest")
        self.ktc("wasm-browser", "test", "-p", "wasmJs")
        mocha = self.source / "build/js/node_modules/mocha/bin/mocha.js"
        for platform, label in (("js", "js-mocha"), ("wasmJs", "wasm-mocha")):
            self.run(label, ["node", mocha, "--no-config", "--no-package", "--fail-zero", "--timeout", "5s",
                             "--reporter", "json", "--reporter-option", f"output={self.logs}/{label}.json",
                             "web-tests.mjs"], self.port, TURBINE_RUNTIME=platform)


def compare(name, source, port, logs, platforms=False):
    checks = {}

    def suite(module, directory="", task="jvmTest", independent=False):
        left = source / directory / "build/test-results" / task
        right = port / "build" / ("reports-independent" if independent else "reports") / module / "jvm"
        checks[module] = test_results(left, right)

    def jar(directory, task, pattern):
        left, = (source / directory / "build/libs").glob(pattern)
        right, = (port / "build/tasks" / task).glob("*.jar")
        checks["classNamesAndVersions"] = class_results(left, right)
        checks["javaSignatures"] = signature_results(left, right)

    if name in APPLICATIONS:
        result = json.loads((logs / "verify.json").read_text())
        checks["verification"] = dict(passed=result["verification"]["passed"],
                                      accepted=result["success"],
                                      blocking=sorted({d["code"] for d in result["verification"]["differences"]
                                                       if d["severity"] == "blocking"}))
        if name != "repo.kotlin.link":
            checks["jvm"] = verification_cases(result["verification"]["modules"])
        if name == "jansi-test":
            for jdk in ("jdk8", "jdk11", "jdk17", "jdk21"):
                checks[jdk] = test_results(source / "app/build/test-results" / jdk, port / "build/matrix" / jdk)
        elif name == "repo.kotlin.link":
            def probes(side):
                lines = (logs / f"smoke-{side}.log").read_text().splitlines()
                return [line for line in lines if line.startswith("PROBE ")]
            reference = probes("gradle")
            checks["loopback"] = dict(passed=len(reference) == 6 and reference == probes("ktc"), requests=reference)
    elif name == "kwasm":
        for directory in KWASM:
            suite(directory, directory, "test" if directory == "wasm-bindgen-ksp" else "jvmTest")
        path = "io/heapy/kwasm/ValidatedStackChecks.kt"
        a = source / "wasm-core/build/generated/validatedStackChecks/kotlin" / path
        b = port / "build/tasks/_wasm-core_generate@stack-checks" / path
        checks["generator"] = dict(passed=a.read_bytes() == b.read_bytes())
        jar("wasm-core", "_wasm-core_jarJvm", "core-jvm-*.jar")
    elif name == "turbine":
        suite("turbine")
        jar("", "_turbine_jarJvm", "*-jvm.jar")
        if platforms:
            for platform, log in (("macosArm64", "common-native.log"), ("js", "js-mocha.json"),
                                  ("wasmJs", "wasm-mocha.json"), ("wasmJsChromium", "wasm-browser.log")):
                checks[platform] = turbine_platform(platform, source / "build/test-results", logs / log)
    elif name == "kotlin-logging":
        suite(name)
        suite("logback-tests", task="logbackTest")
        jar("", "_kotlin-logging_modularJar@jpms", "*-jvm-*.jar")
    elif name == "kotlinx.collections.immutable":
        suite("core", "core")
        jar("core", "_core_modularJar@jpms", "*-jvm-*.jar")
    elif name == "kotlinpoet":
        suite(name, name, independent=True)
        suite("kotlin-metadata", "interop/kotlin-metadata", "test", True)
        suite("test-processor", "interop/ksp/test-processor", "test", True)
        jar(name, "_kotlinpoet_jarJvm", "kotlinpoet-jvm-*.jar")
        diagnostics = (logs / "final-build.log").read_text().splitlines()
        unexpected = [line for line in diagnostics if line.startswith("WARNING: ")
                      and not line.startswith("WARNING: Argument '-module-name' is passed multiple times:")]
        checks["compilerWarnings"] = dict(passed=not unexpected, unexpected=len(unexpected))
    elif name == "mockito-kotlin":
        for module in (name, "tests", "no-coroutine-tests"):
            suite(module, module, "test", True)
        jar(name, "_mockito-kotlin_jarJvm", "mockito-kotlin-*.jar")
    if name in ("kotlinpoet", "mockito-kotlin"):
        checks["stockRunner"] = dict(passed=json.loads((logs / "final-stock-status.json").read_text())["exit"] == 0)
    return checks


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("project", choices=sorted(PROJECTS))
    parser.add_argument("--binary", type=Path, required=True, help="Local converter executable or JAR")
    parser.add_argument("--work", type=Path, default=Path("build/port-replay"))
    parser.add_argument("--archive", type=Path, help="Reuse a matching GitHub tarball instead of downloading")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--raw", action="store_true", help="Skip the project-specific changes")
    mode.add_argument("--test", action="store_true", help="Run the project-specific checks")
    mode.add_argument("--platforms", action="store_true", help="Test Turbine on JVM, Apple Silicon, JS and WasmJS")
    args = parser.parse_args()
    if args.platforms and args.project != "turbine":
        parser.error("--platforms applies to turbine")
    trial = Trial(args.work.resolve(), args.project, args.binary.resolve(strict=True))
    trial.convert(args.archive, args.raw)
    if args.test or args.platforms:
        trial.test()
        if args.platforms:
            trial.platforms()
        checks = compare(args.project, trial.source, trial.port, trial.logs, args.platforms)
        save(trial.logs / "checks.json", checks)
        print(json.dumps(checks, indent=2))
        # A second runner cannot erase a stock test failure. Untranslated build
        # logic is reported separately from the result of these scoped checks.
        sys.exit(0 if checks and all(c.get("passed", c.get("matched")) for c in checks.values()) else 1)
