import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import store_pages


class StorePagesTest(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.directory = Path(temporary.name)
        self.path = self.directory / "policy.json"
        self.path.touch(mode=0o600)
        self.out = self.directory / "site"
        self.data = {"schema": 1, "decisionReference": "PRIVATE-0001", "notice": {
            "version": "version-001", "locale": "sv-SE", "controller": "A & B",
            "contact": "kontakt@example.invalid", "notBefore": 0, "notAfter": 4102444800,
            "terms": "Villkor <script>alert(1)</script>", "privacy": "Uppgift\nLagring",
            "biometrics": "Tre bilder", "withdrawal": "Återkalla här"}}

    def write(self):
        self.path.write_text(json.dumps(self.data))
        return store_pages.build(self.path, self.out)

    def test_only_public_notice_contact_and_escaped_text(self):
        digest = self.write()
        self.assertEqual(digest, store_pages.read_policy(self.path).public()["digest"])
        pages = {f.stem: f.read_text() for f in self.out.iterdir()}
        self.assertEqual(set(pages), {"integritet", "support", "villkor", "radering"})
        for html in pages.values():
            for value in (digest, "A &amp; B", "kontakt@example.invalid", "version-001"):
                self.assertIn(value, html)
            self.assertNotIn("PRIVATE-0001", html)
            self.assertNotIn("<script>", html)
            for name in pages:
                self.assertIn(f'href="{name}.html"', html)
        self.assertIn("&lt;script&gt;", pages["villkor"])
        self.assertIn("Uppgift\nLagring", pages["integritet"])
        self.assertIn("Tre bilder", pages["integritet"])
        self.assertIn("Återkalla här", pages["integritet"])
        self.assertIn('href="https://sparr.folkidentitet.se/revoke"', pages["support"])
        with self.assertRaises(FileExistsError):
            self.write()

    def test_no_export_if_private_file_or_policy_invalid(self):
        self.path.chmod(0o644)
        with self.assertRaises(ValueError):
            self.write()
        self.path.chmod(0o600)
        self.data["notice"]["notAfter"] = 1
        with self.assertRaises(ValueError):
            self.write()
        self.assertFalse(self.out.exists())
