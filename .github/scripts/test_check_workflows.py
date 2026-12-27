"""Tests for check_workflows.py. Run: python3 .github/scripts/test_check_workflows.py"""

import sys
import tempfile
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
        # GitHub Actions filters treat `?` and `+` as quantifiers on the preceding character.
        self.assertTrue(cw.gh_glob_to_regex("**/*.gradle+", actions=True).match("core/build.gradle"))
        self.assertTrue(cw.gh_glob_to_regex("**/*.gradle+", actions=True).match("core/build.gradlee"))
        self.assertTrue(cw.gh_glob_to_regex("*.jav?", actions=True).match("A.jav"))
        self.assertFalse(cw.gh_glob_to_regex("*.jav?").match("A.jav"))
        self.assertFalse(cw.gh_glob_to_regex("**/*.gradle+").match("core/build.gradle"))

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


class DefaultShellTest(unittest.TestCase):
    def test_effective_shell_must_be_pipefail_bash(self):
        def errors(text):
            return errors_of(cw.check_default_shell, "w", workflow(text))

        self.assertFalse(errors("defaults: {run: {shell: bash}}\njobs: {j: {runs-on: ubuntu-latest, steps: [{run: x}]}}"))
        self.assertTrue(errors("jobs: {j: {runs-on: ubuntu-latest, steps: [{run: x}]}}"))
        self.assertTrue(errors("defaults: {run: {shell: sh}}\njobs: {j: {runs-on: ubuntu-latest, steps: [{run: x}]}}"))
        self.assertTrue(
            errors("defaults: {run: {shell: bash}}\njobs: {j: {runs-on: ubuntu-latest, steps: [{run: x, shell: sh}]}}")
        )
        self.assertTrue(errors("jobs: {j: {runs-on: ubuntu-latest, steps: [{run: x, shell: 'bash -e {0}'}]}}"))
        self.assertFalse(errors("jobs: {j: {runs-on: ubuntu-latest, steps: [{run: x, shell: 'bash -eo pipefail {0}'}]}}"))
        for shell in ("bash --noprofile -eo pipefail {0}", "bash -e -o=pipefail {0}"):
            self.assertTrue(cw.pipefail_shell(shell), shell)
        for shell in ("bash --noprofile -o errexit -o pipefail {0}", "bash -o pipefail -e {0}"):
            self.assertTrue(cw.pipefail_shell(shell), shell)
        # pipefail without errexit: a failing command doesn't stop the step
        for shell in ("bash -o pipefail {0}", "bash --noprofile --norc -o pipefail {0}", "bash -xo pipefail {0}"):
            self.assertFalse(cw.pipefail_shell(shell), shell)
        for shell in ("bash --rcfile pipefail {0}", "bash -e {0} # pipefail"):
            self.assertFalse(cw.pipefail_shell(shell), shell)
        self.assertFalse(errors("jobs: {j: {runs-on: windows-latest, steps: [{run: x}]}}"))
        self.assertFalse(errors("jobs: {j: {runs-on: [self-hosted, Windows], steps: [{run: x}]}}"))
        self.assertTrue(errors("jobs: {j: {runs-on: [self-hosted, linux], steps: [{run: x}]}}"))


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
        # A later negated pattern re-includes the build inputs.
        wf = workflow("on: {pull_request: {paths-ignore: ['core/**', '!core/src/**']}}\njobs: {}")
        self.assertFalse(errors_of(cw.check_path_filters, "w", wf, FILES))
        # Wrapper files of the nested builds and Actions' `+` quantifier.
        for pattern in ["examples/gradle/**", "**/*.gradle+"]:
            wf = workflow("on: {pull_request: {paths-ignore: ['%s']}}\njobs: {}" % pattern)
            files = FILES + ["examples/gradle/wrapper/gradle-wrapper.jar", "core/build.gradle"]
            self.assertTrue(errors_of(cw.check_path_filters, "w", wf, files), pattern)

    def test_paths_only_checked_for_gradle_workflows(self):
        build = "jobs: {b: {steps: [{run: ./gradlew check}]}}"
        no_build = "jobs: {b: {steps: [{uses: actions/labeler@v6}]}}"
        paths = "on: {pull_request: {paths: ['core/**']}}\n"
        self.assertTrue(errors_of(cw.check_path_filters, "w", workflow(paths + build), FILES))
        self.assertFalse(errors_of(cw.check_path_filters, "w", workflow(paths + no_build), FILES))
        everything = "on: {pull_request: {paths: ['**', '!**/*.md']}}\n"
        self.assertFalse(errors_of(cw.check_path_filters, "w", workflow(everything + build), FILES))


