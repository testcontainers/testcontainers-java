#!/usr/bin/env python3
"""Rewrites the image tags in a module's tests to the newest upstream release.

Used by .github/workflows/image-canary.yml to run module tests against the
newest images. Module tests pin image tags, so when an upstream release breaks
a module, users notice first. That was the most common kind of module bug
(Solr 9.7 and 10.1, CockroachDB 22.1, Elasticsearch 8.3, MySQL 8.3 and 9.3,
Couchbase 7.6, k3s 1.25, Confluent 7.4 KRaft, MongoDB 6, ...).

The tags are rewritten in the test sources, not substituted at runtime,
because many containers configure themselves from the tag they are given
(`SolrContainer` for 8.x vs 9.x, for example).

Only the newest pinned version of each image is rewritten: older versions
pinned next to it are what those tests are about. A tag is only replaced by a
newer tag of the same shape: the same text around
the version number and the same number of version components. `9.6.1-slim`
becomes the newest `X.Y.Z-slim`, never a release candidate or another variant.
Tags without a version number are left alone, and so are the images
Testcontainers itself runs.

Image references are found in string literals, `parse("repo").withTag("tag")`
(also split over lines), `IMAGE_CONSTANT.withTag("tag")`, `.withTag(VERSION)` with
`VERSION = "tag"` in the same file, `jdbc:tc:<database>:<tag>` URLs, Dockerfile
`FROM` lines and Compose `image:` lines. When a tag is rewritten, string literals in
the same file that equal its version (`isEqualTo("1.7.4")`) are rewritten with it,
since tests often assert the version the server reports. Mark a line with `image-check: not pulled`
(on it or the line before), or a file with `image-check: file not pulled`, when
its image names are only parsed or validated, never pulled. Those are neither
rewritten nor checked.

With --check-pinned, nothing is rewritten. Instead it checks that every pinned
image tag in main and test sources still exists upstream. Removed tags and
repositories broke the build before (vectorized/redpanda #9621, gcloud emulator
tags #12065, HiveMQ EE #6225).

Usage: bump_test_images.py <module directory>...
       bump_test_images.py --check-pinned <directory>...
"""

import bisect
import json
import re
import socket
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

# The version is a run of numbers separated by `.`, `-` or `T`, so that date-based tags such as
# MinIO's RELEASE.2025-09-07T16-13-09Z compare by their whole timestamp.
VERSIONED_TAG = re.compile(r"^(\D*?)(\d+(?:[.T-]\d+)*)(.*)$")
VERSION_SEPARATOR = re.compile(r"[.T-]")
REPO = r"(?:[a-z0-9.-]+(?::\d+)?/)?[a-z0-9._/-]+"
TAG = r"[A-Za-z0-9._-]+"
# Each pattern captures (image, tag) and every other part of the match, so it can be rewritten.
IMAGE_PATTERNS = [
    # "repo:tag" or "registry/repo:tag" string literals
    re.compile(r'(")(%s):(%s)(")' % (REPO, TAG)),
    # parse("repo").withTag("tag")
    re.compile(r'(parse\(")(%s)("\)\s*\.withTag\(")(%s)(")' % (REPO, TAG)),
    # FROM repo:tag in Dockerfiles, image: repo:tag in Compose files
    re.compile(r'(^\s*FROM\s+(?:--platform=\S+\s+)?)(%s):(%s)(\s|$)' % (REPO, TAG), re.M),
    re.compile(r'(^\s*image:\s*["\']?)(%s):(%s)(["\']?\s*(?:#.*)?$)' % (REPO, TAG), re.M),
]
# jdbc:tc:<database>:<tag>:// URLs pull the image of that database's provider.
JDBC_URL = re.compile(r"(jdbc:tc:)([a-z0-9]+)(:)(%s?)(?=:)" % TAG)
# r2dbc:tc:postgresql:///db?TC_IMAGE_TAG=16.1
R2DBC_URL = re.compile(r"(r2dbc:tc:)([a-z0-9]+)(:[^\"\s?]*\?(?:[^\"\s]*&)?TC_IMAGE_TAG=)(%s)" % TAG)
R2DBC_IMAGES = {
    "clickhouse": "clickhouse/clickhouse-server",
    "mariadb": "mariadb",
    "mysql": "mysql",
    "postgresql": "postgres",
    "sqlserver": "mcr.microsoft.com/mssql/server",
}
JDBC_IMAGES = {
    "cockroach": "cockroachdb/cockroach",
    "cratedb": "crate",
    "mariadb": "mariadb",
    "mysql": "mysql",
    "oracle": "gvenzl/oracle-xe",
    "pgvector": "pgvector/pgvector",
    "postgis": "postgis/postgis",
    "postgresql": "postgres",
    "presto": "ghcr.io/trinodb/presto",
    "sqlserver": "mcr.microsoft.com/mssql/server",
    "timescaledb": "timescale/timescaledb",
    "timeplus": "timeplus/timeplusd",
    "trino": "trinodb/trino",
}
# IMAGE = DockerImageName.parse("repo"), used elsewhere as IMAGE.withTag("tag")
IMAGE_CONSTANT = re.compile(r'(\w+)\s*=\s*DockerImageName\s*\.parse\("(%s)(?::%s)?"\)\s*;' % (REPO, TAG))
CONSTANT_WITH_TAG = re.compile(r'((?:(\w+)\.)?(\w+)\.withTag\(")(%s)(")' % TAG)
# VERSION = "tag", used as parse("repo").withTag(VERSION) or IMAGE.withTag(VERSION)
TAG_CONSTANT = re.compile(r'\b(\w+)\s*=\s*"(%s)"\s*;' % TAG)
WITH_TAG_CONSTANT = re.compile(
    r'(?:parse\("(%s)"\)|(?:\b(\w+)\.)?\b(\w+))\s*\.withTag\(\s*(?:(\w+)\.)?([A-Za-z_]\w*)\s*\)' % REPO
)
SKIPPED_REPOSITORIES = re.compile(r"^(docker\.io/)?testcontainers/")
# On a line or the line before it: an image name that is only validated, never pulled.
NOT_PULLED = "image-check: not pulled"
# Anywhere in a file: none of its image names are pulled (e.g. URL parsing tests).
FILE_NOT_PULLED = "image-check: file not pulled"
SOURCE_SUFFIXES = (".java", ".groovy", ".kt", ".yml", ".yaml")

