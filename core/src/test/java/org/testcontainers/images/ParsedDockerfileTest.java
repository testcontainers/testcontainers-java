package org.testcontainers.images;

import com.google.common.collect.Sets;
import org.junit.jupiter.api.Test;

import java.nio.file.Paths;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class ParsedDockerfileTest {

    @Test
    void doesSimpleParsing() {
        final ParsedDockerfile parsedDockerfile = new ParsedDockerfile(
            Arrays.asList("FROM someimage", "RUN something")
        );
        assertThat(parsedDockerfile.getDependencyImageNames())
            .as("extracts a single image name")
            .isEqualTo(Sets.newHashSet("someimage"));
    }

    @Test
    void isCaseInsensitive() {
        final ParsedDockerfile parsedDockerfile = new ParsedDockerfile(
            Arrays.asList("from someimage", "RUN something")
        );
        assertThat(parsedDockerfile.getDependencyImageNames())
            .as("extracts a single image name")
            .isEqualTo(Sets.newHashSet("someimage"));
    }

    @Test
    void handlesTags() {
        final ParsedDockerfile parsedDockerfile = new ParsedDockerfile(
            Arrays.asList("FROM someimage:tag", "RUN something")
        );
        assertThat(parsedDockerfile.getDependencyImageNames())
            .as("retains tags in image names")
            .isEqualTo(Sets.newHashSet("someimage:tag"));
    }

    @Test
    void handlesDigests() {
        final ParsedDockerfile parsedDockerfile = new ParsedDockerfile(
            Arrays.asList("FROM someimage@sha256:abc123", "RUN something")
        );
        assertThat(parsedDockerfile.getDependencyImageNames())
            .as("retains digests in image names")
            .isEqualTo(Sets.newHashSet("someimage@sha256:abc123"));
    }

    @Test
    void ignoringCommentedFromLines() {
        final ParsedDockerfile parsedDockerfile = new ParsedDockerfile(
            Arrays.asList("FROM someimage", "#FROM somethingelse")
        );
        assertThat(parsedDockerfile.getDependencyImageNames())
            .as("ignores commented from lines")
            .isEqualTo(Sets.newHashSet("someimage"));
    }

    @Test
    void ignoringBuildStageNames() {
        final ParsedDockerfile parsedDockerfile = new ParsedDockerfile(
            Arrays.asList("FROM someimage --as=base", "RUN something", "FROM nextimage", "RUN something")
        );
        assertThat(parsedDockerfile.getDependencyImageNames())
            .as("ignores build stage names and allows multiple images to be extracted")
            .isEqualTo(Sets.newHashSet("someimage", "nextimage"));
    }

    @Test
    void ignoringReferencesToEarlierBuildStages() {
        final ParsedDockerfile parsedDockerfile = new ParsedDockerfile(
            Arrays.asList(
                "FROM node:20-alpine AS base",
                "FROM base AS deps",
                "RUN something",
                "FROM base as builder",
                "COPY --from=deps /app /app",
                "FROM builder"
            )
        );
        assertThat(parsedDockerfile.getDependencyImageNames())
            .as("ignores FROM lines that refer to an earlier build stage")
            .isEqualTo(Sets.newHashSet("node:20-alpine"));
    }

    @Test
    void keepsImagesNamedLikeLaterBuildStages() {
        final ParsedDockerfile parsedDockerfile = new ParsedDockerfile(
            Arrays.asList("FROM base", "RUN something", "FROM someimage AS base", "FROM base")
        );
        assertThat(parsedDockerfile.getDependencyImageNames())
            .as("only a stage declared before the FROM line can be referred to")
            .isEqualTo(Sets.newHashSet("base", "someimage"));
    }

    @Test
    void ignoringScratch() {
        final ParsedDockerfile parsedDockerfile = new ParsedDockerfile(
            Arrays.asList("FROM golang:1.22 AS build", "RUN something", "FROM scratch", "COPY --from=build /app /app")
        );
        assertThat(parsedDockerfile.getDependencyImageNames())
            .as("ignores the reserved scratch image, which cannot be pulled")
            .isEqualTo(Sets.newHashSet("golang:1.22"));
    }

    @Test
    void ignoringPlatformArgs() {
        final ParsedDockerfile parsedDockerfile = new ParsedDockerfile(
            Arrays.asList("FROM --platform=linux/amd64 someimage", "RUN something")
        );
        assertThat(parsedDockerfile.getDependencyImageNames())
            .as("ignores platform args")
            .isEqualTo(Sets.newHashSet("someimage"));
    }

    @Test
    void ignoringExtraPlatformArgs() {
        final ParsedDockerfile parsedDockerfile = new ParsedDockerfile(
            Arrays.asList("FROM --platform=linux/amd64 --somethingelse=value someimage", "RUN something")
        );
        assertThat(parsedDockerfile.getDependencyImageNames())
            .as("ignores platform args")
            .isEqualTo(Sets.newHashSet("someimage"));
    }

    @Test
    void handlesGracefullyIfNoFromLine() {
        final ParsedDockerfile parsedDockerfile = new ParsedDockerfile(
            Arrays.asList("RUN something", "# is this even a valid Dockerfile?")
        );
        assertThat(parsedDockerfile.getDependencyImageNames())
            .as("handles invalid Dockerfiles gracefully")
            .isEqualTo(Sets.newHashSet());
    }

    @Test
    void handlesGracefullyIfDockerfileNotFound() {
        final ParsedDockerfile parsedDockerfile = new ParsedDockerfile(Paths.get("nonexistent.Dockerfile"));
        assertThat(parsedDockerfile.getDependencyImageNames())
            .as("handles missing Dockerfiles gracefully")
            .isEqualTo(Sets.newHashSet());
    }
}
