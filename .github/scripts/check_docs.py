#!/usr/bin/env python3
"""Checks for the documentation that `mkdocs build --strict` does not cover.

Each check here exists because the matching mistake reached `main` before:

* codeinclude snippets whose `inside_block:`/`block:` marker is missing or was
  renamed. The codeinclude plugin silently renders the WHOLE file when a
  marker is not found, so the page builds fine but shows the wrong code
  (e.g. #10268, and the OpenFGA, Ollama and Neo4j docs fixes).
* `lines:` selectors, which go stale when the file changes. The JUnit 5 page's
  "Shared Container" snippet pointed past the end of its file and was silently
  dropped from the site.
* Maven/Gradle coordinates that don't match a published artifact, e.g. the
  pre-2.0 `org.testcontainers:junit-jupiter` (#11112, #11121, #11838).
* Module pages without a dependency snippet (#10605) or with one for a
  different module (#7398).
* Links to `github.com/testcontainers/testcontainers-java/tree/main/...` that
  point to a path that doesn't exist, or to the old `master` branch (#6079).
* Pages that exist but are not reachable from the `nav` in mkdocs.yml (#7806).
* Pages that still describe the JUnit 4 rule API (`@Rule`, `@ClassRule`) or JUnit 4
  integration after 2.0 removed it (the docs fixes of 2026-03-25 for the JUnit 5,
  HiveMQ, Vault and Neo4j pages).
* codeinclude snippets taken from code the build no longer compiles, which goes
  stale silently (the JUnit 4 examples that kept feeding the docs after #10805).

Run from the repository root: `python3 .github/scripts/check_docs.py`.
"""

import re
import sys
from pathlib import Path

try:
    import mkdocs.config.config_options  # noqa: F401 (the plugin module needs it loaded)
    import yaml
    from codeinclude.plugin import RE_SNIPPET
    from codeinclude.resolver import select
except ImportError:  # pragma: no cover
    sys.exit("mkdocs and mkdocs-codeinclude-plugin are required: pip install -r requirements.txt")

ROOT = Path(__file__).resolve().parents[2]
DOCS = ROOT / "docs"

# Pages that may mention JUnit 4, to explain how to use Testcontainers without its old integration.
PAGES_ABOUT_JUNIT_4 = {"test_framework_integration/junit_4.md"}
JUNIT_4_RULE = re.compile(r"@(?:org\.junit\.)?(?:Class)?Rule\b")
JUNIT_4 = re.compile(r"\bJUnit[ -]?4(?!\d)", re.I)
SOURCE_SUFFIXES = (".java", ".kt", ".groovy")

# Projects that exist in the build but are never published.
UNPUBLISHED_MODULES = {"jdbc-test"}

# Pages that are intentionally not in the nav.
PAGES_NOT_IN_NAV = {"jitpack_dependencies.md"}

# Module pages that document several artifacts or none on purpose.
MODULE_PAGES_WITHOUT_OWN_ARTIFACT = {
    "modules/databases/index.md",
    "modules/databases/jdbc.md",
}

# Module pages whose file name differs from the artifact they document
# (page path relative to docs/ -> artifact names, any of which is fine).
MODULE_PAGE_ARTIFACTS = {
    "modules/databases/oraclefree.md": {"testcontainers-oracle-free"},
    "modules/databases/oraclexe.md": {"testcontainers-oracle-xe"},
    "modules/databases/postgres.md": {"testcontainers-postgresql"},
    "modules/webdriver_containers.md": {"testcontainers-selenium"},
    # Features that ship in the core artifact.
    "modules/docker_compose.md": {"testcontainers"},
    "modules/docker_mcp_gateway.md": {"testcontainers"},
    "modules/docker_model_runner.md": {"testcontainers"},
}

