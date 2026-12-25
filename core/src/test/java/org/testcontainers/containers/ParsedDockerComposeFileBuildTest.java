package org.testcontainers.containers;

import com.google.common.collect.Sets;
import org.junit.jupiter.api.Test;

import java.io.File;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

class ParsedDockerComposeFileBuildTest {

    @Test
    void shouldObtainImageFromDockerfileBuildWithContextOnly() {
        File file = new File("src/test/resources/docker-compose-imagename-parsing-dockerfile-context-only.yml");
        ParsedDockerComposeFile parsedFile = new ParsedDockerComposeFile(file);
        assertThat(parsedFile.getServiceNameToImageNames())
            .as("the Dockerfile defaults to 'Dockerfile' in the build context")
            .containsExactly(entry("custom", Sets.newHashSet("postgres:16-alpine")));
    }

    @Test
    void shouldObtainImageFromDockerfileBuildWithoutContext() {
        File file = new File("src/test/resources/docker-compose-imagename-parsing-dockerfile-without-context.yml");
        ParsedDockerComposeFile parsedFile = new ParsedDockerComposeFile(file);
        assertThat(parsedFile.getServiceNameToImageNames())
            .as("the build context defaults to the directory of the compose file")
            .containsExactly(entry("custom", Sets.newHashSet("postgres:16-alpine")));
    }
}
