#!/usr/bin/env python3
"""Checks that the Docker images this repository's tests and examples pull still exist.

CI reuses cached test results, so an image that was deleted upstream only breaks the build once an unrelated
change makes the affected tests run again. This check asks the registries directly instead.

It reads image references from tracked sources (string literals, `withTag("...")` calls, `jdbc:tc:`/`r2dbc:tc:` URLs,
Dockerfiles and compose files) and requests each manifest with HEAD, which doesn't pull the image or count towards
Docker Hub's pull limit. Tags held in a constant, such as DEFAULT_IMAGE_NAME.withTag(DEFAULT_TAG), are not covered.

Usage: check_docker_images.py [--list] [--report FILE] [--previous-report FILE]
Exit codes: 0 = none missing (a few may be unverified, see the report), 2 = too many images could not be checked,
3 = images are missing. Anything else is a crash.
"""

import argparse
import concurrent.futures
import http.client
import json
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

NAME = r"(?:[a-z0-9.-]+(?::[0-9]+)?/)?[a-z0-9]+(?:[._/-]+[a-z0-9]+)*"
TAG = r"[A-Za-z0-9_][A-Za-z0-9_.-]*"
IMAGE = rf"{NAME}(?::{TAG}@sha256:[a-f0-9]{{64}}|:{TAG}|@sha256:[a-f0-9]{{64}})"

LITERAL = re.compile(rf"""["']({IMAGE})["']""")
COMPOSE_IMAGE = re.compile(rf"""^\s*image:\s*["']?({IMAGE}|{NAME})["']?\s*$""")
DOCKERFILE_FROM = re.compile(rf"^\s*FROM\s+(?:--\S+\s+)*({IMAGE}|{NAME})(?:\s+AS\s+(\S+))?\s*$", re.IGNORECASE)
INLINE_FROM = re.compile(rf"\bFROM\s+(?:--\S+\s+)*({IMAGE})")
PARSE_WITH_TAG = re.compile(rf"""\.parse\("({NAME})(?::{TAG})?"\)\s*\.withTag\("({TAG})"\)""")
CONSTANT = re.compile(rf"""\b(\w+)\s*=\s*DockerImageName\s*\.parse\(\s*"({NAME})(?::{TAG})?"\s*\)""")
CONSTANT_WITH_TAG = re.compile(rf"""\b(\w+)\.withTag\("({TAG})"\)""")
JDBC_TAG = re.compile(rf"\bjdbc:tc:([a-z0-9]+):({TAG}):")
R2DBC_TAG = re.compile(rf"\br2dbc:tc:([a-z0-9]+):.*\bTC_IMAGE_TAG=({TAG})")

# Database type in jdbc:tc: and r2dbc:tc: URLs -> image its container provider starts.
DATABASE_IMAGES = {
    "clickhouse": "clickhouse/clickhouse-server",
    "cockroach": "cockroachdb/cockroach",
    "cratedb": "crate",
    "databend": "datafuselabs/databend",
    "db2": "icr.io/db2_community/db2",
    "mariadb": "mariadb",
    "mysql": "mysql",
    "oceanbasece": "oceanbase/oceanbase-ce",
    "oracle": "gvenzl/oracle-xe",
    "pgvector": "pgvector/pgvector",
    "postgis": "postgis/postgis",
    "postgresql": "postgres",
    "presto": "ghcr.io/trinodb/presto",
    "questdb": "questdb/questdb",
    "sqlserver": "mcr.microsoft.com/mssql/server",
    "tidb": "pingcap/tidb",
    "timeplus": "timeplus/timeplusd",
    "timescaledb": "timescale/timescaledb",
    "trino": "trinodb/trino",
    "yugabyte": "yugabytedb/yugabyte",
}

# Files whose image names are made-up input for parsing and substitution tests and are never pulled.
IGNORED_FILES = re.compile(
    r"/(?:"
    r"ConnectionUrlDriversTests|ConnectionUrlTest|DockerComposeFilesTest|DockerImageNameCompatibilityTest"
    r"|DockerImageNameTest|ImageNameSubstitutionTest|ImageNameSubstitutorTest|NonExistentImagePullTest"
    r"|ParsedDockerComposeFileValidationTest|ParsedDockerfileTest|PrefixingImageNameSubstitutorTest"
    r"|ReusabilityUnitTests|TestSpecificImageNameSubstitutor|TestcontainersConfigurationTest"
    r")\.java$"
    r"|/docker-compose-imagename-[^/]+\.yml$"
)

