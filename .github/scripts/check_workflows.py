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
    """Translate a GitHub Actions / minimatch glob into a regex."""
    regex = ""
    i = 0
    while i < len(pattern):
        c = pattern[i]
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


def check_continue_on_error(path, text, errors):
    for number, line in enumerate(text.splitlines(), start=1):
        if re.match(r"\s*continue-on-error\s*:", line) and "allow-continue-on-error:" not in line:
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


def check_path_filters(path, workflow, files, errors):
    build_inputs = [f for f in files if BUILD_INPUT.search(f)]
    for event, config in triggers(workflow).items():
        if not isinstance(config, dict) or "paths-ignore" not in config:
            continue
        for pattern in config["paths-ignore"]:
            regex = gh_glob_to_regex(pattern)
            skipped = [f for f in build_inputs if regex.match(f)]
            if skipped:
                errors.append(
                    f"{path}: `{event}.paths-ignore: {pattern}` skips CI for build inputs, e.g. {skipped[0]}"
                )


def check_setup_docker_host(path, workflow, errors):
    for job_name, job in (workflow.get("jobs") or {}).items():
        steps = job.get("steps") or []
        for index, step in enumerate(steps):
            if not str(step.get("uses", "")).startswith("docker/setup-docker-action@"):
                continue
            if str((step.get("with") or {}).get("set-host", "")).lower() == "true":
                continue
            step_id = step.get("id")
            later = yaml.safe_dump(steps[index + 1 :])
            if not step_id or f"steps.{step_id}.outputs.sock" not in later.replace(" ", ""):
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


def check_labeler(files, errors):
    labeler = ROOT / ".github" / "labeler.yml"
    if not labeler.exists():
        return
    v5_format = (labeler_major_version() or 0) >= 5
    config = load_yaml(labeler)
    for label, rules in config.items():
        globs = []
        for rule in [rules] if isinstance(rules, str) else rules:
            if isinstance(rule, str) and not v5_format:
                globs.append(rule)
            elif isinstance(rule, dict) and "changed-files" in rule:
                for matcher in rule["changed-files"]:
                    for patterns in matcher.values():
                        globs.extend([patterns] if isinstance(patterns, str) else patterns)
            else:
                errors.append(f".github/labeler.yml: label `{label}` doesn't use the format of the labeler action in use")
        for pattern in globs:
            if not any(gh_glob_to_regex(pattern).match(f) for f in files):
                errors.append(f".github/labeler.yml: `{label}` glob `{pattern}` matches no file")
        module = re.fullmatch(r"modules/([\w-]+)", str(label))
        if module:
            source = next((f for f in files if f.startswith(f"modules/{module.group(1)}/src/main/")), None)
            if source and not any(gh_glob_to_regex(p).match(source) for p in globs):
                errors.append(f".github/labeler.yml: `{label}` globs don't match the module's sources, e.g. {source}")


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
        check_path_filters(path, workflow, files, errors)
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
