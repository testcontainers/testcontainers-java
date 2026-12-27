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


class Junit4Test(unittest.TestCase):
    def errors(self, rel, text):
        errors = []
        check_docs.check_junit4(check_docs.DOCS / rel, text, errors)
        return errors

    def test_rule_api_is_rejected_everywhere(self):
        for text in ("Start Vault as a `@ClassRule`:", "    @Rule", "Add a @Rule to your test", "@org.junit.ClassRule", "@org.junit.Rule"):
            self.assertTrue(self.errors("modules/vault.md", text), text)
            self.assertTrue(self.errors("test_framework_integration/junit_4.md", text), text)

    def test_files_outside_docs(self):
        errors = []
        check_docs.check_junit4(check_docs.ROOT / "README.md", "Works with JUnit 4", errors)
        self.assertTrue(errors)

    def test_junit_4_only_on_its_own_page(self):
        for text in ("for JUnit4 and JUnit5 tests", "coupled with the JUnit 4.x rule API", "JUnit 4", "Use JUnit 4.13.2"):
            self.assertTrue(self.errors("modules/hivemq.md", text), text)
            self.assertFalse(self.errors("test_framework_integration/junit_4.md", text), text)
        for text in ("JUnit 5", "JUnit 40 years", "@Container", "@Rules engine"):
            self.assertFalse(self.errors("modules/hivemq.md", text), text)


class SnippetSourcesBuiltTest(unittest.TestCase):
    def test_unbuilt_project_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            saved = check_docs.ROOT
            check_docs.ROOT = root
            try:
                for project in ("built", "dropped"):
                    source = root / "docs" / "examples" / project / "src" / "test" / "java" / "ExampleTest.java"
                    source.parent.mkdir(parents=True)
                    source.write_text("class ExampleTest {}\n", encoding="utf-8")
                    (root / "docs" / "examples" / project / "build.gradle").write_text("", encoding="utf-8")
                page = root / "docs" / "page.md"
                link = "[Example](examples/%s/src/test/java/ExampleTest.java)"
                text = "<!--codeinclude-->\n%s\n%s\n<!--/codeinclude-->\n" % (link % "built", link % "dropped")
                errors = []
                check_docs.check_snippet_sources_are_built(page, text, {root / "docs" / "examples" / "built"}, errors)
                self.assertEqual(len(errors), 1)
                self.assertIn("docs/examples/dropped", errors[0])

                rule = root / "docs" / "examples" / "built" / "src" / "test" / "java" / "ExampleTest.java"
                text = "<!--codeinclude-->\n%s inside_block:usage\n<!--/codeinclude-->\n" % (link % "built")
                for annotation in ("@Rule", "@org.junit.Rule", "@org.junit.ClassRule"):
                    rule.write_text(
                        "class ExampleTest {\n    // usage {\n    %s\n    int x;\n    // }\n}\n" % annotation,
                        encoding="utf-8",
                    )
                    errors = []
                    check_docs.check_snippet_sources_are_built(
                        page, text, {root / "docs" / "examples" / "built"}, errors
                    )
                    self.assertIn("JUnit 4 rules", " ".join(errors), annotation)
            finally:
                check_docs.ROOT = saved


if __name__ == "__main__":
    unittest.main()