# Image references that no test pulls from a registry.
IGNORED_IMAGES = {
    "elasticsearch-tc-older-release:latest",  # tagged locally by ElasticsearchContainerTest
    "redis-local:latest",  # tagged locally by the local compose tests
    # RedpandaContainerTest checks that these unsupported versions are rejected before anything is pulled.
    "docker.redpanda.com/redpandadata/redpanda:v21.11.19",
    "redpandadata/redpanda:v21.11.19",
}

# Text that has the shape of an image reference but isn't one: host:port, version@digest, a bare digest, key:value.
NOT_AN_IMAGE = re.compile(r"[a-z0-9.-]+:(?:0|[0-9]{4,5})|[0-9.]+@sha256:.*|(?:host|jdbc|root|sha256|system|unix):.*")

MANIFEST_TYPES = ", ".join(
    [
        "application/vnd.oci.image.index.v1+json",
        "application/vnd.oci.image.manifest.v1+json",
        "application/vnd.docker.distribution.manifest.list.v2+json",
        "application/vnd.docker.distribution.manifest.v2+json",
        "application/vnd.docker.distribution.manifest.v1+prettyjws",
    ]
)

FOUND, MISSING, UNVERIFIED = "found", "missing", "unverified"
ATTEMPTS = 3
MAX_UNVERIFIED_RATIO = 0.2


def find_images():
    """Returns a dict of image reference -> sorted list of "file:line" locations."""
    files = subprocess.run(
        ["git", "ls-files", "-z", "--", "*.java", "*.groovy", "*.kt", "*.yml", "*.yaml", "*.properties", "*ockerfile*"],
        check=True,
        capture_output=True,
        text=True,
    ).stdout.split("\0")
    sources = {}
    constants = {}
    for path in filter(None, files):
        if path.startswith(".") or IGNORED_FILES.search(path):
            continue
        with open(path, encoding="utf-8", errors="replace") as source:
            sources[path] = source.read()
        for constant, repository in CONSTANT.findall(sources[path]):
            constants[module_of(path), constant] = repository

    images = {}
    for path, source in sources.items():
        stages = {match[2] for match in map(DOCKERFILE_FROM.match, source.splitlines()) if match}
        for number, line in enumerate(source.splitlines(), start=1):
            for image in images_in_line(path, line, constants):
                if image in stages or image == "scratch":
                    continue
                image = with_default_tag(image)
                if image not in IGNORED_IMAGES and not NOT_AN_IMAGE.fullmatch(image):
                    images.setdefault(image, set()).add(f"{path}:{number}")
    return {image: sorted(locations) for image, locations in sorted(images.items())}


def with_default_tag(image):
    return image if "@" in image or ":" in image.rsplit("/", 1)[-1] else f"{image}:latest"


def module_of(path):
    return path.partition("/src/")[0]


def images_in_line(path, line, constants):
    for database, tag in JDBC_TAG.findall(line) + R2DBC_TAG.findall(line):
        if database == "oracle" and module_of(path) == "modules/oracle-free":
            yield f"gvenzl/oracle-free:{tag}"
        elif database in DATABASE_IMAGES:
            yield f"{DATABASE_IMAGES[database]}:{tag}"
        else:
            print(f"::warning file={path}::Unknown database type '{database}', add it to DATABASE_IMAGES")
    if "ockerfile" in path.rsplit("/", 1)[-1] and not path.endswith((".java", ".groovy", ".kt")):
        yield from (image for image, _ in DOCKERFILE_FROM.findall(line))
    else:
        yield from INLINE_FROM.findall(line)
    if path.endswith((".yml", ".yaml")):
        yield from COMPOSE_IMAGE.findall(line)
    elif path.endswith((".java", ".groovy", ".kt")):
        yield from LITERAL.findall(line)
        yield from (f"{repository}:{tag}" for repository, tag in PARSE_WITH_TAG.findall(line))
        for constant, tag in CONSTANT_WITH_TAG.findall(line):
            if (module_of(path), constant) in constants:
                yield f"{constants[module_of(path), constant]}:{tag}"


def split_reference(image):
    """Splits an image reference into (registry host, repository, tag or digest)."""
    name, _, digest = image.partition("@")
    tag = ""
    if ":" in name.rsplit("/", 1)[-1]:
        name, tag = name.rsplit(":", 1)
    first, _, rest = name.partition("/")
    if rest and ("." in first or ":" in first or first == "localhost"):
        registry, repository = first, rest
    else:
        registry, repository = "docker.io", name
    if registry in ("docker.io", "index.docker.io"):
        registry = "registry-1.docker.io"
        if "/" not in repository:
            repository = f"library/{repository}"
    return registry, repository, digest or tag


