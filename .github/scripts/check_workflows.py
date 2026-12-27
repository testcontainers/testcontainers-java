#!/usr/bin/env python3
"""Checks for GitHub Actions configuration that actionlint doesn't cover.

Each rule exists because the matching mistake reached `main` before and either
broke CI or, worse, let it report green while testing nothing:

* Linux jobs run with an explicit shell (`defaults.run.shell: bash`). GitHub's implicit shell is
  `bash -e {0}`, WITHOUT pipefail, so `./gradlew ... | tee` or `| jq` hides
  failures. An explicit `shell: bash` runs `bash -eo pipefail {0}` (#11984).
* `continue-on-error` needs a `# allow-continue-on-error: <reason>` comment.
  It hid the nightly rootless job being red for ten months (#12225, #12248).
* Push/PR branch filters may only name branches that exist (`maing`: a8ec3e6).
* `paths-ignore`/`paths` must never skip build inputs. Ignoring `docs/**`
  skipped the code under docs/examples (#7138).
* Jobs that install Docker with docker/setup-docker-action must point
  Testcontainers at that daemon. Without it, ci-rootless tested the rootful
  /var/run/docker.sock and passed (#12225).
* Every glob in .github/labeler.yml must match a file, and a module label
  must match the module's sources (#5759, #6157, #6676).
* With `--online`: an action pinned by SHA with a `# vX.Y.Z` comment must
  point at that tag, so the comment tells reviewers the truth (b2c0d1b).

Run from the repository root: `python3 .github/scripts/check_workflows.py [--online]`.
"""

import re
import subprocess
import sys
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[2]
WORKFLOWS = ROOT / ".github" / "workflows"
ACTIONS = ROOT / ".github" / "actions"

KNOWN_BRANCHES = {"main"}

# Files that, when changed, must always trigger the build.
BUILD_INPUT = re.compile(r"(^|/)src/|\.gradle$|(^|/)gradle\.properties$|^gradle/|^buildSrc/|(^|/)gradlew(\.bat)?$")


def tracked_files():
    out = subprocess.run(["git", "ls-files"], cwd=ROOT, check=True, capture_output=True, text=True).stdout
    return out.splitlines()


def gh_glob_to_regex(pattern):
    """Translate a GitHub Actions / minimatch glob (without a leading `!`) into a regex.

    Supports `**`, `*`, `?` and bracket classes such as `[a-z]` or `[!a-z]`.
    """
    regex = ""
    i = 0
    while i < len(pattern):
        c = pattern[i]
        if c == "[":
            end = pattern.find("]", i + 2)
            if end != -1:
                body = pattern[i + 1 : end]
                negate = body[:1] in ("!", "^")
                if negate:
                    body = body[1:]
                body = body.replace("\\", "\\\\").replace("^", "\\^")
                regex += f"[{'^' if negate else ''}{body}]"
                i = end + 1
                continue
        if pattern.startswith("**/", i):
            regex += "(?:.*/)?"
            i += 3
            continue
        if pattern.startswith("**", i):
            regex += ".*"
            i += 2
            continue
        if c == "*":
            regex += "[^/]*"
        elif c == "?":
            regex += "[^/]"
        else:
            regex += re.escape(c)
        i += 1
    return re.compile(regex + "$")


def load_yaml(path):
    with open(path, encoding="utf-8") as f:
        return yaml.safe_load(f)


def triggers(workflow):
    # PyYAML (YAML 1.1) parses the bare key `on` as the boolean True.
    on = workflow.get("on", workflow.get(True))
    if isinstance(on, str):
        return {on: None}
    if isinstance(on, list):
        return {name: None for name in on}
    return on or {}


def check_default_shell(path, workflow, errors):
    shell = (workflow.get("defaults") or {}).get("run", {}).get("shell")
    if shell is None:
        for job_name, job in (workflow.get("jobs") or {}).items():
            if re.search(r"windows|self-hosted", str(job.get("runs-on", ""))):
                continue  # Windows runners default to PowerShell, which has no pipefail problem.
            job_shell = (job.get("defaults") or {}).get("run", {}).get("shell")
            for step in job.get("steps") or []:
                if "run" in step and step.get("shell", job_shell) is None:
                    errors.append(
                        f"{path}: job `{job_name}` has `run` steps without an explicit shell. Add "
                        f"`defaults: run: shell: bash` to the workflow so steps run with `-o pipefail`"
                    )
                    break


