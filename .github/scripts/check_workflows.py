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
BUILD_INPUT = re.compile(r"(^|/)src/|\.gradle(\.kts)?$|(^|/)gradle\.properties$|(^|/)gradle/|^buildSrc/|(^|/)gradlew(\.bat)?$")


def tracked_files():
    out = subprocess.run(["git", "ls-files"], cwd=ROOT, check=True, capture_output=True, text=True).stdout
    return out.splitlines()


def gh_glob_to_regex(pattern, actions=False):
    """Translate a glob (without a leading `!`) into a regex.

    Supports `**`, `*`, `?` and bracket classes such as `[a-z]` or `[!a-z]`. With `actions=True` it
    follows GitHub Actions filter patterns, where `?` and `+` mean zero-or-one and one-or-more of
    the preceding character; otherwise (labeler, minimatch) `?` matches one character and `+` is literal.
    """
    regex = ""
    last = ""  # the regex of the preceding character, for Actions quantifiers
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
                last = f"[{'^' if negate else ''}{body}]"
                regex += last
                i = end + 1
                continue
        if actions and c in "?+" and last:
            regex += c
            last = ""
            i += 1
            continue
        if pattern.startswith("**/", i):
            regex += "(?:.*/)?"
            last = ""
            i += 3
            continue
        if pattern.startswith("**", i):
            regex += ".*"
            last = ""
            i += 2
            continue
        if c == "*":
            regex += "[^/]*"
            last = ""
        elif c == "?":
            last = "[^/]"
            regex += last
        else:
            last = re.escape(c)
            regex += last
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


def pipefail_shell(shell):
    """`bash` runs as `bash -eo pipefail {0}`; a custom shell string must ask for errexit and pipefail itself."""
    shell = str(shell)
    if shell == "bash":
        return True
    if not shell.startswith("bash"):
        return False
    # the options themselves, e.g. `-eo pipefail`, `-e -o=pipefail`, `-o errexit -o pipefail`; not just the words
    pipefail = re.search(r"(?:^|\s)-[A-Za-z]*o(?:\s+|=)pipefail\b", shell)
    errexit = re.search(r"(?:^|\s)-[A-Za-z]*e[A-Za-z]*(?:\s|$)", shell) or re.search(
        r"(?:^|\s)-[A-Za-z]*o(?:\s+|=)errexit\b", shell
    )
    return pipefail is not None and errexit is not None


def check_default_shell(path, workflow, errors):
    workflow_shell = ((workflow.get("defaults") or {}).get("run") or {}).get("shell")
    for job_name, job in (workflow.get("jobs") or {}).items():
        runs_on = str(job.get("runs-on", ""))
        # Windows runners default to PowerShell, which has no pipefail problem. This repository's
        # unlabelled self-hosted runners are Windows (ci-windows.yml); a self-hosted job labelled
        # linux/ubuntu/macos is checked.
        if re.search(r"windows", runs_on, re.I) or (
            "self-hosted" in runs_on and not re.search(r"linux|ubuntu|macos", runs_on, re.I)
        ):
            continue
        job_shell = ((job.get("defaults") or {}).get("run") or {}).get("shell", workflow_shell)
        for step in job.get("steps") or []:
            if "run" in step and not pipefail_shell(step.get("shell", job_shell)):
                errors.append(
                    f"{path}: job `{job_name}` has `run` steps that don't run with `bash -o pipefail`. Add "
                    f"`defaults: run: shell: bash` to the workflow (and don't override it with another shell)"
                )
                break


def matches(patterns, file, actions=False):
    """Ordered match like GitHub's `paths` filter and the labeler: a later `!pattern` excludes again."""
    matched = False
    for pattern in patterns:
        negated = pattern.startswith("!")
        if gh_glob_to_regex(pattern[1:] if negated else pattern, actions).match(file):
            matched = not negated
    return matched


