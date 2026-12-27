#!/usr/bin/env python3
"""Tests for check_docs.py. Run: python3 .github/scripts/test_check_docs.py"""

import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_docs  # noqa: E402

SOURCE = """class Example {
    // usage {
    int x = 1;
    // }
}
"""


class CodeincludeTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        (self.root / "Example.java").write_text(SOURCE, encoding="utf-8")
        self.page = self.root / "page.md"
        self.saved_root = check_docs.ROOT
        check_docs.ROOT = self.root

    def tearDown(self):
        check_docs.ROOT = self.saved_root
        self.tmp.cleanup()

    def errors(self, entries):
        text = f"# Page\n\n<!--codeinclude-->\n{entries}\n<!--/codeinclude-->\n"
        errors = []
        check_docs.check_codeincludes(self.page, text, errors)
        return errors

    def test_valid_entries(self):
        self.assertEqual(self.errors("[Usage](Example.java) inside_block:usage"), [])
        self.assertEqual(self.errors("[Usage](Example.java)\ninside_block:usage"), [])
        self.assertEqual(self.errors("[Whole file](Example.java)"), [])

    def test_missing_marker(self):
        self.assertIn("selects nothing", " ".join(self.errors("[Usage](Example.java) inside_block:nope")))

    def test_missing_file(self):
        self.assertIn("does not exist", " ".join(self.errors("[Usage](Missing.java) inside_block:usage")))

    def test_selector_the_plugin_cannot_parse(self):
        for entry in ("[Usage](Example.java) lines:1-3,5-6", "[Usage](Example.java)\nlines:1-3,5-6"):
            with self.subTest(entry=entry):
                self.assertIn("can't be parsed", " ".join(self.errors(entry)))

    def test_unmatched_delimiters(self):
        errors = []
        check_docs.check_codeincludes(self.page, "<!--codeinclude-->\n[Usage](Example.java) inside_block:usage\n", errors)
        self.assertIn("unmatched", " ".join(errors))
        errors = []
        reversed_block = "<!--/codeinclude-->\n[Usage](Example.java) inside_block:usage\n<!--codeinclude-->\n"
        check_docs.check_codeincludes(self.page, reversed_block, errors)
        self.assertIn("unmatched", " ".join(errors))
        self.assertEqual(self.errors("[Usage](Example.java) inside_block:usage"), [])

    def test_lines_selector(self):
        self.assertIn("`lines:` selectors", " ".join(self.errors("[Usage](Example.java) lines:1-3")))


if __name__ == "__main__":
    unittest.main()
