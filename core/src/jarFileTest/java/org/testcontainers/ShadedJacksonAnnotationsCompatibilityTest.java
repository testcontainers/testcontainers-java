package org.testcontainers;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies the shaded Jackson in the packaged jar works with jackson-annotations versions older than the
 * shaded Jackson line. Docker client models use the unshaded jackson-annotations API, so a consumer's
 * dependency management can select an older annotations jar than the one the shaded Jackson was built against.
 */
class ShadedJacksonAnnotationsCompatibilityTest {

    private static final String SHADED_DOCKER_CLIENT_CONFIG =
        "org.testcontainers.shaded.com.github.dockerjava.core.DockerClientConfig";

    private static final String DOCKER_HOST_CONFIG = "com.github.dockerjava.api.model.HostConfig";

    @ParameterizedTest(name = "jackson-annotations {0}")
    @MethodSource("annotationsJars")
    void dockerObjectMapperWorksWithOlderAnnotations(String annotationsVersion, Path annotationsJar) throws Exception {
        try (URLClassLoader loader = probeClassLoader(annotationsJar)) {
            Object objectMapper = loader
                .loadClass(SHADED_DOCKER_CLIENT_CONFIG)
                .getMethod("getDefaultObjectMapper")
                .invoke(null);

            Class<?> hostConfigClass = loader.loadClass(DOCKER_HOST_CONFIG);
            Object hostConfig = hostConfigClass.getMethod("newHostConfig").invoke(null);
            hostConfigClass.getMethod("withMemory", Long.class).invoke(hostConfig, 1024L);
            hostConfigClass.getMethod("withNetworkMode", String.class).invoke(hostConfig, "bridge");

            String json = (String) objectMapper
                .getClass()
                .getMethod("writeValueAsString", Object.class)
                .invoke(objectMapper, hostConfig);
            Object roundTripped = objectMapper
                .getClass()
                .getMethod("readValue", String.class, Class.class)
                .invoke(objectMapper, json, hostConfigClass);

            assertThat(json)
                .as("shaded ObjectMapper with jackson-annotations %s", annotationsVersion)
                .contains("\"Memory\":1024", "\"NetworkMode\":\"bridge\"");
            assertThat(hostConfigClass.getMethod("getMemory").invoke(roundTripped)).isEqualTo(1024L);
        }
    }

    static Stream<Arguments> annotationsJars() {
        return Stream.of(
            Arguments.of("2.18.6", Paths.get(System.getProperty("shadedJacksonAnnotations2186"))),
            Arguments.of("2.20", Paths.get(System.getProperty("shadedJacksonAnnotations220")))
        );
    }

    private static URLClassLoader probeClassLoader(Path annotationsJar) throws Exception {
        List<URL> classpath = new ArrayList<>();
        classpath.add(Paths.get(System.getProperty("jarFile")).toAbsolutePath().toUri().toURL());
        classpath.add(annotationsJar.toUri().toURL());
        for (String entry : System.getProperty("shadedJacksonProbeClasspath").split(File.pathSeparator)) {
            classpath.add(Paths.get(entry).toUri().toURL());
        }
        // The platform parent keeps the jarFileTest classpath (and its jackson-annotations) out of the probe.
        return new URLClassLoader(classpath.toArray(new URL[0]), ClassLoader.getSystemClassLoader().getParent());
    }
}
