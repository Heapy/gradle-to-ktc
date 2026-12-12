import json
import tempfile
import unittest
import zipfile
from pathlib import Path

from package import NAME, PLUGIN, ROOT, SKILL, tools


def manifest(path):
    return json.loads(path.read_text(encoding="utf-8"))


class PluginTest(unittest.TestCase):
    def test_marketplaces_resolve_the_same_skill(self):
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
                self.assertEqual(directory.resolve(strict=True), PLUGIN)
                for path in manifests:
                    host = manifest(directory / path)
                    self.assertEqual(host["name"], NAME)
                    if path != "extension.json":
                        self.assertEqual(host["version"], plugin["version"])
                    skill = directory / host.get("skills", "skills") / NAME
                    self.assertEqual(skill.resolve(strict=True), SKILL)
                    self.assertIn(f"\nname: {NAME}\n", (skill / "SKILL.md").read_text(encoding="utf-8"))

    def test_release_zip_carries_the_entire_portable_skill(self):
        with tempfile.TemporaryDirectory() as tmp:
            tools(Path(tmp))
            with zipfile.ZipFile(Path(tmp) / f"{NAME}-skill.zip") as archive:
                for file in SKILL.rglob("*"):
                    if file.is_file() and not file.name.startswith("."):
                        member = f"{NAME}/{file.relative_to(SKILL).as_posix()}"
                        self.assertEqual(archive.read(member), file.read_bytes(), member)