CODEINCLUDE_BLOCK = re.compile(r"<!--codeinclude-->(.*?)<!--/codeinclude-->", re.S)
# The plugin's own snippet pattern, so selectors wrapped onto the next line are seen too.
SNIPPET = re.compile(RE_SNIPPET)
SELECTOR_KEYS = ("lines", "block", "inside_block")
REPO_LINK = re.compile(r"https://github\.com/testcontainers/testcontainers-java/(?:tree|blob)/([\w.-]+)/([^)\s>\"'`]*)")
GRADLE_COORD = re.compile(r"""['"]org\.testcontainers:([A-Za-z0-9_.-]+)(?::[^'"]*)?['"]""")
MAVEN_DEP = re.compile(
    r"<groupId>\s*org\.testcontainers\s*</groupId>\s*<artifactId>\s*([A-Za-z0-9_.-]+)\s*</artifactId>"
)


def published_artifacts():
    # Derive module artifact names the same way settings.gradle derives project names,
    # so that a future rename can't leave this check behind.
    settings = (ROOT / "settings.gradle").read_text(encoding="utf-8")
    match = re.search(r"""include\s*\(?\s*(?:["']([\w-]*)\$\{dir\.name\}["']|dir\.name)""", settings)
    if match is None:
        sys.exit("Could not find how settings.gradle names module projects")
    prefix = match.group(1) or ""
    artifacts = {"testcontainers", "testcontainers-bom"}
    for module_dir in (ROOT / "modules").iterdir():
        if module_dir.is_dir() and module_dir.name not in UNPUBLISHED_MODULES:
            artifacts.add(prefix + module_dir.name)
    return artifacts


def snippet_params(raw):
    """Parse the selector tokens the way the plugin does (`key:value` pairs)."""
    params = {}
    for token in (raw or "").split():
        key, _, value = token.partition(":")
        params[key] = value
    return params


def check_codeincludes(md_file, text, errors):
    opening, closing = text.count("<!--codeinclude-->"), text.count("<!--/codeinclude-->")
    # Each delimiter must belong to a complete block; equal counts can still be out of order.
    if not opening == closing == len(CODEINCLUDE_BLOCK.findall(text)):
        errors.append(
            f"{md_file.relative_to(ROOT)}: {opening} `<!--codeinclude-->` but {closing} `<!--/codeinclude-->`, or they are out of "
            f"order, so the plugin skips the unmatched block"
        )
    for block in CODEINCLUDE_BLOCK.finditer(text):
        body = block.group(1)
        # The plugin silently drops whatever its pattern can't parse: a link whose selector it
        # doesn't accept (for example `lines:1-3,5-6`, whose comma isn't allowed) or a selector
        # wrapped onto the next line that it can't attach to the link. So anything in the block
        # outside the entries the plugin parses is an error.
        leftover = body
        for match in SNIPPET.finditer(body):
            start, end = match.span()
            leftover = leftover[:start] + " " * (end - start) + leftover[end:]
        for stray in re.finditer(r"\S[^\n]*", leftover):
            line = text.count("\n", 0, block.start(1) + stray.start()) + 1
            errors.append(
                f"{md_file.relative_to(ROOT)}:{line}: `{stray.group(0).strip()}` in a codeinclude block can't be "
                f"parsed by the codeinclude plugin and would be dropped from the page"
            )
        for snippet in SNIPPET.finditer(body):
            path = snippet.group("filename")
            target = (md_file.parent / path).resolve()
            where = f"{md_file.relative_to(ROOT)}: [{snippet.group('title')}]({path})"
            if not target.is_file():
                errors.append(f"{where}: file does not exist")
                continue
            params = snippet_params(snippet.group("params"))
            empty = [k for k in SELECTOR_KEYS if k in params and not params[k]]
            if empty:
                errors.append(f"{where}: `{empty[0]}:` has no value, so the whole file would be rendered")
                continue
            if "lines" in params:
                errors.append(
                    f"{where}: `lines:` selectors break silently when the file is edited or reformatted. "
                    f"Use `inside_block:` with a `// name {{` ... `// }}` marker instead"
                )
                continue
            selectors = {k: v for k, v in params.items() if k in ("block", "inside_block")}
            if not selectors:
                continue
            # Use the plugin's own resolver so this check can't drift from what gets rendered.
            # When the selector matches nothing, the plugin falls back to the whole file. Pad the
            # source with trailing blank lines, which no block can contain, so that a block that
            # legitimately spans the whole file is not mistaken for that fallback.
            source = target.read_text(encoding="utf-8") + "\n\n\n"
            if select(source, **selectors) == source:
                selector = " ".join(f"{k}:{v}" for k, v in selectors.items())
                errors.append(
                    f"{where}: `{selector}` selects nothing in {target.relative_to(ROOT)}, so the whole file "
                    f"would be rendered. Is the `// name {{` ... `// }}` marker missing or renamed?"
                )


