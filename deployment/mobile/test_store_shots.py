"""Xcode export metadata, anonymous attachment allowlist and RGB/size checks."""
import json
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest

import transport
import store_shots


class StoreShotTests(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.shots = Path(tmp.name)
        self.output = self.shots / "sv-SE"
        self.entries = [{"suggestedHumanReadableName": f"Tjipp-Store-{name}_0.png",
                         "exportedFileName": f"file-{i}.png"}
                        for i, name in enumerate(store_shots.NAMES)]
        self.entries.append({"suggestedHumanReadableName": "unrelated.png",
                             "exportedFileName": "other.png"})

    def fixture(self, size, mode=2):
        header = b'\x89PNG\r\n\x1a\n' + struct.pack('>I4sIIBB', 13, b'IHDR', *size, 8, mode)
        for i, entry in enumerate(self.entries):
            (self.shots / entry["exportedFileName"]).write_bytes(header + bytes([i]))
        (self.shots / "manifest.json").write_text(json.dumps([{"attachments": self.entries}]))

    def test_medium_and_large_have_original_bytes_in_the_same_order(self):
        for display, size in (("medium", (1206, 2622)), ("large", (1320, 2868))):
            self.fixture(size)
            store_shots.export(self.shots, self.output, display)
            folder = self.output / display
            self.assertEqual(len(list(folder.iterdir())), 3)
            for i, name in enumerate(store_shots.NAMES):
                self.assertEqual((folder / f"{name}.png").read_bytes(),
                                 (self.shots / f"file-{i}.png").read_bytes())

    def test_no_incomplete_or_incompatible_upload_batch(self):
        for size, mode in [((1320, 2868), 2), ((1206, 2622), 6)]:
            self.fixture(size, mode)
            with self.assertRaises(ValueError):
                store_shots.export(self.shots, self.output, "medium")
        self.entries.pop(1)
        self.fixture((1206, 2622))
        with self.assertRaisesRegex(ValueError, "02-Legitimera"):
            store_shots.export(self.shots, self.output, "medium")
        self.assertFalse(self.output.exists())
