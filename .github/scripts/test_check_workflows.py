"""Tests for check_workflows.py. Run: python3 .github/scripts/test_check_workflows.py"""

import sys
import unittest
from pathlib import Path

import yaml

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_workflows as cw  # noqa: E402

FILES = [
    "core/src/main/java/org/testcontainers/Foo.java",
    "docs/examples/junit5/redis/src/main/java/quickstart/Cache.java",
    "examples/spring-boot-kotlin-redis/build.gradle.kts",
    "modules/postgresql/src/main/java/org/testcontainers/postgresql/PostgreSQLContainer.java",
    "modules/mysql/src/main/java/org/testcontainers/mysql/MySQLContainer.java",
    "docs/modules/mysql.md",
    "README.md",
]


def workflow(text):
    return yaml.safe_load(text)


def errors_of(check, *args):
    errors = []
    check(*args, errors)
    return errors


class GlobTest(unittest.TestCase):
    def test_globs(self):
        self.assertTrue(cw.gh_glob_to_regex("docs/**").match("docs/a/b.md"))
        self.assertTrue(cw.gh_glob_to_regex("**/*.[a-z]ava").match("core/src/A.java"))
        self.assertFalse(cw.gh_glob_to_regex("[!a-z]*").match("abc"))
        self.assertFalse(cw.gh_glob_to_regex("*.md").match("docs/a.md"))

    def test_ordered_negation(self):
        self.assertFalse(cw.matches(["core/**", "!core/src/test/**"], "core/src/test/A.java"))
        self.assertTrue(cw.matches(["core/**", "!core/src/test/**", "core/src/test/keep/**"], "core/src/test/keep/A"))


class ContinueOnErrorTest(unittest.TestCase):
    def test_needs_reason(self):
        self.assertTrue(errors_of(cw.check_continue_on_error, "w", "    continue-on-error: true"))
        self.assertTrue(errors_of(cw.check_continue_on_error, "w", "      - continue-on-error: true"))
        self.assertTrue(errors_of(cw.check_continue_on_error, "w", "  continue-on-error: true # allow-continue-on-error:"))
        self.assertFalse(
            errors_of(cw.check_continue_on_error, "w", "  continue-on-error: true # allow-continue-on-error: canary")
        )


class FiltersTest(unittest.TestCase):
    def test_branch_filter_must_exist(self):
        self.assertTrue(errors_of(cw.check_branch_filters, "w", workflow("on: {push: {branches: [maing]}}")))
        self.assertFalse(errors_of(cw.check_branch_filters, "w", workflow("on: {push: {branches: [main, 'v*']}}")))

    def test_paths_ignore_must_not_skip_build_inputs(self):
        for pattern in ["docs/**", "**/*.gradle.kts", "**/*.[a-z]ava"]:
            wf = workflow("on: {pull_request: {paths-ignore: ['%s']}}\njobs: {}" % pattern)
            self.assertTrue(errors_of(cw.check_path_filters, "w", wf, FILES), pattern)
        wf = workflow("on: {pull_request: {paths-ignore: ['**/*.md']}}\njobs: {}")
        self.assertFalse(errors_of(cw.check_path_filters, "w", wf, FILES))

    def test_paths_only_checked_for_gradle_workflows(self):
        build = "jobs: {b: {steps: [{run: ./gradlew check}]}}"
        no_build = "jobs: {b: {steps: [{uses: actions/labeler@v6}]}}"
        paths = "on: {pull_request: {paths: ['core/**']}}\n"
        self.assertTrue(errors_of(cw.check_path_filters, "w", workflow(paths + build), FILES))
        self.assertFalse(errors_of(cw.check_path_filters, "w", workflow(paths + no_build), FILES))
        everything = "on: {pull_request: {paths: ['**', '!**/*.md']}}\n"
        self.assertFalse(errors_of(cw.check_path_filters, "w", workflow(everything + build), FILES))


class SetupDockerHostTest(unittest.TestCase):
    SETUP = "{uses: docker/setup-docker-action@v4, id: d}"
    SOCK = "${{ steps.d.outputs.sock }}"

    def check(self, steps, job_env=None):
        job = {"steps": yaml.safe_load("[%s, %s]" % (self.SETUP, steps) if steps else "[%s]" % self.SETUP)}
        if job_env:
            job["env"] = job_env
        return errors_of(cw.check_setup_docker_host, "w", {"jobs": {"j": job}})

    def test_set_host(self):
        self.assertFalse(
            errors_of(
                cw.check_setup_docker_host,
                "w",
                workflow("jobs: {j: {steps: [{uses: docker/setup-docker-action@v4, with: {set-host: true}}]}}"),
            )
        )

    def test_accepted_handoffs(self):
        self.assertFalse(self.check(None, job_env={"DOCKER_HOST": self.SOCK}))
        self.assertFalse(self.check("{run: ./gradlew test, env: {DOCKER_HOST: '%s'}}" % self.SOCK))
        self.assertFalse(self.check("{run: 'DOCKER_HOST=%s ./gradlew test'}" % self.SOCK))
        self.assertFalse(self.check("{run: 'echo \"DOCKER_HOST=%s\" >> \"$GITHUB_ENV\"'}" % self.SOCK))
        self.assertFalse(self.check("{run: 'printf \"DOCKER_HOST=%%s\\n\" \"%s\" >> $GITHUB_ENV'}" % self.SOCK))

    def test_rejected_handoffs(self):
        self.assertTrue(self.check(None))
        self.assertTrue(self.check("{run: ./gradlew test, env: {DOCKER_HOTS: '%s'}}" % self.SOCK))
        self.assertTrue(self.check("{run: 'echo %s'}" % self.SOCK))
        self.assertTrue(self.check("{run: 'echo \"DOCKER_HOST=%s\" # GITHUB_ENV'}" % self.SOCK))
        # Only the Gradle steps' env counts, not a diagnostic step's.
        self.assertTrue(self.check("{run: docker info, env: {DOCKER_HOST: '%s'}}, {run: ./gradlew test}" % self.SOCK))


class LabelerTest(unittest.TestCase):
    def globs(self, label, rules, v5=True):
        errors = []
        return cw.labeler_globs(label, rules, v5, errors), errors

    def test_v5_format(self):
        rules = yaml.safe_load("[{changed-files: [{any-glob-to-any-file: ['modules/mysql/**']}]}]")
        self.assertEqual(self.globs("l", rules), (["modules/mysql/**"], []))
        rules = yaml.safe_load("[{any: [{changed-files: [{any-glob-to-any-file: 'a/**'}]}, {head-branch: ['^x']}]}]")
        self.assertEqual(self.globs("l", rules), (["a/**"], []))

    def test_rejects_wrong_format(self):
        self.assertTrue(self.globs("l", ["modules/mysql/**"])[1])  # v4 format with v5+ action
        self.assertTrue(self.globs("l", [{"changed-files": [{"any-globs-to-any-file": "a/**"}]}])[1])  # typo
        self.assertTrue(self.globs("l", {"changed-files": [{"any-glob-to-any-file": "a/**"}]})[1])  # not a list
        self.assertTrue(self.globs("l", [{"changed-files": [{"any-glob-to-any-file": "a"}]}], v5=False)[1])


if __name__ == "__main__":
    unittest.main()
