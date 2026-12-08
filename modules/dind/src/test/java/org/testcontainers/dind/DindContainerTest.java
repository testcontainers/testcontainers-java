package org.testcontainers.dind;

import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.output.Slf4jLogConsumer;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;

@Slf4j
class DindContainerTest {

    @Test
    void shouldStartWithDockerInside() throws Exception {
        try (
            // starting_did {
            DindContainer dind = new DindContainer(DockerImageName.parse("docker:28.0.1-dind"))
                .withLogConsumer(new Slf4jLogConsumer(log))
            //
        ) {
            dind.start();
            Container.ExecResult execResult = dind.execInContainer("docker", "version");
            assertThat(execResult.getExitCode()).as("docker is not working inside container").isEqualTo(0);
        }
    }
}