_tags_cache = {}


def split_registry(image):
    first, _, rest = image.partition("/")
    if rest and ("." in first or ":" in first or first == "localhost"):
        return first, rest
    return "registry-1.docker.io", image if "/" in image else "library/" + image


class NotARegistry(Exception):
    """The name doesn't resolve to an image we can list: it's a string that only looks like
    one (a host:port, a network alias), or a private repository."""


def http_get(url, token=None):
    """Return (JSON body, headers). The body is read inside the retry loop, as it can time out too."""
    request = urllib.request.Request(url, headers={"Authorization": f"Bearer {token}"} if token else {})
    for attempt in range(3):
        try:
            with urllib.request.urlopen(request, timeout=30) as response:
                return json.loads(response.read()), response.headers
        except urllib.error.HTTPError as e:
            if e.code != 429 and e.code < 500:
                raise
            error = e
        except urllib.error.URLError as e:
            if isinstance(e.reason, socket.gaierror):
                raise NotARegistry(f"{url}: host doesn't resolve") from e
            error = e
        except (TimeoutError, ConnectionError) as e:
            error = e
        time.sleep(5 * (attempt + 1))
    raise error


def fetch_token(challenge):
    if not challenge or not challenge.startswith("Bearer "):
        raise RuntimeError(f"unsupported registry authentication: {challenge}")
    params = dict(re.findall(r'(\w+)="([^"]*)"', challenge))
    realm = params.pop("realm")
    try:
        body, _ = http_get(realm + "?" + urllib.parse.urlencode(params))
    except urllib.error.HTTPError as e:
        if e.code in (401, 403):
            raise NotARegistry(f"{realm} denies an anonymous token") from e
        raise
    return body.get("token") or body.get("access_token")


def list_tags(image):
    """Tags of an image. Failures are cached too, so each image is looked up (and retried) once."""
    if image not in _tags_cache:
        try:
            _tags_cache[image] = _list_tags(image)
        except Exception as e:
            _tags_cache[image] = e
    result = _tags_cache[image]
    if isinstance(result, Exception):
        raise result
    return result


