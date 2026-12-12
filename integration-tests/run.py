#!/usr/bin/env python3
"""Exercise the CLI against real Gradle and Kotlin Toolchain builds."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parent
GRADLE = {
    "7.6.4": "bed1da33cca0f557ab13691c77f38bb67388119e4794d113e051039b80af9bb1",
    "8.14.5": "6f74b601422d6d6fc4e1f9a1ab6522f642c2fdcbc15ae33ebd30ba3d7198e854",
    "9.9.3": "4f2135b741f272acc88c168a52202a0a63fceee0cd61ee753da79694cd2b1e4b",
}
WRAPPER = "621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8"


def run(arguments, cwd, env, expect=0):
    print("+", *arguments, flush=True)
    p = subprocess.run(arguments, cwd=cwd, env=env, encoding="utf-8", errors="replace",
                       stdout=subprocess.PIPE, timeout=1800)
    if p.returncode != expect:
        raise RuntimeError(f"Expected exit {expect}, got {p.returncode}\n{p.stdout[-5000:]}")
    return p.stdout


def project(case, directory, version):
    fixture = case if case in ("kmp", "android", "kmp-android", "root-app", "diagnostics", "java") else "jvm"
    source = directory / ("greet" if case == "root-app" else "Gradle project")
    ignore = shutil.ignore_patterns("*.gradle.kts" if case in ("groovy", "java") else "*.gradle")
    shutil.copytree(ROOT / "fixtures" / fixture, source, ignore=ignore)
    if case in ("jvm", "groovy"):
        # Cross-project classpath resolution from a root task fails in parallel Gradle builds.
        with (source / "gradle.properties").open("a") as properties:
            properties.write("\norg.gradle.parallel=true\n")
    if case == "kmp":
        # A custom Gradle target name must still map to KTC's jvm platform.
        config = source / "build.gradle.kts"
        config.write_text(config.read_text().replace("jvm()", 'jvm("desktop")')
                          .replace("jvmTest.dependencies", 'getByName("desktopTest").dependencies'))
        for kind in ("Main", "Test"):
            (source / "src" / ("jvm" + kind)).rename(source / "src" / ("desktop" + kind))
    if case == "kmp-android":
        for folder in ("commonMain", "jvmMain", "jvmTest"):
            shutil.copytree(ROOT / "fixtures/kmp/src" / folder, source / "src" / folder)
    shutil.copytree(ROOT / "wrapper", source, dirs_exist_ok=True)
    wrapper = source / "gradle/wrapper/gradle-wrapper.jar"
    assert hashlib.sha256(wrapper.read_bytes()).hexdigest() == WRAPPER
    props = wrapper.with_suffix(".properties")
    props.write_text(props.read_text().replace("9.9.3", version).replace(GRADLE["9.9.3"], GRADLE[version]))
    if case == "repair":
        library = source / "libs/messages"
        shutil.copy(ROOT / "fixtures/repair/EnvironmentTest.kt", library / "src/test/kotlin")
        with (library / "build.gradle.kts").open("a") as script:
            script.write('\ntasks.test { environment("MESSAGE_LANGUAGE", "en") }\n')
    return source


def launch(source, target, env, offline, dist):
    # Launch only this checked-in sample. The general-purpose verifier never runs an application.
    if os.name == "nt":
        gradle, kotlin, suffix = "gradlew.bat", "kotlin.bat", ".bat"
    else:
        gradle, kotlin, suffix = "gradlew", "kotlin", ""
    run([source / gradle, *offline, ":app:installDist"], source, env)
    run([target / kotlin, "do", "installDist", "-m", "app"], target, env)
    name = dist["launchers"][0] + suffix
    original, = list((source / "app/build/install").glob("*/" + name))
    converted = target / "build/tasks/_app_installDist@application" / dist["directory"] / name
    outputs = [run([file], file.parent, env).strip() for file in (original, converted)]
    assert outputs == ["gradle → ktc"] * 2, outputs


def exercise(args, directory):
    case = args.case
    env = os.environ.copy()
    env.pop("MESSAGE_LANGUAGE", None)
    source = project(case, directory, args.gradle)
    originals = {p: p.read_bytes() for p in source.rglob("*") if p.is_file()}
    target = source if case == "root-app" else directory / "converted"
    offline = ["--offline"] if args.offline else []
    program = args.binary.resolve(strict=True)
    cli = ["java", "-jar", program] if program.suffix == ".jar" else [program]

    def invoke(verb, *extra, expect=0):
        dest = [] if verb == "inspect" or source == target else ["--out", target]
        return run([*cli, verb, source, *dest, *offline, "--json", *extra], directory, env, expect)
    def read(name):
        return json.loads((target / ".gradle-to-ktc" / f"{name}.json").read_text(encoding="utf-8"))

    capture = invoke("inspect")
    snapshot = json.loads(capture)
    assert snapshot["schema"] == 1 and snapshot["gradleVersion"] == args.gradle
    file = directory / "snapshot.json"
    file.write_text(capture, encoding="utf-8")
    if case == "diagnostics":
        assert "never-export-this" not in capture
        root = snapshot["projects"][0]
        assert root["jvm"]["testProperties"] == {"test.mode": "debug"}
        assert root["jvm"]["localTestProperties"] == ["test.binaries"]
        assert root["jvm"]["additionalTestTargets"] == ["otherRuntime"]
        assert str(source) not in capture
        assert "org.junit.jupiter:junit-jupiter:5.13.4" in {d.get("coordinate") for d in root["dependencies"]}
        assert not (source / "build/generated/api").exists()
        report = json.loads(invoke("convert", "--dry-run", "--from-snapshot", file, expect=1))
        blocked = {d["code"] for d in report["diagnostics"] if d["severity"] == "blocking"}
        assert {"REPOSITORY", "CUSTOM_CODE_GENERATION", "DEPENDENCY_SEMANTICS",
                "TEST_INPUT_PATH", "TEST_TARGETS"} <= blocked, report
        assert not target.exists()
        print(f"PASS {case} on Gradle {args.gradle}")
        return
    planned = json.loads(invoke("convert", "--dry-run", "--from-snapshot", file))
    assert not (target / ".gradle-to-ktc").exists()
    report = json.loads(invoke("convert", "--from-snapshot", file))
    assert report == planned == read("migration-report")
    if case == "repair":
        before = json.loads(invoke("verify", expect=1))
        assert not before["success"] and not before["verification"]["passed"]
        assert any(step["name"] == "KTC tests" and not step["success"] for step in before["verification"]["steps"])
        assert any(d["code"] == "TASK_ENVIRONMENT" for d in report["diagnostics"])
        # Perform the same targeted configuration edit that a user or the active agent would make.
        module = target / "libs/messages/module.yaml"
        text = module.read_text(encoding="utf-8")
        assert "MESSAGE_LANGUAGE" not in text
        setting = '  jvm:\n    test:\n      extraEnvironment:\n        MESSAGE_LANGUAGE: "en"\n'
        if "\nsettings:\n" in text:
            assert "\n  jvm:\n" not in text
            text = text.replace("\nsettings:\n", "\nsettings:\n" + setting, 1)
        else:
            text += "\nsettings:\n" + setting
        module.write_text(text, encoding="utf-8")
    result = json.loads(invoke("verify"))
    assert set(result) == {"output", "verification", "success", "diagnostics"}
    assert result == read("result") and result["success"]
    verified = result["verification"]
    assert verified["passed"] and all(step["success"] for step in verified["steps"])
    modules = {item["module"]: item for item in verified["modules"]}
    if case == "java":
        assert set(modules) == {":api", ":utils"}
        assert "//utils: exported" in (target / "api/module.yaml").read_text()
        assert modules[":api"]["ktc"]["jar"]["api"]["example/Api.class"]
        assert modules[":utils"]["ktc"]["jar"]["api"]["example/Util.class"]
    elif case == "root-app":
        assert set(modules) == {":"}
        assert len(modules[":"]["ktc"]["tests"]) == 1
        assert modules[":"]["ktc"]["jar"]["classes"]["example/English.class"] == 61
        assert not read("migration-report")["copies"]
        wrapper = "kotlin.bat" if os.name == "nt" else "kotlin"
        script = "greet.bat" if os.name == "nt" else "greet"
        run([target / wrapper, "do", "installDist", "-m", "greet"], target, env)
        installed = target / "build/tasks/_greet_installDist@application/greet/bin" / script
        assert run([installed, "KTC"], target, env).strip() == "Hello, KTC"
    elif case == "kmp-android":
        assert set(modules) == {":"}
        assert len(modules[":"]["ktc"]["tests"]) == 2
        assert "example/AndroidKt.class" in modules[":"]["ktc"]["aar"]["classes"]
    elif case in ("kmp", "android"):
        assert set(modules) == {":"}
        assert len(modules[":"]["ktc"]["tests"]) == 1
        if case == "kmp":
            evidence = modules[":"]
            assert "allWarningsAsErrors: true" in (target / "module.yaml").read_text()
            assert evidence["gradle"]["klibs"] == evidence["ktc"]["klibs"]
            assert evidence["ktc"]["klibs"]["linuxX64"]["packageMetadata"]["package_example"]
            assert list((target / "src@linuxX64").glob("*.kt"))
            assert list((target / "src@jvm").glob("*.kt"))
        else:
            apk = modules[":"]["ktc"]["apk"]
            assert apk["applicationId"] == "example.play" and apk["versionCode"] == "3"
            assert apk["minSdk"] == "24" and apk["targetSdk"] == "36" and apk["dexFiles"] > 0
            assert "string/app_name" in apk["resources"]
            assert "assets/messages/help.txt" in apk["packagedFiles"]
            assert "res/raw/example.txt" in apk["packagedFiles"]
            assert modules[":"]["ktc"]["dependencies"]["runtimeClasspath"]
            assert (target / "src/AndroidManifest.xml").exists()
            assert (target / "res/values/strings.xml").exists()
    else:
        assert set(modules) == {":app", ":core"}
        assert len(modules[":core"]["ktc"]["tests"]) == (2 if case == "repair" else 1)
        assert "greeting.txt" in modules[":core"]["ktc"]["jar"]["resources"]
        assert "$libs.serialization.json: exported" in (target / "libs/messages/module.yaml").read_text()
        app = modules[":app"]
        dist = app["ktc"]["distribution"]
        assert dist == app["gradle"]["distribution"] and dist["projects"] == [":app", ":core"]
        if case == "groovy":
            assert dist["launchers"][0] == "bin/greeter"
            assert dist["defaultJvmArgs"] == ["-Dsample.message=hello world"]
        launch(source, target, env, offline, dist)
    # Repeating conversion is idempotent on untouched files and refuses to replace edits.
    files = read("migration-report")["files"]
    generated = {p: (target / p).read_bytes() for p in files}
    invoke("convert", expect=2 if case == "repair" else 0)
    assert all((target / p).read_bytes() == b for p, b in generated.items())
    module = target / next(p for p in files if p.endswith("module.yaml") and not p.startswith("ktc-plugins/"))
    initial = module.read_bytes()
    edited = initial + b"\n# edited by user\n"
    module.write_bytes(edited)
    try:
        invoke("convert", expect=2)
        assert module.read_bytes() == edited
    finally:
        module.write_bytes(initial)
    assert all(p.read_bytes() == b for p, b in originals.items())
    print(f"PASS {case} on Gradle {args.gradle}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--binary", type=Path, required=True, help="Native executable or JVM executable JAR")
    parser.add_argument("--case", choices=["jvm", "groovy", "java", "root-app", "kmp", "android", "kmp-android",
                                          "diagnostics", "repair"], default="jvm")
    parser.add_argument("--gradle", choices=GRADLE, default="9.9.3")
    parser.add_argument("--offline", action="store_true", help="Gradle offline mode")
    parser.add_argument("--work", type=Path, help="Retain fixtures in a new directory")
    args = parser.parse_args()
    if args.work:
        args.work.mkdir(parents=True)
        exercise(args, args.work.resolve())
    else:
        with tempfile.TemporaryDirectory(prefix="gradle-to-ktc-test-") as directory:
            exercise(args, Path(directory).resolve())


if __name__ == "__main__":
    main()
