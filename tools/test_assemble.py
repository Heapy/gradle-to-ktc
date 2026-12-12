import tempfile
from pathlib import Path
import unittest

from assemble import FILES, PRODUCTS, assemble, inventory, verify_artifacts


class AssemblyTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        for name in FILES:
            (self.root / name).write_bytes(b"test")

    def test_require_the_version_in_source(self):
        with self.assertRaisesRegex(ValueError, "Expected tag"):
            assemble(self.root, "v999.0.0")

    def test_reject_partial_release(self):
        (self.root / PRODUCTS[0]).unlink()
        with self.assertRaisesRegex(ValueError, "Missing artifacts"):
            inventory(self.root)

    def test_reject_unexpected_files(self):
        (self.root / "build.log").touch()
        with self.assertRaisesRegex(ValueError, "Unexpected entry"):
            inventory(self.root)

    def test_reject_duplicate_assets_across_jobs(self):
        other = self.root / "other"
        other.mkdir()
        (other / PRODUCTS[0]).touch()
        with self.assertRaisesRegex(ValueError, "Duplicate artifact"):
            inventory(self.root)

    def test_reject_corrupt_download(self):
        with self.assertRaisesRegex(ValueError, "Bad checksum"):
            verify_artifacts(inventory(self.root))