def _list_tags(image):
    registry, repository = split_registry(image)
    url = f"https://{registry}/v2/{repository}/tags/list?n=1000"
    token, tags = None, []
    for _ in range(100):
        try:
            body, headers = http_get(url, token)
        except urllib.error.HTTPError as e:
            if e.code == 403 or (e.code == 401 and token):
                raise NotARegistry(f"{image} can't be listed anonymously") from e
            if e.code != 401:
                raise
            token = fetch_token(e.headers.get("WWW-Authenticate"))
            try:
                body, headers = http_get(url, token)
            except urllib.error.HTTPError as e2:
                if e2.code in (401, 403):
                    raise NotARegistry(f"{image} can't be listed anonymously") from e2
                raise
        tags.extend(body.get("tags") or [])
        link = re.search(r'<([^>]+)>;\s*rel="next"', headers.get("Link") or "")
        if not link:
            break
        url = urllib.parse.urljoin(f"https://{registry}", link.group(1))
    return tags


def version_key(version):
    return tuple(int(part) for part in VERSION_SEPARATOR.split(version))


def newest_of_same_shape(tag, tags):
    match = VERSIONED_TAG.match(tag)
    if not match:
        return None
    prefix, version, suffix = match.groups()
    components = len(VERSION_SEPARATOR.findall(version))
    best, best_key = None, version_key(version)
    for candidate in tags:
        m = VERSIONED_TAG.match(candidate)
        if not m or m.group(1) != prefix or m.group(3) != suffix or len(VERSION_SEPARATOR.findall(m.group(2))) != components:
            continue
        if version_key(m.group(2)) > best_key:
            best, best_key = candidate, version_key(m.group(2))
    return best


# Lookups that failed for a reason other than "this is not a listable image" (timeouts, rate
# limits, server errors). The other images are still processed, but the run fails at the end, so
# a registry outage can't pass as "no newer images" or "all pinned tags exist".
unverified = set()


def newest(image, tag):
    if SKIPPED_REPOSITORIES.match(image) or not VERSIONED_TAG.match(tag):
        return None
    try:
        return newest_of_same_shape(tag, list_tags(image))
    except NotARegistry:
        return None
    except Exception as e:
        unverified.add(f"{image}: {e}")
        return None


def is_source(path):
    return path.is_file() and (path.suffix in SOURCE_SUFFIXES or path.name.startswith("Dockerfile"))


def image_constants(sources):
    """Map constant names to where they are declared and their repositories, e.g. LOCALSTACK ->
    [(path/to/LocalStackContainerTest.java, localstack/localstack)]."""
    constants = {}
    for source in sources:
        for match in IMAGE_CONSTANT.finditer(source.read_text(encoding="utf-8")):
            constants.setdefault(match.group(1), []).append((Path(source), match.group(2)))
    return constants


# References this script can't resolve to one definition. Guessing could check or rewrite the
# wrong image, so they fail the run and need a clearer form (or an `image-check: not pulled` marker).
ambiguous = set()


def resolve_image_constant(constants, qualifier, name, path, report):
    """The repository of `qualifier.name`, or of `name` declared in this file. Declarations in
    the same package win over those elsewhere (several modules have a `KafkaContainer`)."""
    if qualifier == "this":
        qualifier = None
    if qualifier is not None and qualifier[:1].islower():
        return None  # a variable or package, not a class with image constants
    declarations = constants.get(name, [])
    if qualifier is None:
        own = [repo for declared_in, repo in declarations if declared_in == path]
        if own:
            return own[0]
    else:
        declarations = [(declared_in, repo) for declared_in, repo in declarations if declared_in.stem == qualifier]
    nearby = [(declared_in, repo) for declared_in, repo in declarations if declared_in.parent == path.parent]
    repositories = {repo for _, repo in nearby or declarations}
    if len(repositories) > 1:
        report(f"{path}: `{name}` names different images in different classes ({', '.join(sorted(repositories))})")
    return repositories.pop() if len(repositories) == 1 else None


STATIC_IMPORT = re.compile(r"^\s*import\s+static\s+[\w.]*?\b([A-Z]\w*)\.(\w+)\s*;", re.M)