def check_repo_links(md_file, text, errors):
    for match in REPO_LINK.finditer(text):
        ref, path = match.group(1), re.split(r"[#?]", match.group(2))[0].rstrip("/")
        line = text.count("\n", 0, match.start()) + 1
        if ref != "main":
            errors.append(f"{md_file.relative_to(ROOT)}:{line}: link to {match.group(0)} should point to the main branch")
        elif path and not (ROOT / path).exists():
            errors.append(f"{md_file.relative_to(ROOT)}:{line}: link to {match.group(0)} points to a path missing on main")


def check_coordinates(md_file, text, artifacts, errors):
    for pattern in (GRADLE_COORD, MAVEN_DEP):
        for match in pattern.finditer(text):
            artifact = match.group(1)
            if artifact not in artifacts:
                line = text.count("\n", 0, match.start()) + 1
                errors.append(
                    f"{md_file.relative_to(ROOT)}:{line}: `org.testcontainers:{artifact}` is not a published artifact"
                )


def expected_module_artifacts(rel, artifacts):
    if rel in MODULE_PAGE_ARTIFACTS:
        return MODULE_PAGE_ARTIFACTS[rel]
    name = Path(rel).stem
    return {a for a in artifacts if a == name or a.endswith("-" + name)}


def check_module_dependency_block(md_file, text, artifacts, errors):
    if DOCS not in md_file.parents:
        return
    rel = md_file.relative_to(DOCS).as_posix()
    if not rel.startswith("modules/") or rel in MODULE_PAGES_WITHOUT_OWN_ARTIFACT:
        return
    declared = {m.group(1) for p in (GRADLE_COORD, MAVEN_DEP) for m in p.finditer(text)}
    expected = expected_module_artifacts(rel, artifacts)
    if not expected:
        errors.append(
            f"{md_file.relative_to(ROOT)}: no published artifact is named after this page. "
            f"Add it to MODULE_PAGE_ARTIFACTS in {Path(__file__).relative_to(ROOT)}"
        )
    elif not declared & expected:
        errors.append(
            f"{md_file.relative_to(ROOT)}: module page has no Gradle/Maven dependency snippet for "
            f"{' or '.join(sorted('org.testcontainers:' + a for a in expected))}"
        )


def nav_pages(mkdocs_yml):
    class Loader(yaml.SafeLoader):
        pass

    # mkdocs.yml may use custom tags such as !!python/name; they don't matter for the nav.
    Loader.add_multi_constructor("", lambda loader, suffix, node: None)
    pages = set()

    def walk(entry):
        if isinstance(entry, str):
            pages.add(entry)
        elif isinstance(entry, list):
            for item in entry:
                walk(item)
        elif isinstance(entry, dict):
            for value in entry.values():
                walk(value)

    walk(yaml.load(mkdocs_yml, Loader=Loader).get("nav", []))
    return {p for p in pages if p.endswith(".md")}


def check_nav(errors):
    in_nav = nav_pages((ROOT / "mkdocs.yml").read_text(encoding="utf-8"))
    for md_file in sorted(DOCS.rglob("*.md")):
        rel = md_file.relative_to(DOCS).as_posix()
        if rel.startswith(("examples/", "theme/")) or rel in PAGES_NOT_IN_NAV:
            continue
        if rel not in in_nav:
            errors.append(f"docs/{rel}: page is not listed in the nav of mkdocs.yml")
    for rel in sorted(in_nav):
        if not (DOCS / rel).is_file():
            errors.append(f"mkdocs.yml: nav entry {rel} does not exist")


