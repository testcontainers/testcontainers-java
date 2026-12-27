"""Tests for bump_test_images.py. Run: python3 .github/scripts/test_bump_test_images.py"""

import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import bump_test_images as bti  # noqa: E402

TAGS = {
    "solr": ["9.7.0", "9.8.0", "10.1.0", "10.1.0-slim", "11.0.0-rc1", "latest"],
    "qdrant/qdrant": ["v1.7.4", "v1.21.0"],
    "mysql": ["8.0.36", "9.3.0", "9.4.0"],
    "postgres": ["16.1", "17.2"],
    "localstack/localstack": ["0.11.3", "4.9.2", "4.10.0"],
    "elastic/elasticsearch": ["7.17.29", "8.19.20", "9.5.2", "9.6.0"],
    "redpandadata/redpanda": ["v21.11.19", "v22.2.1", "v24.1.0"],
    "yugabytedb/yugabyte": ["2.14.4.0-b26", "2.25.0.0-b489"],
}


class BumpTest(unittest.TestCase):
    def setUp(self):
        self.lookups = []

        def fake_list_tags(image):
            self.lookups.append(image)
            return TAGS[image]

        self._list_tags = bti.list_tags
        bti.list_tags = fake_list_tags
        bti.unverified.clear()
        bti.ambiguous.clear()
        self.dir = tempfile.TemporaryDirectory()
        self.module = Path(self.dir.name)
        (self.module / "src" / "test" / "java").mkdir(parents=True)

    def tearDown(self):
        bti.list_tags = self._list_tags
        self.dir.cleanup()

    def bump(self, source):
        path = self.module / "src" / "test" / "java" / "FooTest.java"
        path.write_text(source, encoding="utf-8")
        bti.bump(self.module)
        return path.read_text(encoding="utf-8")

    def test_newest_of_same_shape(self):
        self.assertEqual(bti.newest_of_same_shape("9.7.0", TAGS["solr"]), "10.1.0")
        self.assertEqual(bti.newest_of_same_shape("9.7.0-slim", TAGS["solr"]), "10.1.0-slim")
        self.assertIsNone(bti.newest_of_same_shape("10.1.0", TAGS["solr"]))
        self.assertEqual(
            bti.newest_of_same_shape("RELEASE.2025-01-01T00-00-00Z", ["RELEASE.2026-09-16T00-00-00Z"]),
            "RELEASE.2026-09-16T00-00-00Z",
        )

    def test_rewrites_supported_forms(self):
        out = self.bump(
            'a = new SolrContainer("solr:9.7.0");\n'
            'b = DockerImageName.parse("postgres").withTag("16.1");\n'
            'c = DockerImageName.parse("postgres")\n    .withTag("16.1");\n'
            'd = "jdbc:tc:mysql:9.3.0:///db";\n'
        )
        self.assertIn('"solr:10.1.0"', out)
        self.assertEqual(out.count('.withTag("17.2")'), 2)
        self.assertIn("jdbc:tc:mysql:9.4.0:///db", out)

    def test_only_newest_pin_is_rewritten(self):
        out = self.bump('old = "mysql:8.0.36";\nnew = "mysql:9.3.0";\n')
        self.assertIn('"mysql:8.0.36"', out)
        self.assertIn('"mysql:9.4.0"', out)

    def test_tag_constants_and_image_constants(self):
        out = self.bump(
            'static final String V8 = "8.19.20";\nstatic final String V9 = "9.5.2";\n'
            'a = DockerImageName.parse("elastic/elasticsearch").withTag(V8);\n'
            'b = DockerImageName\n    .parse("elastic/elasticsearch")\n    .withTag(V9);\n'
            'LOCALSTACK = DockerImageName.parse("localstack/localstack:4.9.2");\n'
            'legacy = LOCALSTACK.withTag("0.11.3");\n'
        )
        self.assertIn('V8 = "8.19.20"', out)
        self.assertIn('V9 = "9.6.0"', out)
        self.assertIn('"localstack/localstack:4.10.0"', out)
        self.assertIn('withTag("0.11.3")', out)

    def test_r2dbc_urls(self):
        out = self.bump('u = "r2dbc:tc:postgresql:///db?TC_IMAGE_TAG=16.1";\n')
        self.assertIn("TC_IMAGE_TAG=17.2", out)

    def test_image_constants_are_scoped_to_their_class(self):
        main = self.module / "src" / "test" / "java" / "Images.java"
        main.write_text('MYSQL = DockerImageName.parse("mysql");\n', encoding="utf-8")
        (self.module / "src" / "test" / "java" / "Yugabyte.java").write_text(
            'DEFAULT_IMAGE_NAME = DockerImageName.parse("yugabytedb/yugabyte");\n', encoding="utf-8"
        )
        out = self.bump(
            'DEFAULT_IMAGE_NAME = DockerImageName.parse("mysql");\n'
            'a = DEFAULT_IMAGE_NAME.withTag("8.0.36");\nb = Images.MYSQL.withTag("8.0.36");\n'
        )
        self.assertEqual(out.count('withTag("9.4.0")'), 2)
        self.assertNotIn("yugabytedb/yugabyte", self.lookups)
        self.assertFalse(bti.ambiguous)
        # Unqualified, not declared here, and declared with different images elsewhere: reported, not guessed.
        main.write_text('DEFAULT_IMAGE_NAME = DockerImageName.parse("mysql");\n', encoding="utf-8")
        out = self.bump('x = DEFAULT_IMAGE_NAME.withTag("8.0.36");\n')
        self.assertIn('withTag("8.0.36")', out)
        self.assertTrue(bti.ambiguous)

    def test_ambiguous_tag_constants_are_reported(self):
        out = self.bump(
            'void a() { String V = "8.0.36"; DockerImageName.parse("mysql").withTag(V); }\n'
            'void b() { String V = "9.3.0"; DockerImageName.parse("mysql").withTag(V); }\n'
        )
        self.assertIn('"8.0.36"', out)
        self.assertIn('"9.3.0"', out)
        self.assertTrue(bti.ambiguous)

    def test_repeated_tag_constants_with_equal_values_are_reported(self):
        out = self.bump(
            'void a() { String V = "8.0.36"; DockerImageName.parse("mysql").withTag(V); }\n'
            'void b() { String V = "8.0.36"; DockerImageName.parse("mysql").withTag(V); }\n'
        )
        self.assertEqual(out.count('"8.0.36"'), 2)
        self.assertTrue(bti.ambiguous)

    def test_shared_tag_constant_with_different_newest_tags(self):
        TAGS["mysql"].append("16.1")
        try:
            out = self.bump(
                'static final String V = "16.1";\n'
                'a = DockerImageName.parse("postgres").withTag(V);\nb = DockerImageName.parse("mysql").withTag(V);\n'
            )
        finally:
            TAGS["mysql"].remove("16.1")
        self.assertIn('V = "16.1"', out)
        self.assertTrue(bti.ambiguous)

    def test_static_imports_and_this(self):
        java = self.module / "src" / "test" / "java"
        (java / "a").mkdir()
        (java / "z").mkdir()
        (java / "z" / "ImportedImages.java").write_text('IMAGE = DockerImageName.parse("mysql");\n', encoding="utf-8")
        (java / "a" / "OtherImages.java").write_text('IMAGE = DockerImageName.parse("postgres");\n', encoding="utf-8")
        test = java / "a" / "FooTest.java"
        test.write_text('import static z.ImportedImages.IMAGE;\nx = IMAGE.withTag("8.0.36");\n', encoding="utf-8")
        bti.bump(self.module)
        self.assertIn('withTag("9.4.0")', test.read_text(encoding="utf-8"))
        self.assertNotIn("postgres", self.lookups)
        out = self.bump('IMAGE = DockerImageName.parse("postgres");\nx = this.IMAGE.withTag("16.1");\n')
        self.assertIn('this.IMAGE.withTag("17.2")', out)

    def test_excluded_references_are_not_reported(self):
        self.bump(
            'void a() { String V = "8.0.36"; DockerImageName.parse("mysql").withTag(V); } // image-check: not pulled\n'
            'void b() { String V = "9.3.0"; DockerImageName.parse("mysql").withTag(V); } // image-check: not pulled\n'
        )
        self.assertFalse(bti.ambiguous)

    def test_excluded_ambiguous_image_constants_are_not_reported(self):
        java = self.module / "src" / "test" / "java"
        for package, repository in (("y", "mysql"), ("z", "postgres")):
            (java / package).mkdir()
            (java / package / "Images.java").write_text(
                f'IMAGE = DockerImageName.parse("{repository}");\n', encoding="utf-8"
            )
        (java / "a").mkdir()
        test = java / "a" / "FooTest.java"
        test.write_text('x = IMAGE.withTag("8.0.36"); // image-check: not pulled\n', encoding="utf-8")
        bti.bump(self.module)
        self.assertFalse(bti.ambiguous)
        test.write_text('x = IMAGE.withTag("8.0.36");\n', encoding="utf-8")
        bti.bump(self.module)
        self.assertTrue(bti.ambiguous)

    def test_shared_tag_constant_with_two_different_newest_tags(self):
        TAGS["mysql"].append("16.1")
        TAGS["mysql"].append("16.9")
        try:
            out = self.bump(
                'static final String V = "16.1";\n'
                'a = DockerImageName.parse("postgres").withTag(V);\nb = DockerImageName.parse("mysql").withTag(V);\n'
                'c = new SolrContainer("solr:9.7.0");\nassertThat(version).isEqualTo("16.1");\n'
            )
        finally:
            TAGS["mysql"].remove("16.1")
            TAGS["mysql"].remove("16.9")
        self.assertIn('V = "16.1"', out)
        self.assertIn('isEqualTo("16.1")', out)  # the rejected edit's version isn't applied elsewhere
        self.assertIn('"solr:10.1.0"', out)  # independent edits still happen
        self.assertTrue(bti.ambiguous)

    def test_version_assertions_follow_the_tag(self):
        out = self.bump('q = new QdrantContainer("qdrant/qdrant:v1.7.4");\nassertThat(v).isEqualTo("1.7.4");\n')
        self.assertIn('isEqualTo("1.21.0")', out)

    def test_not_pulled_markers(self):
        out = self.bump(
            '// image-check: not pulled\nbad = "redpandadata/redpanda:v21.11.19";\nok = "solr:9.7.0"; // image-check: not pulled\n'
        )
        self.assertIn("v21.11.19", out)
        self.assertIn("solr:9.7.0", out)
        self.assertEqual(self.lookups, [])
        out = self.bump(
            'a = DockerImageName.parse("postgres").withTag("16.1");\n'
            'b = DockerImageName.parse("postgres").withTag("16.1"); // image-check: not pulled\n'
        )
        self.assertIn('a = DockerImageName.parse("postgres").withTag("17.2")', out)
        self.assertIn('b = DockerImageName.parse("postgres").withTag("16.1")', out)
        out = self.bump('// image-check: file not pulled\nx = "solr:9.7.0";\n')
        self.assertIn("solr:9.7.0", out)

    def test_lookup_failures_are_reported(self):
        def failing(image):
            raise TimeoutError("timed out")

        bti.list_tags = failing
        out = self.bump('x = "solr:9.7.0";\n')
        self.assertIn("solr:9.7.0", out)
        self.assertTrue(bti.unverified)


if __name__ == "__main__":
    unittest.main()