def find_images(text, constants, path, report=lambda at, message: ambiguous.add(message)):
    """Yield (start, end, image, tag, rebuild, at) for each image reference in a file's text.

    rebuild(new_tag) returns the text that replaces text[start:end]. `at` is where the reference
    is, which decides whether an `image-check: not pulled` marker applies to it. For a tag held in
    a String constant (`.withTag(VERSION)`), start and end are the constant's literal.
    report(at, message) is called for references that can't be resolved to one definition.
    """
    path = Path(path)
    # `import static pkg.Images.MYSQL;` makes `MYSQL` mean `Images.MYSQL`.
    imported = {m.group(2): m.group(1) for m in STATIC_IMPORT.finditer(text)}

    def image_constant(qualifier, name, at):
        if qualifier is None and name in imported:
            qualifier = imported[name]
        return resolve_image_constant(constants, qualifier, name, path, lambda message: report(at, message))

    for pattern in IMAGE_PATTERNS:
        for m in pattern.finditer(text):
            before, image, after = m.group(1), m.group(2), m.groups()[-1]
            middle = m.group(3) if len(m.groups()) == 5 else ":"
            tag = m.group(4) if len(m.groups()) == 5 else m.group(3)
            rebuild = lambda t, b=before, i=image, mid=middle, a=after: f"{b}{i}{mid}{t}{a}"  # noqa: E731
            yield m.start(), m.end(), image, tag, rebuild, m.start()
    oracle = "gvenzl/oracle-free" if "oracle-free" in path.as_posix() else "gvenzl/oracle-xe"
    for url, images in ((JDBC_URL, JDBC_IMAGES), (R2DBC_URL, R2DBC_IMAGES)):
        for m in url.finditer(text):
            image = oracle if m.group(2) == "oracle" else images.get(m.group(2))
            if image:
                rebuild = lambda t, m=m: f"{m.group(1)}{m.group(2)}{m.group(3)}{t}"  # noqa: E731
                yield m.start(), m.end(), image, m.group(4), rebuild, m.start()
    for m in CONSTANT_WITH_TAG.finditer(text):
        image = image_constant(m.group(2), m.group(3), m.start())
        if image:
            yield m.start(), m.end(), image, m.group(4), (lambda t, m=m: f"{m.group(1)}{t}{m.group(5)}"), m.start()
    # parse("repo").withTag(VERSION) or IMAGE.withTag(VERSION), with VERSION = "tag" in the same file
    definitions = {}
    for m in TAG_CONSTANT.finditer(text):
        definitions.setdefault(m.group(1), []).append(m)
    for m in WITH_TAG_CONSTANT.finditer(text):
        qualifier, name = m.group(4), m.group(5)
        if (qualifier not in (None, "this", path.stem)) or name not in definitions:
            continue
        image = m.group(1) or image_constant(m.group(2), m.group(3), m.start())
        if not image:
            continue
        if len(definitions[name]) > 1:
            # Without scope resolution we can't tell which definition this reference uses.
            report(m.start(), f"{path}: `{name}` is defined more than once")
            continue
        definition = definitions[name][0]
        yield definition.start(2), definition.end(2), image, definition.group(2), (lambda t: t), m.start()


def pulled_images(source, constants):
    """The image references of a file whose images are pulled."""
    text = source.read_text(encoding="utf-8")
    if FILE_NOT_PULLED in text:
        return
    lines = text.splitlines(keepends=True)
    line_starts = [0]
    for line in lines:
        line_starts.append(line_starts[-1] + len(line))
    def pulled(at):
        number = bisect.bisect_right(line_starts, at) - 1
        return NOT_PULLED not in "".join(lines[max(0, number - 1) : number + 1])

    def report(at, message):
        if pulled(at):
            ambiguous.add(message)

    for found in find_images(text, constants, source, report):
        if pulled(found[5]):
            yield found


def shape(tag):
    prefix, version, suffix = VERSIONED_TAG.match(tag).groups()
    return prefix, len(VERSION_SEPARATOR.findall(version)), suffix


def latest_pinned(sources, constants):
    """The newest pinned tag of each image and tag shape across the module's tests.

    Only those are rewritten. When a module also pins older versions of the same image, the
    tests are about those versions (Elasticsearch 7 and 8, Localstack's legacy mode, Redpanda's
    unsupported versions), and rewriting them would only make the canary fail for no reason.
    """
    latest = {}
    for source in sources:
        for _, _, image, tag, _, _ in pulled_images(source, constants):
            if VERSIONED_TAG.match(tag):
                key = (image, shape(tag))
                if key not in latest or version_key(VERSIONED_TAG.match(tag).group(2)) > version_key(
                    VERSIONED_TAG.match(latest[key]).group(2)
                ):
                    latest[key] = tag
    return set(latest.items())