def request(url, method="GET", headers=None):
    headers = {"User-Agent": "testcontainers-java-image-check", **(headers or {})}
    call = urllib.request.Request(url, method=method, headers=headers)
    return urllib.request.urlopen(call, timeout=30)


def fetch_token(challenge):
    """Gets an anonymous pull token as described by a registry's WWW-Authenticate header."""
    parameters = dict(re.findall(r'(\w+)="([^"]*)"', challenge))
    if not parameters["realm"].startswith("https://"):
        raise ValueError(f"unexpected token URL {parameters['realm']}")
    query = {key: parameters[key] for key in ("service", "scope") if key in parameters}
    try:
        with request(f"{parameters['realm']}?{urllib.parse.urlencode(query)}") as response:
            body = json.load(response)
    except urllib.error.HTTPError as error:
        # ghcr.io and gcr.io refuse the token with DENIED when the repository doesn't exist or is private.
        # Any other error means that the token service failed, which says nothing about the image.
        if error.code in (401, 403) and b'"DENIED"' in error.read():
            raise
        raise OSError(f"token request failed with HTTP {error.code}") from error
    if not isinstance(body, dict):
        raise ValueError("unexpected token response")
    return body.get("token") or body["access_token"]


def head_manifest(image):
    registry, repository, reference = split_reference(image)
    url = f"https://{registry}/v2/{repository}/manifests/{reference}"
    headers = {"Accept": MANIFEST_TYPES}
    try:
        request(url, "HEAD", headers).close()
    except urllib.error.HTTPError as error:
        challenge = error.headers.get("WWW-Authenticate", "")
        if error.code != 401 or not challenge.lower().startswith("bearer"):
            raise
        headers["Authorization"] = f"Bearer {fetch_token(challenge)}"
        request(url, "HEAD", headers).close()


def check(image):
    """Returns (status, detail). Only a definite answer from the registry counts as missing."""
    status, detail = UNVERIFIED, ""
    for attempt in range(ATTEMPTS):
        if attempt:
            time.sleep(5 * 3 ** (attempt - 1))
        try:
            head_manifest(image)
            return FOUND, ""
        except urllib.error.HTTPError as error:
            # Registries answer 401 or 403 instead of 404 when a whole repository is gone or was made private.
            status = MISSING if error.code in (401, 403, 404) else UNVERIFIED
            detail = f"HTTP {error.code}"
            if error.code == 404:
                break
        except (OSError, http.client.HTTPException, KeyError, ValueError) as error:
            status, detail = UNVERIFIED, str(error)
    return status, detail


def keep_missing(results, previous_report):
    """Keeps images from the previous report missing until a registry confirms that they are back."""
    section = previous_report.partition("### Missing images")[2].partition("\n### ")[0]
    for image in re.findall(r"^- `([^`]+)`", section, re.MULTILINE):
        if image in results and results[image][0] == UNVERIFIED:
            results[image] = (MISSING, f"missing earlier, could not be checked again: {results[image][1]}")


def render_report(images, results):
    missing = [image for image in images if results[image][0] == MISSING]
    unverified = [image for image in images if results[image][0] == UNVERIFIED]
    lines = [f"Checked {len(images)} images: {len(missing)} missing, {len(unverified)} could not be verified."]
    if missing:
        lines += ["", "### Missing images", "", "Tests that pull these images fail as soon as they run uncached.", ""]
        for image in missing:
            lines.append(f"- `{image}` ({results[image][1]})")
            lines += [f"  - `{location}`" for location in images[image]]
    if unverified:
        lines += ["", "### Could not be verified", ""]
        lines += [f"- `{image}` ({results[image][1]})" for image in unverified]
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--list", action="store_true", help="print the images that would be checked and exit")
    parser.add_argument("--report", help="also write the Markdown report to this file")
    parser.add_argument("--previous-report", help="report whose missing images stay missing until confirmed found")
    arguments = parser.parse_args()

    images = find_images()
    if arguments.list:
        for image, locations in images.items():
            print(image, *locations)
        return 0

    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as executor:
        results = dict(zip(images, executor.map(check, images)))

    if arguments.previous_report:
        with open(arguments.previous_report, encoding="utf-8") as previous:
            keep_missing(results, previous.read())

    report = render_report(images, results)
    print(report)
    if arguments.report:
        with open(arguments.report, "w", encoding="utf-8") as output:
            output.write(report)

    statuses = [status for status, _ in results.values()]
    if MISSING in statuses:
        return 3
    if not statuses or statuses.count(UNVERIFIED) / len(statuses) > MAX_UNVERIFIED_RATIO:
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
