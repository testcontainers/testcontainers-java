package org.testcontainers.k3s;

import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.client.Config;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.output.Slf4jLogConsumer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.utility.DockerImageName;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

@Slf4j
class PrivateCgroupNamespaceK3sContainerTest {

    @Test
    void shouldKeepPodCgroupsOfClustersOnTheSameDockerHostApart() throws Exception {
        assumeThat(DockerClientFactory.instance().getInfo().getCGroupVersion())
            .as("the pod cgroup paths checked below are cgroup v2 paths")
            .isEqualTo("2");

        try (
            // private_cgroup_namespace {
            K3sContainer first = new K3sContainer(DockerImageName.parse("rancher/k3s:v1.37.3-k3s1"))
                .withPrivateCgroupNamespace()
                .withLogConsumer(new Slf4jLogConsumer(log));
            // }
            K3sContainer second = new K3sContainer(DockerImageName.parse("rancher/k3s:v1.37.3-k3s1"))
                .withPrivateCgroupNamespace()
                .withLogConsumer(new Slf4jLogConsumer(log))
        ) {
            Startables.deepStart(first, second).join();

            String firstPodUid = startPod(first);
            String secondPodUid = startPod(second);

            assertThat(getBestEffortPodCgroups(first))
                .contains("pod" + firstPodUid)
                .doesNotContain("pod" + secondPodUid);
            assertThat(getBestEffortPodCgroups(second))
                .contains("pod" + secondPodUid)
                .doesNotContain("pod" + firstPodUid);
        }
    }

    private static String startPod(K3sContainer k3s) {
        try (
            KubernetesClient client = new KubernetesClientBuilder()
                .withConfig(Config.fromKubeconfig(k3s.getKubeConfigYaml()))
                .build()
        ) {
            // no resource requests, so the pod lands in the BestEffort QoS class
            Pod pod = new PodBuilder()
                .withNewMetadata()
                .withName("helloworld")
                .withNamespace("default")
                .endMetadata()
                .withNewSpec()
                .addNewContainer()
                .withName("helloworld")
                .withImage("testcontainers/helloworld:1.1.0")
                .endContainer()
                .endSpec()
                .build();
            client.pods().resource(pod).create();
            return client
                .pods()
                .inNamespace("default")
                .withName("helloworld")
                .waitUntilReady(60, TimeUnit.SECONDS)
                .getMetadata()
                .getUid();
        }
    }

    private static String getBestEffortPodCgroups(K3sContainer k3s) throws Exception {
        Container.ExecResult result = k3s.execInContainer("ls", "/sys/fs/cgroup/kubepods/besteffort");
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        return result.getStdout();
    }
}