def matches(patterns, file):
    """Ordered match like GitHub's `paths` filter and the labeler: a later `!pattern` excludes again."""
    matched = False
    for pattern in patterns:
        negated = pattern.startswith("!")
        if gh_glob_to_regex(pattern[1:] if negated else pattern).match(file):
            matched = not negated
    return matched


def check_continue_on_error(path, text, errors):
    for number, line in enumerate(text.splitlines(), start=1):
        if re.match(r"\s*continue-on-error\s*:", line) and not re.search(r"allow-continue-on-error:\s*\S", line):
            errors.append(
                f"{path}:{number}: `continue-on-error` makes a failing job report success. "
                f"If that is really wanted, say why with `# allow-continue-on-error: <reason>`"
            )


def check_branch_filters(path, workflow, errors):
    for event, config in triggers(workflow).items():
        if not isinstance(config, dict):
            continue
        for key in ("branches", "branches-ignore"):
            for branch in config.get(key) or []:
                if not any(ch in branch for ch in "*?[!") and branch not in KNOWN_BRANCHES:
                    errors.append(f"{path}: `{event}.{key}` names branch `{branch}`, which doesn't exist")


def check_path_filters(path, workflow, text, files, errors):
    build_inputs = [f for f in files if BUILD_INPUT.search(f)]
    runs_build = "gradlew" in text
    for event, config in triggers(workflow).items():
        if not isinstance(config, dict):
            continue
        for pattern in config.get("paths-ignore") or []:
            regex = gh_glob_to_regex(pattern)
            skipped = [f for f in build_inputs if regex.match(f)]
            if skipped:
                errors.append(
                    f"{path}: `{event}.paths-ignore: {pattern}` skips CI for build inputs, e.g. {skipped[0]}"
                )
        if runs_build and "paths" in config:
            skipped = [f for f in build_inputs if not matches(config["paths"], f)]
            if skipped:
                errors.append(f"{path}: `{event}.paths` skips this build for build inputs, e.g. {skipped[0]}")


def check_setup_docker_host(path, workflow, errors):
    for job_name, job in (workflow.get("jobs") or {}).items():
        steps = job.get("steps") or []
        for index, step in enumerate(steps):
            if not str(step.get("uses", "")).startswith("docker/setup-docker-action@"):
                continue
            if str((step.get("with") or {}).get("set-host", "")).lower() == "true":
                continue
            sock = r"\$\{\{\s*steps\.%s\.outputs\.sock\s*\}\}" % re.escape(str(step.get("id")))
            # The socket must reach the test steps as DOCKER_HOST: through the job's env, a later
            # step's env, or an export to $GITHUB_ENV. Any other mention (e.g. an echo) doesn't count.
            envs = [job.get("env") or {}] + [s.get("env") or {} for s in steps[index + 1 :]]
            exported = any(
                re.search(r"DOCKER_HOST=[\"']?" + sock + r".*GITHUB_ENV", str(s.get("run", "")))
                for s in steps[index + 1 :]
            )
            if not exported and not any(re.search(sock, str(env.get("DOCKER_HOST", ""))) for env in envs):
                errors.append(
                    f"{path}: job `{job_name}` installs Docker with docker/setup-docker-action but neither sets "
                    f"`set-host: true` nor passes `steps.<id>.outputs.sock` as DOCKER_HOST, so tests silently "
                    f"use the runner's default daemon"
                )


def labeler_major_version():
    for workflow_file in WORKFLOWS.glob("*.y*ml"):
        match = re.search(r"uses:\s*actions/labeler@v(\d+)", workflow_file.read_text(encoding="utf-8"))
        if match:
            return int(match.group(1))
    return None


BRANCH_RULES = ("base-branch", "head-branch")
GROUPS = ("any", "all")