class LocalActionTest(unittest.TestCase):
    """Gradle runs are found through local composite actions, also nested ones and cycles."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.saved_root = cw.ROOT
        cw.ROOT = Path(self.tmp.name)

    def tearDown(self):
        cw.ROOT = self.saved_root
        self.tmp.cleanup()

    def action(self, name, steps):
        directory = cw.ROOT / ".github" / "actions" / name
        directory.mkdir(parents=True)
        (directory / "action.yml").write_text("runs: {using: composite, steps: %s}" % steps, encoding="utf-8")

    def test_nested_and_cyclic_actions(self):
        self.action("a", "[{uses: ./.github/actions/b}]")
        self.action("b", "[{run: ./gradlew test}]")
        self.action("c", "[{uses: ./.github/actions/d}]")
        self.action("d", "[{uses: ./.github/actions/c}, {run: echo hi}]")
        paths = "on: {pull_request: {paths: ['core/**']}}\n"
        nested = workflow(paths + "jobs: {b: {steps: [{uses: ./.github/actions/a}]}}")
        self.assertTrue(errors_of(cw.check_path_filters, "w", nested, FILES))
        cyclic = workflow(paths + "jobs: {b: {steps: [{uses: ./.github/actions/c}]}}")
        self.assertFalse(errors_of(cw.check_path_filters, "w", cyclic, FILES))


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
        self.assertFalse(self.check("{run: 'echo \" # note\"; DOCKER_HOST=%s ./gradlew test'}" % self.SOCK))
        multiline = "{run: \"echo 'first line\\n # note'; DOCKER_HOST=%s ./gradlew test\"}" % self.SOCK
        self.assertFalse(self.check(multiline))

    def test_rejected_handoffs(self):
        self.assertTrue(self.check(None))
        self.assertTrue(self.check("{run: ./gradlew test, env: {DOCKER_HOTS: '%s'}}" % self.SOCK))
        self.assertTrue(self.check("{run: 'echo %s'}" % self.SOCK))
        self.assertTrue(self.check("{run: 'echo \"DOCKER_HOST=%s\" # GITHUB_ENV'}" % self.SOCK))
        self.assertTrue(self.check("{run: \"# DOCKER_HOST=%s ./gradlew test\\n./gradlew test\"}" % self.SOCK))
        self.assertTrue(self.check("{run: 'echo \"DOCKER_HOST=%s ./gradlew test\"; ./gradlew test'}" % self.SOCK))
        # The written line must start with the assignment.
        self.assertTrue(self.check("{run: 'echo \"prefix DOCKER_HOST=%s\" >> \"$GITHUB_ENV\"'}" % self.SOCK))
        # An export after the Gradle step is too late.
        self.assertTrue(
            self.check("{run: ./gradlew test}, {run: 'echo \"DOCKER_HOST=%s\" >> \"$GITHUB_ENV\"'}" % self.SOCK)
        )
        # Only the Gradle steps' env counts, not a diagnostic step's.
        self.assertTrue(self.check("{run: docker info, env: {DOCKER_HOST: '%s'}}, {run: ./gradlew test}" % self.SOCK))
        # Every Gradle step needs the socket, not only the first one.
        two_steps = "{run: ./gradlew test, env: {DOCKER_HOST: '%s'}}, {run: ./gradlew check}" % self.SOCK
        self.assertEqual(len(self.check(two_steps)), 1)
        self.assertFalse(
            self.check(
                "{run: ./gradlew test, env: {DOCKER_HOST: '%s'}}, {run: 'DOCKER_HOST=%s ./gradlew check'}"
                % (self.SOCK, self.SOCK)
            )
        )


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
        # malformed entries are reported, not a crash
        self.assertTrue(self.globs("l", [{"changed-files": ["a/**"]}])[1])
        self.assertTrue(self.globs("l", [{"changed-files": [{"any-glob-to-any-file": {"a": 1}}]}])[1])


class LabelerVersionTest(unittest.TestCase):
    def test_tag_and_pinned_sha(self):
        saved = cw.WORKFLOWS
        with tempfile.TemporaryDirectory() as tmp:
            cw.WORKFLOWS = Path(tmp)
            try:
                for uses, version in [
                    ("actions/labeler@v6", 6),
                    ("actions/labeler@8558fd74291d67161a8a78ce36a881fa63b766a9 # v5.0.0", 5),
                ]:
                    (Path(tmp) / "labeler.yml").write_text("steps:\n  - uses: %s\n" % uses, encoding="utf-8")
                    self.assertEqual(cw.labeler_major_version(), version)
                for text in (
                    "steps:\n  # uses: actions/labeler@8558fd74291d67161a8a78ce36a881fa63b766a9 # v4.0.0\n"
                    "  - uses: actions/labeler@v7\n",
                    "jobs: {l: {steps: [{uses: actions/labeler@v7}]}}\n",
                    "# jobs: {l: {steps: [{uses: actions/labeler@v4}]}}\n"
                    "jobs: {l: {steps: [{uses: actions/labeler@v7}]}}\n",
                ):
                    (Path(tmp) / "labeler.yml").write_text(text, encoding="utf-8")
                    self.assertEqual(cw.labeler_major_version(), 7, text)
            finally:
                cw.WORKFLOWS = saved


if __name__ == "__main__":
    unittest.main()
