"""Small, reviewable edits for the pinned upstream builds. No changes to test bodies."""
from pathlib import Path
import re
import shutil


ROOT = Path(__file__).resolve().parent


def replace(path, before, after):
    source = path.read_text()
    if source.count(before) != 1:
        raise ValueError(f"Expected one occurrence of {before!r} in {path}")
    path.write_text(source.replace(before, after))


def jpms(source, port):
    shutil.copytree(ROOT / "overlays/jpms", port, dirs_exist_ok=True)
    project = port / "project.yaml"
    replace(project, "modules:\n", "modules:\n  - ktc-plugins/jpms\n")
    with project.open("a") as out:
        out.write("\nplugins:\n  - //ktc-plugins/jpms\n")
    if port.name == "kotlin-logging":
        resource = port / "resources@jvm/META-INF/LICENSE"
        resource.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source / "LICENSE", resource)
        config = "    moduleName: io.github.oshai.kotlinlogging\n    release: 17"
        module = port / "module.yaml"
    else:
        config = """    moduleName: kotlinx.collections.immutable
    release: 9
    multiRelease: true
    vendor: JetBrains"""
        module = port / "core/module.yaml"
    replace(module, "\nsettings:\n", f"\nplugins:\n  jpms:\n    enabled: true\n{config}\n\nsettings:\n")


def logging(port):
    module = port / "module.yaml"
    # Compile this descriptor separately with javac --patch-module after Kotlin compilation.
    (port / "jpms").mkdir()
    (port / "src@jvm/module-info.java").rename(port / "jpms/module-info.java")
    replace(module, '    apiVersion: "2.0"', '    version: 2.2.20\n    apiVersion: "2.0"')
    replace(module, "  - androidInstrumented: [android]\n", "")
    replace(module, "  - jvmLogback: [jvm]\n", "")
    # KTC provides kotlin-test for each supported target.
    text = re.sub(r"(?m)^test-dependencies(?:@(js|wasmJs|wasmWasi))?:\n"
                  r"(?:  - org.jetbrains.kotlin:kotlin-test-[^\n]+\n)+\n?", "", module.read_text())
    main, logback = text.split("\ntest-dependencies@jvmLogback:\n")
    module.write_text(main.rstrip() + "\n")
    # The upstream Logback suite deliberately runs without the Log4j provider.
    # Give it its own test classpath.
    (port / "project.yaml").write_text("modules:\n  - logback-tests\n")
    suite = port / "logback-tests"
    suite.mkdir()
    (port / "test@jvmLogback").rename(suite / "test")
    (suite / "module.yaml").write_text("""product: jvm/lib

settings:
  kotlin:
    version: 2.2.20
    languageVersion: "2.0"
    apiVersion: "2.0"
  jvm:
    release: 17

test-dependencies:
  - //
""" + logback.rstrip() + "\n")


def mockito(source, port):
    module = port / "mockito-kotlin/module.yaml"
    replace(module, "  kotlin:\n", """  kotlin:
    version: 2.2.20
    apiVersion: "2.1"
    languageVersion: "2.1"
""")
    # The project substitutes the local library into two Gradle included builds.
    for name in ("tests", "no-coroutine-tests"):
        suite = port / name
        shutil.copytree(source / name / "src", suite / "src")
        with (port / "project.yaml").open("a") as project:
            project.write(f"  - {name}\n")
        (suite / "module.yaml").write_text("""product: jvm/lib
layout: maven-like

settings:
  junit: junit-4
  kotlin:
    version: 2.2.20
    apiVersion: "2.1"
    languageVersion: "2.1"
  jvm:
    jdk:
      version: 17
    release: 11

dependencies:
  - //mockito-kotlin
  - org.jetbrains.kotlin:kotlin-stdlib:2.1.20

test-dependencies:
  - junit:junit:4.13.2
""" + ("""  - com.nhaarman:expect.kt:1.0.1
  - org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2
""" if name == "tests" else ""))


def apply(name, source, port):
    module = port / "module.yaml"
    if name in ("kotlinpoet", "mockito-kotlin"):
        shutil.copyfile(ROOT / "overlays/isolated/retest.py", port / "retest.py")
    if name == "kotlinpoet":
        # 2.5 makes the duplicate -module-name warning fatal under -Werror.
        # Scope the exception to the affected JVM compilation. The replay checks
        # compiler warnings separately and compares the JVM signatures.
        replace(port / "kotlinpoet/module.yaml", "settings@jvm:\n  kotlin:\n    explicitApi: strict",
                "settings@jvm:\n  kotlin:\n    allWarningsAsErrors: false\n    explicitApi: strict")
        replace(port / "kotlinpoet/module.yaml", '      - "-jvm-default=no-compatibility"',
                '      - "-jvm-default=no-compatibility"\n      - "-module-name=kotlinpoet-root:kotlinpoet"')
        replace(port / "interop/ksp/test-processor/module.yaml", "test-dependencies:\n",
                "test-dependencies:\n  - javax.inject:javax.inject:1: runtime-only\n")
    if name == "mockito-kotlin":
        shutil.copyfile(ROOT / "overlays/isolated/JUnit4Report.java", port / "JUnit4Report.java")
    if name == "jansi-test":
        shutil.copytree(ROOT / "overlays/jansi-test", port, dirs_exist_ok=True)
        replace(port / "app/module.yaml", "    release: 8\n",
                "    release: 8\n    test:\n      junitPlatformVersion: 1.13.4\n")
    elif name == "turbine":
        shutil.copytree(ROOT / "overlays/turbine", port, dirs_exist_ok=True)
        # Per-file JS output gives the test's CustomThrowable an anonymous class
        # name. The Gradle tests assert the name in the stack trace.
        replace(module, "\nrepositories:", """
test-settings@js:
  kotlin:
    freeCompilerArgs:
      - "-Xir-per-file=false"

repositories:""")
    elif name == "kotlinx.collections.immutable":
        # This specific Kotlin 2.3.0 compiler accepts an override even with -Werror.
        replace(port / "core/module.yaml", '      - "-jvm-default=disable"',
                '      - "-jvm-default=disable"\n      - "-module-name=kotlinx-collections-immutable"')
        (port / "core/jpms").mkdir()
        shutil.copyfile(source / "core/jvmMain/java9/module-info.java", port / "core/jpms/module-info.java")
        jpms(source, port)
    elif name == "kotlin-logging":
        logging(port)
        jpms(source, port)
    elif name == "mockito-kotlin":
        mockito(source, port)
    elif name == "kwasm":
        shutil.copytree(ROOT / "overlays/kwasm", port, dirs_exist_ok=True)
        replace(port / "project.yaml", "modules:\n", "modules:\n  - ktc-plugins/stack-checks\n")
        replace(port / "project.yaml", "plugins:\n", "plugins:\n  - //ktc-plugins/stack-checks\n")
        replace(port / "wasm-core/module.yaml", "\nsettings:\n", """
plugins:
  stack-checks:
    enabled: true
    validatedStackChecks: false

settings:
""")
    elif name == "argo-workflows-mcp":
        replace(module, "  - //argo-client\n", """  - //argo-client
  - org.jetbrains.kotlin:kotlin-reflect:2.5.0
  - org.jetbrains:annotations:26.1.0
  - org.jetbrains.kotlinx:kotlinx-datetime:0.8.0-0.6.x-compat
  - com.squareup.okio:okio:3.18.2: runtime-only
""")
    elif name == "snowflake-mcp":
        replace(port / "app/module.yaml", "    serialization: enabled\n",
                "    serialization:\n      enabled: true\n      version: 1.9.0\n")
