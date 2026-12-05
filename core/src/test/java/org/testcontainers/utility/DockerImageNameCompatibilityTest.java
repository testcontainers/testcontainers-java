package org.testcontainers.utility;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DockerImageNameCompatibilityTest {

    @Test
    void testPlainImage() {
        DockerImageName subject = DockerImageName.parse("foo");

        assertThat(subject.isCompatibleWith(DockerImageName.parse("bar"))).as("image name foo != bar").isFalse();
    }

    @Test
    void testNoTagTreatedAsWildcard() {
        final DockerImageName subject = DockerImageName.parse("foo:4.5.6");
        /*
        foo:1.2.3 != foo:4.5.6
        foo:1.2.3 ~= foo

        The test is effectively making sure that 'no tag' is treated as a wildcard
         */
        assertThat(subject.isCompatibleWith(DockerImageName.parse("foo:1.2.3"))).as("foo:4.5.6 != foo:1.2.3").isFalse();
        assertThat(subject.isCompatibleWith(DockerImageName.parse("foo"))).as("foo:4.5.6 ~= foo").isTrue();
    }

    @Test
    void testImageWithAutomaticCompatibilityForFullPath() {
        DockerImageName subject = DockerImageName.parse("repo/foo:1.2.3");

        assertThat(subject.isCompatibleWith(DockerImageName.parse("repo/foo")))
            .as("repo/foo:1.2.3 ~= repo/foo")
            .isTrue();
    }

    @Test
    void testImageWithClaimedCompatibility() {
        DockerImageName subject = DockerImageName.parse("foo").asCompatibleSubstituteFor("bar");

        assertThat(subject.isCompatibleWith(DockerImageName.parse("bar"))).as("foo(bar) ~= bar").isTrue();
        assertThat(subject.isCompatibleWith(DockerImageName.parse("fizz"))).as("foo(bar) != fizz").isFalse();
    }

    @Test
    void testImageWithClaimedCompatibilityAndVersion() {
        DockerImageName subject = DockerImageName.parse("foo:1.2.3").asCompatibleSubstituteFor("bar");

        assertThat(subject.isCompatibleWith(DockerImageName.parse("bar"))).as("foo:1.2.3(bar) ~= bar").isTrue();
    }

    @Test
    void testImageWithClaimedCompatibilityForFullPath() {
        DockerImageName subject = DockerImageName.parse("foo").asCompatibleSubstituteFor("registry/repo/bar");

        assertThat(subject.isCompatibleWith(DockerImageName.parse("registry/repo/bar")))
            .as("foo(registry/repo/bar) ~= registry/repo/bar")
            .isTrue();
        assertThat(subject.isCompatibleWith(DockerImageName.parse("repo/bar")))
            .as("foo(registry/repo/bar) != repo/bar")
            .isFalse();
        assertThat(subject.isCompatibleWith(DockerImageName.parse("bar")))
            .as("foo(registry/repo/bar) != bar")
            .isFalse();
    }

    @Test
    void testImageWithClaimedCompatibilityForVersion() {
        DockerImageName subject = DockerImageName.parse("foo").asCompatibleSubstituteFor("bar:1.2.3");

        assertThat(subject.isCompatibleWith(DockerImageName.parse("bar"))).as("foo(bar:1.2.3) ~= bar").isTrue();
        assertThat(subject.isCompatibleWith(DockerImageName.parse("bar:1.2.3")))
            .as("foo(bar:1.2.3) ~= bar:1.2.3")
            .isTrue();
        assertThat(subject.isCompatibleWith(DockerImageName.parse("bar:0.0.1")))
            .as("foo(bar:1.2.3) != bar:0.0.1")
            .isFalse();
        assertThat(subject.isCompatibleWith(DockerImageName.parse("bar:2.0.0")))
            .as("foo(bar:1.2.3) != bar:2.0.0")
            .isFalse();
        assertThat(subject.isCompatibleWith(DockerImageName.parse("bar:1.2.4")))
            .as("foo(bar:1.2.3) != bar:1.2.4")
            .isFalse();
    }

    @Test
    void testDigestOnlyImageIsCompatible() {
        DockerImageName subject = DockerImageName.parse("postgres@sha256:1234abcd1234abcd1234abcd1234abcd");

        assertThat(subject.isCompatibleWith(DockerImageName.parse("postgres")))
            .as("postgres@sha256:... ~= postgres")
            .isTrue();
    }

    @Test
    void testTagAndDigestImageIsCompatible() {
        DockerImageName subject = DockerImageName.parse("postgres:16.8@sha256:1234abcd1234abcd1234abcd1234abcd");

        assertThat(subject.isCompatibleWith(DockerImageName.parse("postgres")))
            .as("postgres:16.8@sha256:... ~= postgres")
            .isTrue();
    }

    @Test
    void testTagAndDigestImageWithRegistryIsCompatible() {
        DockerImageName subject = DockerImageName.parse(
            "registry.foo.com/repo:tag@sha256:1234abcd1234abcd1234abcd1234abcd"
        );

        assertThat(subject.isCompatibleWith(DockerImageName.parse("registry.foo.com/repo")))
            .as("registry.foo.com/repo:tag@sha256:... ~= registry.foo.com/repo")
            .isTrue();
    }

    @Test
    void testDockerHubRegistryPrefixIsCompatible() {
        assertThat(
            DockerImageName.parse("docker.io/postgres:16-alpine").isCompatibleWith(DockerImageName.parse("postgres"))
        )
            .as("docker.io/postgres:16-alpine ~= postgres")
            .isTrue();
        assertThat(
            DockerImageName
                .parse("docker.io/library/postgres:16-alpine")
                .isCompatibleWith(DockerImageName.parse("postgres"))
        )
            .as("docker.io/library/postgres:16-alpine ~= postgres")
            .isTrue();
        assertThat(
            DockerImageName.parse("index.docker.io/postgres:16").isCompatibleWith(DockerImageName.parse("postgres"))
        )
            .as("index.docker.io/postgres:16 ~= postgres")
            .isTrue();
        assertThat(
            DockerImageName
                .parse("docker.io/confluentinc/cp-kafka:7.4.0")
                .isCompatibleWith(DockerImageName.parse("confluentinc/cp-kafka"))
        )
            .as("docker.io/confluentinc/cp-kafka:7.4.0 ~= confluentinc/cp-kafka")
            .isTrue();
        assertThat(DockerImageName.parse("postgres:16").isCompatibleWith(DockerImageName.parse("docker.io/postgres")))
            .as("postgres:16 ~= docker.io/postgres")
            .isTrue();
    }

    @Test
    void testDockerHubRegistryPrefixStillChecksRepositoryAndTag() {
        assertThat(DockerImageName.parse("docker.io/mysql:8").isCompatibleWith(DockerImageName.parse("postgres")))
            .as("docker.io/mysql:8 != postgres")
            .isFalse();
        assertThat(
            DockerImageName.parse("docker.io/postgres:16").isCompatibleWith(DockerImageName.parse("postgres:15"))
        )
            .as("docker.io/postgres:16 != postgres:15")
            .isFalse();
        assertThat(DockerImageName.parse("quay.io/postgres:16").isCompatibleWith(DockerImageName.parse("postgres")))
            .as("quay.io/postgres:16 != postgres")
            .isFalse();
        assertThat(
            DockerImageName.parse("docker.io/library/mysql:8").isCompatibleWith(DockerImageName.parse("postgres"))
        )
            .as("docker.io/library/mysql:8 != postgres")
            .isFalse();
        assertThat(
            DockerImageName
                .parse("docker.io/library/postgres:16")
                .isCompatibleWith(DockerImageName.parse("postgres:15"))
        )
            .as("docker.io/library/postgres:16 != postgres:15")
            .isFalse();
    }

    @Test
    void testLibraryPrefixStillChecksRepositoryAndTag() {
        assertThat(DockerImageName.parse("library/postgres:16").isCompatibleWith(DockerImageName.parse("postgres")))
            .as("library/postgres:16 ~= postgres")
            .isTrue();
        assertThat(DockerImageName.parse("postgres:16").isCompatibleWith(DockerImageName.parse("library/postgres")))
            .as("postgres:16 ~= library/postgres")
            .isTrue();
        assertThat(DockerImageName.parse("library/mysql:8").isCompatibleWith(DockerImageName.parse("postgres")))
            .as("library/mysql:8 != postgres")
            .isFalse();
        assertThat(DockerImageName.parse("library/postgres:16").isCompatibleWith(DockerImageName.parse("postgres:15")))
            .as("library/postgres:16 != postgres:15")
            .isFalse();
        assertThat(DockerImageName.parse("library/foo/bar").isCompatibleWith(DockerImageName.parse("foo/bar")))
            .as("library/foo/bar != foo/bar (library/ only applies to single-segment names)")
            .isFalse();
    }

    @Test
    void testAssertMethodAcceptsDockerHubRegistryPrefix() {
        DockerImageName.parse("docker.io/postgres:16-alpine").assertCompatibleWith(DockerImageName.parse("postgres"));
    }

    @Test
    void testAssertMethodAcceptsCompatible() {
        DockerImageName subject = DockerImageName.parse("foo").asCompatibleSubstituteFor("bar");
        subject.assertCompatibleWith(DockerImageName.parse("bar"));
    }

    @Test
    void testAssertMethodAcceptsCompatibleLibraryPrefix() {
        DockerImageName subject = DockerImageName.parse("library/foo");
        subject.assertCompatibleWith(DockerImageName.parse("foo"));
    }

    @Test
    void testAssertMethodRejectsIncompatible() {
        DockerImageName subject = DockerImageName.parse("foo");
        assertThatThrownBy(() -> subject.assertCompatibleWith(DockerImageName.parse("bar")))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Failed to verify that image 'foo' is a compatible substitute for 'bar'");
    }
}
