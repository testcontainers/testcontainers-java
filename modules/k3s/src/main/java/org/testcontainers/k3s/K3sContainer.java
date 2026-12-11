package org.testcontainers.k3s;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.model.AccessMode;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.SELContext;
import com.github.dockerjava.api.model.Volume;
import lombok.SneakyThrows;
import org.apache.commons.io.IOUtils;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Testcontainers implementation for K3S
 * <p>
 * Supported image: {@code rancher/k3s}
 */
public class K3sContainer extends GenericContainer<K3sContainer> {

    public static int KUBE_SECURE_PORT = 6443;

    public static int RANCHER_WEBHOOK_PORT = 8443;

    private static final String CGROUP_FS_PATH = "/sys/fs/cgroup";

    private String kubeConfigYaml;

    private boolean privateCgroupNamespace = false;

    @SuppressWarnings("resource")
    public K3sContainer(DockerImageName dockerImageName) {
        super(dockerImageName);
        dockerImageName.assertCompatibleWith(DockerImageName.parse("rancher/k3s"));

        addExposedPorts(KUBE_SECURE_PORT, RANCHER_WEBHOOK_PORT);
        setPrivilegedMode(true);
        withCreateContainerCmdModifier(cmd -> {
            HostConfig hostConfig = Objects.requireNonNull(cmd.getHostConfig());
            if (privateCgroupNamespace) {
                // k3s only moves itself out of the root cgroup of the namespace when it runs as PID 1
                hostConfig.withCgroupnsMode("private").withInit(false);
            } else {
                List<Bind> binds = new ArrayList<>(Arrays.asList(hostConfig.getBinds()));
                binds.add(new Bind(CGROUP_FS_PATH, new Volume(CGROUP_FS_PATH), AccessMode.rw, SELContext.shared));
                hostConfig.withCgroupnsMode("host").withBinds(binds);
            }
        });

        Map<String, String> tmpFsMapping = new HashMap<>();
        tmpFsMapping.put("/run", "");
        tmpFsMapping.put("/var/run", "");
        setTmpFsMapping(tmpFsMapping);

        setCommand("server", "--disable=traefik", "--tls-san=" + this.getHost());
        setWaitStrategy(Wait.forLogMessage(".*Node controller sync successful.*", 1));
    }

    /**
     * Runs k3s in a private cgroup namespace, without mounting the cgroup filesystem of the Docker host.
     * <p>
     * By default, k3s creates the cgroups of its pods at the root of the cgroup hierarchy of the Docker host. K3s
     * containers on the same Docker host then share them, and their kubelets remove each other's pods. With a private
     * cgroup namespace, each cluster keeps its cgroups under its own container, so CPU and memory limits of the
     * container also apply to its pods.
     * <p>
     * k3s moves itself out of the root cgroup of the namespace only when it runs as PID 1 of the container and outside
     * a user namespace, which needs k3s v1.22.2+k3s2 or later (v1.21.5+k3s2 or later on the 1.21 line). Without that,
     * for example with older k3s versions or with images that start k3s from a wrapper script, the kubelet fails to
     * start.
     *
     * @return this
     */
    public K3sContainer withPrivateCgroupNamespace() {
        this.privateCgroupNamespace = true;
        return self();
    }

    @Override
    protected void containerIsStarted(InspectContainerResponse containerInfo) {
        String rawKubeConfig = copyFileFromContainer(
            "/etc/rancher/k3s/k3s.yaml",
            is -> IOUtils.toString(is, StandardCharsets.UTF_8)
        );
        String serverUrl = "https://" + this.getHost() + ":" + this.getMappedPort(KUBE_SECURE_PORT);
        kubeConfigYaml = kubeConfigWithServerUrl(rawKubeConfig, serverUrl);
    }

    /**
     * Return the kubernetes client configuration to access k3s from the host machine.
     *
     * @return the kubeConfig yaml.
     */
    public String getKubeConfigYaml() {
        return kubeConfigYaml;
    }

    /**
     * Generate a kubernetes client configuration for use on a docker internal network. The kubeConfig can be used by
     * another docker container running in the same network as the k3s container. For access from the host, use
     * the {@link #getKubeConfigYaml()} method instead.
     *
     * @param networkAlias a valid network alias of the k3s container.
     * @return the kubeConfig yaml.
     */
    public String generateInternalKubeConfigYaml(String networkAlias) {
        if (this.getNetworkAliases().contains(networkAlias)) {
            String serverUrl = "https://" + networkAlias + ":" + KUBE_SECURE_PORT;
            return kubeConfigWithServerUrl(kubeConfigYaml, serverUrl);
        } else {
            throw new IllegalArgumentException(networkAlias + " is not a network alias for k3s container");
        }
    }

    @SneakyThrows
    private String kubeConfigWithServerUrl(String kubeConfigYaml, String serverUrl) {
        ObjectMapper objectMapper = new ObjectMapper(new YAMLFactory());

        ObjectNode kubeConfigObjectNode = objectMapper.readValue(kubeConfigYaml, ObjectNode.class);

        JsonNode clusterNode = kubeConfigObjectNode.at("/clusters/0/cluster");
        if (!clusterNode.isObject()) {
            throw new IllegalStateException("'/clusters/0/cluster' expected to be an object");
        }
        ObjectNode clusterConfig = (ObjectNode) clusterNode;
        clusterConfig.replace("server", new TextNode(serverUrl));

        kubeConfigObjectNode.set("current-context", new TextNode("default"));

        return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(kubeConfigObjectNode);
    }
}