def check_continue_on_error(path, text, errors):
    for number, line in enumerate(text.splitlines(), start=1):
        # The key may follow a `- ` list marker when it's the first key of a step.
        if re.match(r"\s*(?:-\s+)?continue-on-error\s*:", line) and not re.search(r"allow-continue-on-error:\s*\S", line):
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


GRADLE_RUN = re.compile(r"(^|[\s/;&|(])gradlew?\b")


def local_action_runs(uses, seen=None):
    """The `run` scripts of a local composite action (`uses: ./.github/actions/...`), including those
    of the local actions it uses in turn."""
    uses = str(uses)
    seen = set() if seen is None else seen
    if not uses.startswith("./") or uses in seen:
        return []
    seen.add(uses)
    for name in ("action.yml", "action.yaml"):
        action_file = ROOT / uses[2:] / name
        if action_file.is_file():
            steps = ((load_yaml(action_file) or {}).get("runs") or {}).get("steps") or []
            scripts = []
            for step in steps:
                scripts.append(str(step.get("run", "")))
                scripts.extend(local_action_runs(step.get("uses", ""), seen))
            return scripts
    return []


def strip_comments(script):
    """Drop shell comments: a `#` at the start of a word, outside quotes."""
    lines, quote = [], None
    for line in script.splitlines():
        # A quoted string can span lines, so the quote state carries over.
        escaped, kept = False, []
        for index, char in enumerate(line):
            if escaped:
                escaped = False
            elif char == "\\" and quote != "'":
                escaped = True
            elif quote:
                if char == quote:
                    quote = None
            elif char in "'\"":
                quote = char
            elif char == "#" and (index == 0 or line[index - 1].isspace()):
                break
            kept.append(char)
        lines.append("".join(kept))
    return "\n".join(lines)


def step_runs_gradle(step):
    scripts = [str(step.get("run", ""))] + local_action_runs(step.get("uses", ""))
    return any(GRADLE_RUN.search(script) for script in scripts)


def runs_gradle(workflow):
    return any(
        step_runs_gradle(step) for job in (workflow.get("jobs") or {}).values() for step in job.get("steps") or []
    )


def check_path_filters(path, workflow, files, errors):
    build_inputs = [f for f in files if BUILD_INPUT.search(f)]
    runs_build = runs_gradle(workflow)
    for event, config in triggers(workflow).items():
        if not isinstance(config, dict):
            continue
        ignored = config.get("paths-ignore") or []
        # ordered, like GitHub: a later `!pattern` re-includes a file
        skipped = [f for f in build_inputs if matches(ignored, f, actions=True)]
        if skipped:
            errors.append(f"{path}: `{event}.paths-ignore` skips CI for build inputs, e.g. {skipped[0]}")
        if runs_build and "paths" in config:
            skipped = [f for f in build_inputs if not matches(config["paths"], f, actions=True)]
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
            later = steps[index + 1 :]
            # The socket must reach every later Gradle step as DOCKER_HOST: through the job's env, that
            # step's env or command line, or an export to $GITHUB_ENV in an earlier step. Any other
            # mention (e.g. an echo or a diagnostic step's env) doesn't count.
            in_job_env = re.search(sock, str((job.get("env") or {}).get("DOCKER_HOST", "")))
            exported = False
            for later_index, later_step in enumerate(later):
                if step_runs_gradle(later_step) and not (
                    in_job_env or exported or step_passes_docker_host(later_step, sock)
                ):
                    name = later_step.get("name") or f"#{index + later_index + 2}"
                    errors.append(
                        f"{path}: job `{job_name}` installs Docker with docker/setup-docker-action but neither "
                        f"sets `set-host: true` nor passes `steps.<id>.outputs.sock` as DOCKER_HOST to the Gradle "
                        f"step `{name}`, so its tests silently use the runner's default daemon"
                    )
                exported = exported or exports_docker_host(str(later_step.get("run", "")), sock)
            if not any(step_runs_gradle(s) for s in later) and not (in_job_env or exported):
                errors.append(
                    f"{path}: job `{job_name}` installs Docker with docker/setup-docker-action but neither sets "
                    f"`set-host: true` nor passes `steps.<id>.outputs.sock` on as DOCKER_HOST, so later steps "
                    f"silently use the runner's default daemon"
                )


