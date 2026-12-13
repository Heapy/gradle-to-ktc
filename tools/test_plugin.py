import json
import tempfile
import unittest
import zipfile
from pathlib import Path

from package import NAME, PLUGIN, ROOT, SKILL, tools


def manifest(path):
    return json.loads(path.read_text(encoding="utf-8"))


class PluginTest(unittest.TestCase):
    def test_marketplaces_resolve_the_same_workflow(self):
        plugin = manifest(PLUGIN / "plugin.json")
        for index, key, manifests in (
            (".claude-plugin", "plugins", (".claude-plugin/plugin.json", ".codex-plugin/plugin.json")),
            (".junie-extension", "extensions", ("extension.json",)),
        ):
            with self.subTest(index=index):
                catalog = manifest(ROOT / index / "marketplace.json")
                self.assertEqual(catalog["name"], NAME)
                entry, = catalog[key]
                self.assertEqual(entry["name"], NAME)
                self.assertEqual(entry["version"], plugin["version"])
                directory = ROOT / entry["source"]
                self.assertEqual(directory.resolve(strict=True), SKILL if key == "extensions" else PLUGIN)
                for path in manifests:
                    host = manifest(directory / path)
                    self.assertEqual(host["name"], NAME)
                    if path == "extension.json":
                        # Junie must expose a command without an auto-discoverable skill.
                        self.assertFalse((directory / "skills").exists())
                        command = (directory / "commands" / f"{NAME}.md").read_text(encoding="utf-8")
                        self.assertIn("allowPromptArgument: true", command)
                        self.assertIn("SKILL.md", command)
                        continue
                    self.assertEqual(host["version"], plugin["version"])
                    skill = directory / host.get("skills", "skills") / NAME
                    self.assertEqual(skill.resolve(strict=True), SKILL)

    def test_skill_requires_explicit_invocation(self):
        skill = (SKILL / "SKILL.md").read_text(encoding="utf-8")
        start, frontmatter, _ = skill.split("---\n", 2)
        self.assertEqual(start, "")
        self.assertIn(f"name: {NAME}", frontmatter.splitlines())
        self.assertIn("disable-model-invocation: true", frontmatter.splitlines())
        self.assertNotIn("user-invocable: false", frontmatter.splitlines())
        codex = (SKILL / "agents/openai.yaml").read_text(encoding="utf-8")
        self.assertIn("\npolicy:\n  allow_implicit_invocation: false\n", codex)
        interface = manifest(PLUGIN / ".codex-plugin/plugin.json")["interface"]
        self.assertTrue(interface["defaultPrompt"][0].startswith(f"${NAME}:{NAME} "))

    def test_release_zip_carries_the_entire_portable_skill(self):
        with tempfile.TemporaryDirectory() as tmp:
            tools(Path(tmp))
            with zipfile.ZipFile(Path(tmp) / f"{NAME}-skill.zip") as archive:
                for file in SKILL.rglob("*"):
                    if file.is_file() and not file.name.startswith("."):
                        member = f"{NAME}/{file.relative_to(SKILL).as_posix()}"
                        self.assertEqual(archive.read(member), file.read_bytes(), member)
