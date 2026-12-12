"""Local regression tests for the evidence used by the public project trials."""
from collections import Counter
import hashlib
import io
import json
from pathlib import Path
import shutil
import struct
import subprocess
import tarfile
import tempfile
import unittest
import zipfile

import compare
import run


class ReplayTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.work = Path(work.name)

    def test_pins(self):
        for name, pin in run.PROJECTS.items():
            self.assertEqual(name, pin["repository"].split("/")[1])
            self.assertRegex(pin["commit"], r"^[0-9a-f]{40}$")
            for key in ("archiveSha256", "wrapperSha256", "distributionSha256"):
                self.assertRegex(pin[key], r"^[0-9a-f]{64}$")
            self.assertIn(pin["jdk"], (17, 25))

    def test_checks_archive_and_wrapper_before_running_a_build(self):
        wrapper = b"fixture"
        def sha(data):
            return hashlib.sha256(data).hexdigest()

        archive = self.work / "source.tar.gz"
        with tarfile.open(archive, "w:gz") as tar:
            for path, content in {"gradle-wrapper.jar": wrapper,
                                  "gradle-wrapper.properties": b"distributionUrl=example"}.items():
                entry = tarfile.TarInfo(f"project-1234567/gradle/wrapper/{path}")
                entry.size = len(content)
                tar.addfile(entry, io.BytesIO(content))
        pin = dict(commit="1234567", archiveSha256="bad", wrapperSha256="bad",
                   distributionSha256=sha(b"distribution"))
        with self.assertRaisesRegex(ValueError, "source.tar.gz"):
            run.fetch(pin, self.work / "bad-archive", archive)
        pin["archiveSha256"] = sha(archive.read_bytes())
        with self.assertRaisesRegex(ValueError, "gradle-wrapper.jar"):
            run.fetch(pin, self.work / "bad-wrapper", archive)
        pin["wrapperSha256"] = sha(wrapper)
        run.fetch(pin, self.work / "extracted", archive)
        props = self.work / "extracted/gradle/wrapper/gradle-wrapper.properties"
        self.assertIn("distributionSha256Sum=" + pin["distributionSha256"], props.read_text())
        self.assertFalse((self.work / "bad-archive").exists())
        self.assertFalse((self.work / "bad-wrapper").exists())

    def test_fresh_output_only(self):
        run.Trial(self.work, "turbine", Path("cli"))
        with self.assertRaises(FileExistsError):
            run.Trial(self.work, "turbine", Path("cli"))

    def test_comparison_requires_matching_suites_and_actual_passes(self):
        ok = Counter({("C", "foo", "passed"): 2})
        self.assertTrue(compare.compare_cases(ok, ok)["passed"])
        for status in ("failure", "error", "skipped"):
            other = Counter({("C", "foo", status): 2})
            self.assertFalse(compare.compare_cases(other, other)["passed"])
            self.assertFalse(compare.compare_cases(ok, other)["matched"])
        fewer = Counter({("C", "foo", "passed"): 1})
        self.assertEqual(1, compare.compare_cases(ok, fewer)["onlyGradle"]["count"])
        self.assertNotEqual(compare.summarize(ok)["identitiesSha256"], compare.summarize(fewer)["identitiesSha256"])
        self.assertFalse(compare.verification_cases([])["passed"])
        with self.assertRaisesRegex(ValueError, "No test cases"):
            compare.cases(self.work)

    def test_each_modules_tests_must_match(self):
        case = dict(name="C#foo", status="SUCCESS")
        modules = [dict(module=":a", gradle=dict(tests=[case]), ktc=dict(tests=[])),
                   dict(module=":b", gradle=dict(tests=[]), ktc=dict(tests=[case]))]
        self.assertFalse(compare.verification_cases(modules)["matched"])

    def test_template_invocations_and_multiplicity(self):
        data = """<testsuite>
          <testcase classname="C" name="foo(Int)[1]"><system-out>
[test-template-invocation:#1]
display-name: foo &gt; first
          </system-out></testcase>
          <testcase classname="C" name="skipped"><skipped/></testcase>
          <testcase classname="C" name="replay()[1]"><system-out>
[dynamic-test:#1]
display-name: replay() &gt; docker / restart
          </system-out></testcase>
        </testsuite>"""
        (self.work / "TEST-example.xml").write_text(data)
        self.assertEqual(Counter({("C", "first", "passed"): 1, ("C", "skipped", "skipped"): 1,
                                  ("C", "docker / restart", "passed"): 1}),
                         compare.cases(self.work))
        (self.work / "TEST-example.xml").write_text(data.replace("<testsuite>", '<testsuite tests="4">'))
        with self.assertRaisesRegex(ValueError, "Incomplete JUnit"):
            compare.cases(self.work)

    def test_mocha_counts_and_browser_names(self):
        directory = self.work / "wasmJsNodeTest"
        directory.mkdir()
        (directory / "TEST-a.xml").write_text("""<testsuite>
          <testcase classname="wasmJsNodeTest.app.cash.turbine.FlowTest" name="run[wasmJs, node]"/>
        </testsuite>""")
        report = self.work / "report"
        report.write_text("Started app.cash.turbine\nStarted FlowTest\nStarted run\nPassed run\nCompleted FlowTest\n")
        self.assertTrue(compare.turbine_platform("wasmJsChromium", self.work, report)["passed"])
        mocha = dict(stats=dict(tests=1), passes=[dict(title="run", fullTitle="app.cash.turbine FlowTest run")],
                     failures=[], pending=[])
        report.write_text(json.dumps(mocha))
        self.assertTrue(compare.turbine_platform("wasmJs", self.work, report)["passed"])
        mocha["stats"]["tests"] = 2
        report.write_text(json.dumps(mocha))
        with self.assertRaisesRegex(ValueError, "Incomplete Mocha"):
            compare.turbine_platform("wasmJs", self.work, report)

    def test_jar_version_changes(self):
        def jar(version):
            path = self.work / f"{version}.jar"
            with zipfile.ZipFile(path, "w") as archive:
                archive.writestr("a/C.class", struct.pack(">IHH", 0xCAFEBABE, 0, version))
            return path
        result = compare.class_results(jar(52), jar(61))
        self.assertFalse(result["matched"])
        self.assertEqual(result["onlyKtc"]["count"], 1)

    @unittest.skipUnless(shutil.which("javac") and shutil.which("javap"), "Needs a JDK")
    def test_java_api_changes_even_if_class_names_match(self):
        jars = []
        for i, name in enumerate(("same", "same", "renamed")):
            src = self.work / "Sample.java"
            src.write_text(f"public class Sample {{ protected void {name}() {{}} private int detail{i}; }}")
            subprocess.run(["javac", "-proc:none", src], check=True, timeout=30)
            jars.append(self.work / f"sample-{i}.jar")
            with zipfile.ZipFile(jars[-1], "w") as archive:
                archive.write(self.work / "Sample.class", "Sample.class")
        self.assertTrue(compare.class_results(jars[0], jars[2])["matched"])
        self.assertTrue(compare.signature_results(jars[0], jars[1])["matched"])
        self.assertEqual(["Sample"], compare.signature_results(jars[0], jars[2])["examples"])


if __name__ == "__main__":
    unittest.main()