def step_passes_docker_host(step, sock):
    """Whether a step sets DOCKER_HOST=<socket> in its env or at the start of its Gradle command."""
    if re.search(sock, str((step.get("env") or {}).get("DOCKER_HOST", ""))):
        return True
    # the assignment must start a command, not sit inside an argument
    return bool(
        re.search(
            r"(?:^|[;&|(])[ \t]*DOCKER_HOST=[\"']?" + sock + r"[\"']?\s+\S*gradlew?\b",
            strip_comments(str(step.get("run", ""))),
            re.M,
        )
    )


def exports_docker_host(script, sock):
    """Whether a shell script writes DOCKER_HOST=<socket> to $GITHUB_ENV (echo or printf)."""
    for line in strip_comments(script).splitlines():
        if not re.search(r">>\s*[\"']?\$\{?GITHUB_ENV\b", line):
            continue
        # the written line must start with the assignment: `echo "DOCKER_HOST=..."` or `printf "DOCKER_HOST=%s\n" ...`
        emitted = r"\b(?:echo|printf)(?:\s+-\w+)*\s+[\"']?DOCKER_HOST="
        if re.search(emitted + sock, line):
            return True
        if re.search(emitted + "%s", line) and re.search(sock, line):
            return True
    return False


def labeler_major_version():
    for workflow_file in WORKFLOWS.glob("*.y*ml"):
        # `@v7`, or a pinned SHA with its version in a comment (`@<sha> # v7.0.1`)
        # Only active steps: a commented-out `uses:` line doesn't count.
        text = workflow_file.read_text(encoding="utf-8")
        for match in re.finditer(
            r"(?:^[ \t]*(?:-[ \t]+)?|[{,][ \t]*)uses:[ \t]*actions/labeler@(?:v(\d+)|[0-9a-f]{40}[ \t]+#[ \t]*v(\d+))",
            text,
            re.M,
        ):
            # skip references inside a comment, e.g. `# steps: [{uses: actions/labeler@v4}]`
            if "#" in text[text.rfind("\n", 0, match.start()) + 1 : match.start()]:
                continue
            return int(match.group(1) or match.group(2))
    return None


BRANCH_RULES = ("base-branch", "head-branch")
# https://github.com/actions/labeler#match-object
FILE_MATCHERS = ("any-glob-to-any-file", "any-glob-to-all-files", "all-globs-to-any-file", "all-globs-to-all-files")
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
                    for matcher in value if isinstance(value, list) else [value]:
                        if not isinstance(matcher, dict):
                            bad()
                            continue
                        for matcher_key, patterns in matcher.items():
                            if matcher_key not in FILE_MATCHERS:
                                errors.append(
                                    f".github/labeler.yml: label `{label}` uses unknown matcher `{matcher_key}`"
                                )
                            patterns = [patterns] if isinstance(patterns, str) else patterns
                            if not isinstance(patterns, list) or not all(isinstance(p, str) for p in patterns):
                                bad()
                                continue
                            globs.extend(patterns)
                elif key not in BRANCH_RULES:
                    bad()
        elif isinstance(rule, dict) and not v5_format and set(rule) <= set(GROUPS):
            for value in rule.values():
                walk(value)
        else:
            bad()

    if v5_format and not isinstance(rules, list):
        bad()  # v5+ requires a list of match objects per label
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
        # A label named after an existing module keeps covering it even if its globs move elsewhere.
        named = re.fullmatch(r"modules/([\w-]+)", str(label))
        if named and (ROOT / "modules" / named.group(1)).is_dir():
            module_dirs.add(named.group(1))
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