def bump(module_dir):
    changes = set()
    sources = [p for p in sorted(Path(module_dir).glob("src/test/**/*")) if is_source(p)]
    constants = image_constants(sources)
    latest = latest_pinned(sources, constants)
    for source in sources:
        text = source.read_text(encoding="utf-8")
        outcomes, proposals = {}, {}
        for start, end, image, tag, rebuild, _ in pulled_images(source, constants):
            replacement = None
            if VERSIONED_TAG.match(tag) and ((image, shape(tag)), tag) in latest:
                replacement = newest(image, tag)
            new_text = None if replacement is None else rebuild(replacement)
            outcomes.setdefault((start, end), set()).add(new_text)
            if new_text is not None:
                proposals.setdefault((start, end), (image, tag, replacement, new_text))
        edits, versions = {}, {}
        for span, results in outcomes.items():
            if len(results) > 1:
                # One tag constant shared by images that need different tags: no single value fits.
                ambiguous.add(f"{source}: `{text[span[0]:span[1]]}` is the tag of images that need different tags")
            elif span in proposals:
                image, tag, replacement, new_text = proposals[span]
                changes.add(f"{image}:{tag} -> {image}:{replacement}")
                edits[span] = new_text
                versions[VERSIONED_TAG.match(tag).group(2)] = VERSIONED_TAG.match(replacement).group(2)
        if not edits:
            continue
        # Tests often assert the server reports the version they started (`isEqualTo("1.7.4")`).
        # Rewrite those literals too, but never inside an image reference left as it is (an older
        # pin, or one marked `image-check: not pulled`).
        references = [(start, end) for start, end, *_ in find_images(text, constants, source, lambda at, m: None)]
        for old, new in versions.items():
            for m in re.finditer(re.escape(f'"{old}"'), text):
                if not any(start < m.end() and m.start() < end for start, end in references + list(edits)):
                    edits[m.span()] = f'"{new}"'
        # Apply from the end so earlier positions stay valid; skip overlapping matches.
        limit = len(text) + 1
        for (start, end), replacement in sorted(edits.items(), reverse=True):
            if end > limit:
                continue
            text, limit = text[:start] + replacement + text[end:], start
        source.write_text(text, encoding="utf-8")
    return changes


def image_references(directory):
    sources = [
        p for p in sorted(Path(directory).glob("**/src/*/**/*")) if is_source(p) and "/build/" not in p.as_posix()
    ]
    constants = image_constants(sources)
    for source in sources:
        text = source.read_text(encoding="utf-8")
        local_stages = set(re.findall(r"^\s*FROM\s+\S+\s+AS\s+(\S+)", text, re.I | re.M))
        for _, _, image, tag, _, _ in pulled_images(source, constants):
            if image not in local_stages and "$" not in image:
                yield source, image, tag


def check_pinned(directories):
    missing = []
    for directory in directories:
        for source, image, tag in image_references(directory):
            if SKIPPED_REPOSITORIES.match(image) or not VERSIONED_TAG.match(tag):
                continue
            if tag.isdigit() and int(tag) >= 1024:
                continue  # host:port, not image:tag
            try:
                tags = list_tags(image)
            except NotARegistry:
                continue
            except urllib.error.HTTPError as e:
                if e.code == 404:
                    missing.append(f"{source}: {image} no longer exists")
                else:
                    unverified.add(f"{image}: HTTP {e.code}")
                continue
            except Exception as e:
                unverified.add(f"{image}: {e}")
                continue
            if tag not in tags:
                missing.append(f"{source}: {image}:{tag} no longer exists")
    for problem in sorted(set(missing)):
        print(f"::error::{problem}")
    return 1 if report_unverified() or missing else 0


def report_unverified():
    for problem in sorted(ambiguous):
        print(f"::error::{problem}")
    for problem in sorted(unverified):
        print(f"::error::could not check {problem}")
    if unverified:
        print(f"{len(unverified)} image(s) could not be checked, so this result is incomplete")
    return bool(unverified or ambiguous)


def main():
    if sys.argv[1:2] == ["--check-pinned"]:
        return check_pinned(sys.argv[2:])
    for module_dir in sys.argv[1:]:
        if not Path(module_dir, "src", "test").is_dir():
            print(f"::error::{module_dir} is not a module with tests")
            return 1
        changes = bump(module_dir)
        print(f"{module_dir}: " + ("no newer images" if not changes else ""))
        for change in sorted(changes):
            print(f"  {change}")
    return 1 if report_unverified() else 0


if __name__ == "__main__":
    sys.exit(main())
