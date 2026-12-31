package org.testcontainers.utility;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TestcontainersConfigurationTest {

    private Properties userProperties;

    private Properties classpathProperties;

    private Map<String, String> environment;

    @BeforeEach
    public void setUp() {
        userProperties = new Properties();
        classpathProperties = new Properties();
        environment = new HashMap<>();
    }

    @Test
    void shouldSubstituteImageNamesFromClasspathProperties() {
        classpathProperties.setProperty("ryuk.container.image", "foo:version");
        assertThat(newConfig().getConfiguredSubstituteImage(DockerImageName.parse("testcontainers/ryuk:any")))
            .as("an image name can be pulled from classpath properties")
            .isEqualTo(DockerImageName.parse("foo:version"));
    }

    @Test
    void shouldSubstituteImageNamesFromUserProperties() {
        userProperties.setProperty("ryuk.container.image", "foo:version");
        assertThat(newConfig().getConfiguredSubstituteImage(DockerImageName.parse("testcontainers/ryuk:any")))
            .as("an image name can be pulled from user properties")
            .isEqualTo(DockerImageName.parse("foo:version"));
    }

    @Test
    void shouldSubstituteImageNamesFromEnvironmentVariables() {
        environment.put("TESTCONTAINERS_RYUK_CONTAINER_IMAGE", "foo:version");
        assertThat(newConfig().getConfiguredSubstituteImage(DockerImageName.parse("testcontainers/ryuk:any")))
            .as("an image name can be pulled from an environment variable")
            .isEqualTo(DockerImageName.parse("foo:version"));
    }

    @Test
    void shouldApplySettingsInOrder() {
        assertThat(newConfig().getEnvVarOrProperty("key", "default"))
            .as("precedence order for multiple sources of the same value is correct")
            .isEqualTo("default");

        classpathProperties.setProperty("key", "foo");

        assertThat(newConfig().getEnvVarOrProperty("key", "default"))
            .as("precedence order for multiple sources of the same value is correct")
            .isEqualTo("foo");

        userProperties.setProperty("key", "bar");

        assertThat(newConfig().getEnvVarOrProperty("key", "default"))
            .as("precedence order for multiple sources of the same value is correct")
            .isEqualTo("bar");

        environment.put("TESTCONTAINERS_KEY", "baz");

        assertThat(newConfig().getEnvVarOrProperty("key", "default"))
            .as("precedence order for multiple sources of the same value is correct")
            .isEqualTo("baz");
    }

    @Test
    void shouldNotReadChecksFromClasspathProperties() {
        assertThat(newConfig().isDisableChecks()).as("checks enabled by default").isFalse();

        classpathProperties.setProperty("checks.disable", "true");
        assertThat(newConfig().isDisableChecks()).as("checks are not affected by classpath properties").isFalse();
    }

    @Test
    void shouldReadChecksFromUserProperties() {
        assertThat(newConfig().isDisableChecks()).as("checks enabled by default").isFalse();

        userProperties.setProperty("checks.disable", "true");
        assertThat(newConfig().isDisableChecks()).as("checks disabled via user properties").isTrue();
    }

    @Test
    void shouldReadChecksFromEnvironment() {
        assertThat(newConfig().isDisableChecks()).as("checks enabled by default").isFalse();

        userProperties.remove("checks.disable");
        environment.put("TESTCONTAINERS_CHECKS_DISABLE", "true");
        assertThat(newConfig().isDisableChecks()).as("checks disabled via env var").isTrue();
    }

    @Test
    void shouldReadDockerSettingsFromEnvironmentWithoutTestcontainersPrefix() {
        userProperties.remove("docker.foo");
        environment.put("DOCKER_FOO", "some value");
        assertThat(newConfig().getEnvVarOrUserProperty("docker.foo", "default"))
            .as("reads unprefixed env vars for docker. settings")
            .isEqualTo("some value");
    }

    @Test
    void shouldNotReadDockerSettingsFromEnvironmentWithTestcontainersPrefix() {
        userProperties.remove("docker.foo");
        environment.put("TESTCONTAINERS_DOCKER_FOO", "some value");
        assertThat(newConfig().getEnvVarOrUserProperty("docker.foo", "default"))
            .as("reads unprefixed env vars for docker. settings")
            .isEqualTo("default");
    }

    @Test
    void shouldReadDockerSettingsFromUserProperties() {
        environment.remove("DOCKER_FOO");
        userProperties.put("docker.foo", "some value");
        assertThat(newConfig().getEnvVarOrUserProperty("docker.foo", "default"))
            .as("reads unprefixed user properties for docker. settings")
            .isEqualTo("some value");
    }

    @Test
    void shouldNotReadSettingIfCorrespondingEnvironmentVarIsEmptyString() {
        environment.put("DOCKER_FOO", "");
        assertThat(newConfig().getEnvVarOrUserProperty("docker.foo", "default"))
            .as("reads unprefixed env vars for docker. settings")
            .isEqualTo("default");
    }

    @Test
    void shouldNotReadDockerClientStrategyFromClasspathProperties() {
        String currentValue = newConfig().getDockerClientStrategyClassName();

        classpathProperties.setProperty("docker.client.strategy", UUID.randomUUID().toString());
        assertThat(newConfig().getDockerClientStrategyClassName())
            .as("Docker client strategy is not affected by classpath properties")
            .isEqualTo(currentValue);
    }

    @Test
    void shouldReadDockerClientStrategyFromUserProperties() {
        userProperties.setProperty("docker.client.strategy", "foo");
        assertThat(newConfig().getDockerClientStrategyClassName())
            .as("Docker client strategy is changed by user property")
            .isEqualTo("foo");
    }

    @Test
    void shouldReadDockerClientStrategyFromEnvironment() {
        userProperties.remove("docker.client.strategy");
        environment.put("TESTCONTAINERS_DOCKER_CLIENT_STRATEGY", "foo");
        assertThat(newConfig().getDockerClientStrategyClassName())
            .as("Docker client strategy is changed by env var")
            .isEqualTo("foo");
    }

    @Test
    void shouldNotUseImplicitDockerClientStrategyWhenDockerHostAndStrategyAreBothSet() {
        userProperties.put("docker.client.strategy", "foo");
        userProperties.put("docker.host", "tcp://1.2.3.4:5678");
        assertThat(newConfig().getDockerClientStrategyClassName())
            .as("Docker client strategy is can be explicitly set")
            .isEqualTo("foo");

        userProperties.remove("docker.client.strategy");

        environment.put("TESTCONTAINERS_DOCKER_CLIENT_STRATEGY", "bar");
        userProperties.put("docker.client.strategy", "foo");
        assertThat(newConfig().getDockerClientStrategyClassName())
            .as("Docker client strategy is can be explicitly set")
            .isEqualTo("bar");

        environment.put("TESTCONTAINERS_DOCKER_CLIENT_STRATEGY", "bar");
        userProperties.remove("docker.client.strategy");
        assertThat(newConfig().getDockerClientStrategyClassName())
            .as("Docker client strategy is can be explicitly set")
            .isEqualTo("bar");

        environment.remove("TESTCONTAINERS_DOCKER_CLIENT_STRATEGY");
        userProperties.put("docker.client.strategy", "foo");
        assertThat(newConfig().getDockerClientStrategyClassName())
            .as("Docker client strategy is can be explicitly set")
            .isEqualTo("foo");
    }

    @Test
    void shouldNotReadReuseFromClasspathProperties() {
        assertThat(newConfig().environmentSupportsReuse()).as("no reuse by default").isFalse();

        classpathProperties.setProperty("testcontainers.reuse.enable", "true");
        assertThat(newConfig().environmentSupportsReuse())
            .as("reuse is not affected by classpath properties")
            .isFalse();
    }

    @Test
    void shouldReadReuseFromUserProperties() {
        assertThat(newConfig().environmentSupportsReuse()).as("no reuse by default").isFalse();

        userProperties.setProperty("testcontainers.reuse.enable", "true");
        assertThat(newConfig().environmentSupportsReuse()).as("reuse enabled via user property").isTrue();
    }

    @Test
    void shouldReadReuseFromEnvironment() {
        assertThat(newConfig().environmentSupportsReuse()).as("no reuse by default").isFalse();

        userProperties.remove("testcontainers.reuse.enable");
        environment.put("TESTCONTAINERS_REUSE_ENABLE", "true");
        assertThat(newConfig().environmentSupportsReuse()).as("reuse enabled via env var").isTrue();
    }

    @Test
    void shouldNotDisableImageFromDockerfileLayerCachingByDefault() {
        assertThat(newConfig().isImageFromDockerfileNoCache()).isFalse();
    }

    @Test
    void shouldDisableImageFromDockerfileLayerCachingWithUserProperty() {
        userProperties.setProperty("imagefromdockerfile.nocache", "true");
        assertThat(newConfig().isImageFromDockerfileNoCache()).isTrue();
    }

    @Test
    void shouldDisableImageFromDockerfileLayerCachingWithClasspathProperty() {
        classpathProperties.setProperty("imagefromdockerfile.nocache", "true");
        assertThat(newConfig().isImageFromDockerfileNoCache()).isTrue();
    }

    @Test
    void shouldDisableImageFromDockerfileLayerCachingWithEnvironmentVariable() {
        environment.put("TESTCONTAINERS_IMAGEFROMDOCKERFILE_NOCACHE", "true");
        assertThat(newConfig().isImageFromDockerfileNoCache()).isTrue();
    }

    @Test
    @ResourceLock(Resources.LOCALE)
    void shouldReadEnvironmentVariablesWithTurkishDefaultLocale() {
        Locale originalLocale = Locale.getDefault();
        Locale originalDisplayLocale = Locale.getDefault(Locale.Category.DISPLAY);
        Locale originalFormatLocale = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            environment.put("TESTCONTAINERS_IMAGEFROMDOCKERFILE_NOCACHE", "true");
            assertThat(newConfig().isImageFromDockerfileNoCache()).isTrue();
        } finally {
            Locale.setDefault(originalLocale);
            Locale.setDefault(Locale.Category.DISPLAY, originalDisplayLocale);
            Locale.setDefault(Locale.Category.FORMAT, originalFormatLocale);
        }
    }

    @Test
    void shouldTrimImageNames() {
        userProperties.setProperty("ryuk.container.image", " testcontainers/ryuk:0.3.2 ");
        assertThat(newConfig().getRyukImage())
            .as("trailing whitespace was not removed from image name property")
            .isEqualTo("testcontainers/ryuk:0.3.2");
    }

    private TestcontainersConfiguration newConfig() {
        return new TestcontainersConfiguration(userProperties, classpathProperties, environment);
    }
}
