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

Run from the repository root: `python3 .github/scripts/check_docs.py`.
"""

import re
import sys
from pathlib import Path

try:
    from codeinclude.resolver import select
except ImportError:  # pragma: no cover
    sys.exit("mkdocs-codeinclude-plugin is required: pip install -r requirements.txt")

ROOT = Path(__file__).resolve().parents[2]
DOCS = ROOT / "docs"

# Projects that exist in the build but are never published.
UNPUBLISHED_MODULES = {"jdbc-test"}

# Pages that are intentionally not in the nav.
PAGES_NOT_IN_NAV = {"jitpack_dependencies.md"}

# Module pages that document several artifacts or none on purpose.
MODULE_PAGES_WITHOUT_OWN_ARTIFACT = {
    "modules/databases/index.md",
    "modules/databases/jdbc.md",
}

CODEINCLUDE_BLOCK = re.compile(r"<!--codeinclude-->(.*?)<!--/codeinclude-->", re.S)
SNIPPET = re.compile(r"^\s*\[(?P<title>[^\]]*)\]\((?P<path>[^)]+)\)(?P<params>.*)$", re.M)
PARAM = re.compile(r"(\w+):(\S+)")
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


def check_codeincludes(md_file, text, errors):
    for block in CODEINCLUDE_BLOCK.finditer(text):
        for snippet in SNIPPET.finditer(block.group(1)):
            target = (md_file.parent / snippet.group("path")).resolve()
            where = f"{md_file.relative_to(ROOT)}: [{snippet.group('title')}]({snippet.group('path')})"
            if not target.is_file():
                errors.append(f"{where}: file does not exist")
                continue
            params = dict(PARAM.findall(snippet.group("params")))
            if "lines" in params:
                errors.append(
                    f"{where}: `lines:` selectors break silently when the file is edited or reformatted. "
                    f"Use `inside_block:` with a `// name {{` ... `// }}` marker instead"
                )
                continue
            selectors = {k: v for k, v in params.items() if k in ("block", "inside_block")}
            if not selectors:
                continue
            source = target.read_text(encoding="utf-8")
            # Use the plugin's own resolver so this check can't drift from what gets rendered.
            # When the selector matches nothing, the plugin falls back to the whole file.
            if select(source, **selectors) == source:
                selector = " ".join(f"{k}:{v}" for k, v in selectors.items())
                errors.append(
                    f"{where}: `{selector}` selects nothing in {target.relative_to(ROOT)}, so the whole file "
                    f"would be rendered. Is the `// name {{` ... `// }}` marker missing or renamed?"
                )


def check_repo_links(md_file, text, errors):
    for match in REPO_LINK.finditer(text):
        ref, path = match.group(1), match.group(2).split("#")[0].rstrip("/")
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


def check_module_dependency_block(md_file, text, artifacts, errors):
    if DOCS not in md_file.parents:
        return
    rel = md_file.relative_to(DOCS).as_posix()
    if not rel.startswith("modules/") or rel in MODULE_PAGES_WITHOUT_OWN_ARTIFACT:
        return
    declared = {m.group(1) for p in (GRADLE_COORD, MAVEN_DEP) for m in p.finditer(text)}
    if not declared & (artifacts - {"testcontainers-bom"}):
        errors.append(
            f"{md_file.relative_to(ROOT)}: module page has no Gradle/Maven dependency snippet "
            f"(`org.testcontainers:testcontainers-<module>`) telling users which artifact to add"
        )


def nav_pages(mkdocs_yml):
    # mkdocs.yml uses custom tags, so avoid a YAML dependency and pick the page paths out directly.
    return set(re.findall(r"([\w./-]+\.md)\s*$", mkdocs_yml, re.M))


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


def main():
    artifacts = published_artifacts()
    errors = []
    md_files = sorted(DOCS.rglob("*.md")) + [ROOT / "README.md"]
    for md_file in md_files:
        text = md_file.read_text(encoding="utf-8")
        check_codeincludes(md_file, text, errors)
        check_coordinates(md_file, text, artifacts, errors)
        check_repo_links(md_file, text, errors)
        check_module_dependency_block(md_file, text, artifacts, errors)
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