def labeler_globs(label, rules, v5_format, errors):
    """Collect the file globs of a label, checking the rules use the labeler version's format."""
    globs = []

    def bad():
        errors.append(f".github/labeler.yml: label `{label}` doesn't use the format of the labeler action in use")

    def walk(rule):
        if isinstance(rule, list):
            for item in rule:
                walk(item)
        elif isinstance(rule, str) and not v5_format:
            globs.append(rule)
        elif isinstance(rule, dict) and v5_format:
            for key, value in rule.items():
                if key in GROUPS:
                    walk(value)
                elif key == "changed-files":
                    for matcher in value:
                        for patterns in matcher.values():
                            globs.extend([patterns] if isinstance(patterns, str) else patterns)
                elif key not in BRANCH_RULES:
                    bad()
        elif isinstance(rule, dict) and not v5_format and set(rule) <= set(GROUPS):
            for value in rule.values():
                walk(value)
        else:
            bad()

    walk(rules)
    return globs


def check_labeler(files, errors):
    labeler = ROOT / ".github" / "labeler.yml"
    if not labeler.exists():
        return
    v5_format = (labeler_major_version() or 0) >= 5
    config = load_yaml(labeler)
    for label, rules in config.items():
        globs = labeler_globs(label, rules, v5_format, errors)
        for pattern in globs:
            positive = pattern[1:] if pattern.startswith("!") else pattern
            if not any(gh_glob_to_regex(positive).match(f) for f in files):
                errors.append(f".github/labeler.yml: `{label}` glob `{pattern}` matches no file")
        # A label that points at a module directory must cover that module's main sources.
        # Read the module directories from the globs, as label names don't always equal them
        # (e.g. `modules/postgres` labels modules/postgresql).
        module_dirs = {m.group(1) for g in globs for m in [re.match(r"!?modules/([\w-]+)/", g)] if m}
        for module_dir in sorted(module_dirs):
            sources = [f for f in files if f.startswith(f"modules/{module_dir}/src/main/")]
            missed = next((f for f in sources if not matches(globs, f)), None)
            if missed:
                errors.append(f".github/labeler.yml: `{label}` globs don't match the module's sources, e.g. {missed}")


PINNED = re.compile(r"uses:\s*([\w.-]+/[\w.-]+)(?:/[^@\s]*)?@([0-9a-f]{40})\s*#\s*(v?\d[\w.-]*)")


def check_pinned_versions(path, text, errors):
    for number, line in enumerate(text.splitlines(), start=1):
        match = PINNED.search(line)
        if not match:
            continue
        repo, sha, tag = match.groups()
        refs = subprocess.run(
            ["git", "ls-remote", "--tags", f"https://github.com/{repo}", f"refs/tags/{tag}", f"refs/tags/{tag}^{{}}"],
            capture_output=True,
            text=True,
        )
        if refs.returncode != 0:
            errors.append(f"{path}:{number}: could not list tags of {repo}: {refs.stderr.strip()}")
            continue
        shas = {ref.split()[0] for ref in refs.stdout.splitlines()}
        if not shas:
            errors.append(f"{path}:{number}: {repo} has no tag `{tag}`")
        elif sha not in shas:
            errors.append(f"{path}:{number}: {repo}@{sha[:12]} is not `{tag}` ({'/'.join(s[:12] for s in shas)})")


def main():
    online = "--online" in sys.argv[1:]
    files = tracked_files()
    errors = []
    workflow_files = sorted(WORKFLOWS.glob("*.yml")) + sorted(WORKFLOWS.glob("*.yaml"))
    for workflow_file in workflow_files:
        path = workflow_file.relative_to(ROOT)
        text = workflow_file.read_text(encoding="utf-8")
        workflow = yaml.safe_load(text)
        check_default_shell(path, workflow, errors)
        check_continue_on_error(path, text, errors)
        check_branch_filters(path, workflow, errors)
        check_path_filters(path, workflow, text, files, errors)
        check_setup_docker_host(path, workflow, errors)
        if online:
            check_pinned_versions(path, text, errors)
    for action_file in sorted(ACTIONS.glob("*/action.y*ml")):
        text = action_file.read_text(encoding="utf-8")
        check_continue_on_error(action_file.relative_to(ROOT), text, errors)
        if online:
            check_pinned_versions(action_file.relative_to(ROOT), text, errors)
    check_labeler(files, errors)

    for error in errors:
        print(f"::error::{error}")
    if errors:
        print(f"\n{len(errors)} workflow problem(s) found.", file=sys.stderr)
        return 1
    print(f"Checked {len(workflow_files)} workflows: no problems found.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
