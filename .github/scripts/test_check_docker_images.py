#!/usr/bin/env python3
"""Offline tests for check_docker_images.py."""

import io
import unittest
import urllib.error
from unittest import mock

import check_docker_images as checker

IMAGE = "example.com/team/app:1.0"
CHALLENGE = {"WWW-Authenticate": 'Bearer realm="https://example.com/token",service="example.com",scope="pull"'}


def http_error(code, headers=None, body=b""):
    return urllib.error.HTTPError("https://example.com", code, "", headers or {}, io.BytesIO(body))


class CheckTest(unittest.TestCase):
    def check(self, *responses):
        """Runs check() with the given answers for each attempt."""
        with mock.patch.object(checker.time, "sleep"), mock.patch.object(checker, "request") as request:
            request.side_effect = list(responses) * checker.ATTEMPTS
            return checker.check(IMAGE)[0]

    def test_found(self):
        token = io.BytesIO(b'{"token": "secret"}')
        self.assertEqual(self.check(http_error(401, CHALLENGE), token, io.BytesIO()), checker.FOUND)

    def test_removed_tag_is_missing(self):
        self.assertEqual(self.check(http_error(404)), checker.MISSING)

    def test_rate_limited_manifest_is_unverified(self):
        self.assertEqual(self.check(http_error(429)), checker.UNVERIFIED)

    def test_failing_token_service_is_unverified(self):
        for code in (403, 404, 429, 500):
            with self.subTest(code=code):
                with mock.patch.object(checker.time, "sleep"), mock.patch.object(checker, "request") as request:
                    request.side_effect = lambda url, *_: self.raise_for(url, code, b"<html>")
                    self.assertEqual(checker.check(IMAGE)[0], checker.UNVERIFIED)

    def test_malformed_token_response_is_unverified(self):
        self.assertEqual(self.check(http_error(401, CHALLENGE), io.BytesIO(b"[]")), checker.UNVERIFIED)

    def test_token_url_must_use_https(self):
        challenge = {"WWW-Authenticate": 'Bearer realm="file:///etc/hostname"'}
        self.assertEqual(self.check(http_error(401, challenge)), checker.UNVERIFIED)

    def test_denied_token_is_missing(self):
        with mock.patch.object(checker.time, "sleep"), mock.patch.object(checker, "request") as request:
            request.side_effect = lambda url, *_: self.raise_for(url, 403, b'{"errors":[{"code":"DENIED"}]}')
            self.assertEqual(checker.check(IMAGE)[0], checker.MISSING)

    @staticmethod
    def raise_for(url, token_code, token_body):
        if "/token" in url:
            raise http_error(token_code, body=token_body)
        raise http_error(401, CHALLENGE)


class PreviousReportTest(unittest.TestCase):
    def test_missing_image_stays_missing_until_found(self):
        images = {"a/gone:1": ["A.java:1"], "a/back:1": ["B.java:1"], "a/limited:1": ["C.java:1"]}
        report = checker.render_report(
            images,
            {
                "a/gone:1": (checker.MISSING, "HTTP 404"),
                "a/back:1": (checker.MISSING, "HTTP 404"),
                "a/limited:1": (checker.UNVERIFIED, "HTTP 429"),
            },
        )
        results = {
            "a/gone:1": (checker.UNVERIFIED, "HTTP 429"),
            "a/back:1": (checker.FOUND, ""),
            "a/limited:1": (checker.UNVERIFIED, "HTTP 429"),
        }
        checker.keep_missing(results, report)
        self.assertEqual(results["a/gone:1"][0], checker.MISSING)
        self.assertEqual(results["a/back:1"][0], checker.FOUND)
        self.assertEqual(results["a/limited:1"][0], checker.UNVERIFIED)


class FindImagesTest(unittest.TestCase):
    def find(self, path, source):
        listing = mock.Mock(stdout=f"{path}\0")
        with mock.patch.object(checker.subprocess, "run", return_value=listing):
            with mock.patch("builtins.open", mock.mock_open(read_data=source)):
                return list(checker.find_images())

    def test_dockerfile(self):
        source = "FROM maven AS build\nFROM build\nFROM scratch\nFROM --platform=linux/amd64 alpine:3.17\nFROM $BASE\n"
        self.assertEqual(self.find("a/Dockerfile", source), ["alpine:3.17", "maven:latest"])

    def test_compose_file(self):
        self.assertEqual(self.find("a/compose.yml", "    image: redis\n    image: 'mysql:8'\n"), ["mysql:8", "redis:latest"])

    def test_java(self):
        source = """
            DockerImageName APP = DockerImageName.parse("team/app:1");
            DockerImageName OLD = APP.withTag("0.9");
            DockerImageName.parse("team/other").withTag("2");
            String url = "jdbc:tc:postgresql:9.6.8://host/db";
            String address = "redis:6379";
        """
        self.assertEqual(
            self.find("modules/a/src/test/java/A.java", source),
            ["postgres:9.6.8", "team/app:0.9", "team/app:1", "team/other:2"],
        )


if __name__ == "__main__":
    unittest.main()
