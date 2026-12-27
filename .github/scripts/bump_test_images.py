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

A tag is only replaced by a newer tag of the same shape: the same text around
the version number and the same number of version components. `9.6.1-slim`
becomes the newest `X.Y.Z-slim`, never a release candidate or another variant.
Tags without a version number are left alone, and so are the images
Testcontainers itself runs.

With --check-pinned, nothing is rewritten. Instead it checks that every pinned
image tag in main and test sources still exists upstream. Removed tags and
repositories broke the build before (vectorized/redpanda #9621, gcloud emulator
tags #12065, HiveMQ EE #6225).

Usage: bump_test_images.py <module directory>...
       bump_test_images.py --check-pinned <directory>...
"""

import json
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

VERSIONED_TAG = re.compile(r"^(\D*?)(\d+(?:\.\d+)*)(.*)$")
# "repo:tag" or "registry/repo:tag" string literals, and parse("repo").withTag("tag").
IMAGE_LITERAL = re.compile(r'"((?:[a-z0-9.-]+(?::\d+)?/)?[a-z0-9._/-]+):([A-Za-z0-9._-]+)"')
PARSE_WITH_TAG = re.compile(r'parse\("((?:[a-z0-9.-]+(?::\d+)?/)?[a-z0-9._/-]+)"\)(\s*\.withTag\(")([A-Za-z0-9._-]+)"')
SKIPPED_REPOSITORIES = re.compile(r"^(docker\.io/)?testcontainers/")

_tags_cache = {}


def split_registry(image):
    first, _, rest = image.partition("/")
    if rest and ("." in first or ":" in first or first == "localhost"):
        return first, rest
    return "registry-1.docker.io", image if "/" in image else "library/" + image


def http_get(url, token=None):
    request = urllib.request.Request(url, headers={"Authorization": f"Bearer {token}"} if token else {})
    return urllib.request.urlopen(request, timeout=30)


def fetch_token(challenge):
    if not challenge or not challenge.startswith("Bearer "):
        raise RuntimeError(f"unsupported registry authentication: {challenge}")
    params = dict(re.findall(r'(\w+)="([^"]*)"', challenge))
    realm = params.pop("realm")
    with http_get(realm + "?" + urllib.parse.urlencode(params)) as response:
        body = json.load(response)
    return body.get("token") or body.get("access_token")


def list_tags(image):
    if image in _tags_cache:
        return _tags_cache[image]
    registry, repository = split_registry(image)
    url = f"https://{registry}/v2/{repository}/tags/list?n=1000"
    token, tags = None, []
    for _ in range(100):
        try:
            response = http_get(url, token)
        except urllib.error.HTTPError as e:
            if e.code != 401 or token:
                raise
            token = fetch_token(e.headers.get("WWW-Authenticate"))
            response = http_get(url, token)
        with response:
            tags.extend(json.load(response).get("tags") or [])
            link = re.search(r'<([^>]+)>;\s*rel="next"', response.headers.get("Link") or "")
        if not link:
            break
        url = urllib.parse.urljoin(f"https://{registry}", link.group(1))
    _tags_cache[image] = tags
    return tags


def version_key(version):
    return tuple(int(part) for part in version.split("."))


def newest_of_same_shape(tag, tags):
    match = VERSIONED_TAG.match(tag)
    if not match:
        return None
    prefix, version, suffix = match.groups()
    components = version.count(".")
    best, best_key = None, version_key(version)
    for candidate in tags:
        m = VERSIONED_TAG.match(candidate)
        if not m or m.group(1) != prefix or m.group(3) != suffix or m.group(2).count(".") != components:
            continue
        if version_key(m.group(2)) > best_key:
            best, best_key = candidate, version_key(m.group(2))
    return best


def newest(image, tag):
    if SKIPPED_REPOSITORIES.match(image) or not VERSIONED_TAG.match(tag):
        return None
    try:
        return newest_of_same_shape(tag, list_tags(image))
    except Exception as e:  # The canary should still run the other images.
        print(f"warning: could not list tags of {image}: {e}", file=sys.stderr)
        return None


def bump(module_dir):
    changes = set()
    for source in sorted(Path(module_dir).glob("src/test/**/*")):
        if source.suffix not in (".java", ".groovy", ".kt", ".yml", ".yaml") and source.name != "Dockerfile":
            continue
        text = source.read_text(encoding="utf-8")

        def literal(match):
            image, tag = match.groups()
            replacement = newest(image, tag)
            if replacement is None:
                return match.group(0)
            changes.add(f"{image}:{tag} -> {image}:{replacement}")
            return f'"{image}:{replacement}"'

        def with_tag(match):
            image, between, tag = match.groups()
            replacement = newest(image, tag)
            if replacement is None:
                return match.group(0)
            changes.add(f"{image}:{tag} -> {image}:{replacement}")
            return f'parse("{image}"){between}{replacement}"'

        updated = PARSE_WITH_TAG.sub(with_tag, IMAGE_LITERAL.sub(literal, text))
        if updated != text:
            source.write_text(updated, encoding="utf-8")
    return changes


def image_references(directory):
    for source in sorted(Path(directory).glob("**/src/*/**/*")):
        if source.suffix not in (".java", ".groovy", ".kt") or "/build/" in source.as_posix():
            continue
        previous = ""
        for line in source.read_text(encoding="utf-8").splitlines():
            context, previous = previous + "\n" + line, line
            if "image-check: not pulled" in context:
                continue  # On this or the previous line: an image name that is only validated, never pulled.
            for match in IMAGE_LITERAL.finditer(line):
                yield source, match.group(1), match.group(2)
            for match in PARSE_WITH_TAG.finditer(line):
                yield source, match.group(1), match.group(3)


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
            except urllib.error.HTTPError as e:
                if e.code == 404:
                    missing.append(f"{source}: {image} no longer exists")
                continue  # Not an image reference, or a registry we can't list anonymously.
            except Exception:
                continue
            if tag not in tags:
                missing.append(f"{source}: {image}:{tag} no longer exists")
    for problem in sorted(set(missing)):
        print(f"::error::{problem}")
    return 1 if missing else 0


def main():
    if sys.argv[1:2] == ["--check-pinned"]:
        return check_pinned(sys.argv[2:])
    for module_dir in sys.argv[1:]:
        changes = bump(module_dir)
        print(f"{module_dir}: " + ("no newer images" if not changes else ""))
        for change in sorted(changes):
            print(f"  {change}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