def check_junit4(md_file, text, errors):
    rel = md_file.relative_to(ROOT).as_posix()
    for number, line in enumerate(text.splitlines(), start=1):
        if JUNIT_4_RULE.search(line):
            errors.append(
                f"{rel}:{number}: JUnit 4 rules (`@Rule`/`@ClassRule`) aren't supported since 2.0. "
                f"Show the JUnit 5 extension (`@Container`) or manual lifecycle control instead"
            )
        elif JUNIT_4.search(line) and rel not in {f"docs/{page}" for page in PAGES_ABOUT_JUNIT_4}:
            errors.append(
                f"{rel}:{number}: Testcontainers has no JUnit 4 integration since 2.0. Only "
                f"{', '.join(sorted(PAGES_ABOUT_JUNIT_4))} should talk about JUnit 4"
            )


def built_projects():
    """Directories of the Gradle projects that the main build and the examples build compile."""
    projects = {ROOT, ROOT / "core", ROOT / "examples"}
    projects.update(path for path in (ROOT / "modules").iterdir() if path.is_dir())
    for settings, base in ((ROOT / "settings.gradle", ROOT), (ROOT / "examples" / "settings.gradle", ROOT / "examples")):
        for name in re.findall(r"""^\s*include\s*\(?\s*['"]:?([\w:.-]+)['"]""", settings.read_text(encoding="utf-8"), re.M):
            projects.add(base / name.replace(":", "/"))
    return projects


def check_snippet_sources_are_built(md_file, text, projects, errors):
    for block in CODEINCLUDE_BLOCK.finditer(text):
        for snippet in SNIPPET.finditer(block.group(1)):
            target = (md_file.parent / snippet.group("filename")).resolve()
            if target.suffix not in SOURCE_SUFFIXES or not target.is_file():
                continue
            project = next((p for p in target.parents if (p / "build.gradle").is_file() or (p / "build.gradle.kts").is_file()), None)
            selectors = {
                k: v for k, v in snippet_params(snippet.group("params")).items() if k in ("block", "inside_block") and v
            }
            source = target.read_text(encoding="utf-8")
            if JUNIT_4_RULE.search(select(source, **selectors) if selectors else source):
                errors.append(
                    f"{md_file.relative_to(ROOT)}: [{snippet.group('title')}]({snippet.group('filename')}) comes from "
                    f"code that uses JUnit 4 rules (`@Rule`/`@ClassRule`), which aren't supported since 2.0"
                )
            if project not in projects:
                errors.append(
                    f"{md_file.relative_to(ROOT)}: [{snippet.group('title')}]({snippet.group('filename')}) comes from "
                    f"{(project or target).relative_to(ROOT)}, which neither settings.gradle nor examples/settings.gradle "
                    f"includes, so the snippet is never compiled"
                )


def main():
    artifacts = published_artifacts()
    projects = built_projects()
    errors = []
    md_files = [p for p in sorted(DOCS.rglob("*.md")) if not {"build", "node_modules"} & set(p.relative_to(DOCS).parts)]
    md_files.append(ROOT / "README.md")
    for md_file in md_files:
        text = md_file.read_text(encoding="utf-8")
        check_codeincludes(md_file, text, errors)
        check_coordinates(md_file, text, artifacts, errors)
        check_repo_links(md_file, text, errors)
        check_module_dependency_block(md_file, text, artifacts, errors)
        check_junit4(md_file, text, errors)
        check_snippet_sources_are_built(md_file, text, projects, errors)
    check_nav(errors)

    for error in errors:
        print(f"::error::{error}")
    if errors:
        print(f"\n{len(errors)} documentation problem(s) found.", file=sys.stderr)
        return 1
    print(f"Checked {len(md_files)} pages: no problems found.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
