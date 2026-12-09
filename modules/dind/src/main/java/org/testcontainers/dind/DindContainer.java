package org.testcontainers.dind;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.util.HashMap;
import java.util.Map;

/**
 * Testcontainers implementation for DinD
 */
public class DindContainer extends GenericContainer<DindContainer> {

    private static final DockerImageName DEFAULT_IMAGE_NAME = DockerImageName.parse("docker");

    public static int DEFAULT_DOCKER_DAEMON_PORT_NUMBER = 2375;

    public DindContainer(String dockerImageName) {
        this(DockerImageName.parse(dockerImageName));
    }

    public DindContainer(DockerImageName dockerImageName) {
        super(dockerImageName);
        dockerImageName.assertCompatibleWith(DEFAULT_IMAGE_NAME);
        addExposedPorts(DEFAULT_DOCKER_DAEMON_PORT_NUMBER);
        setPrivilegedMode(true);
        addEnv("DOCKER_HOST", "tcp://localhost:" + DEFAULT_DOCKER_DAEMON_PORT_NUMBER);
        withCreateContainerCmdModifier(cmd -> {
            cmd.getHostConfig().withCgroupnsMode("host");
        });
        Map<String, String> tmpFsMapping = new HashMap<>();
        tmpFsMapping.put("/run", "");
        tmpFsMapping.put("/var/run", "");
        setTmpFsMapping(tmpFsMapping);

        setCommand("dockerd", "-H", "tcp://0.0.0.0:" + DEFAULT_DOCKER_DAEMON_PORT_NUMBER, "--tls=false");
        setWaitStrategy(Wait.forHttp("/_ping").forPort(DEFAULT_DOCKER_DAEMON_PORT_NUMBER).forStatusCode(200));
    }
}
