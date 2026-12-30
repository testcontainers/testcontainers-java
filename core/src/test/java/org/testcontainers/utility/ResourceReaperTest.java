package org.testcontainers.utility;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.exception.NotFoundException;
import lombok.SneakyThrows;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionFactory;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.zeroturnaround.exec.ProcessExecutor;
import org.zeroturnaround.exec.ProcessResult;

import java.io.File;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class ResourceReaperTest {

    @Test
    void shouldCleanupWithRyuk() {
        String output = runProcess(processExecutor -> {});

        assertCleanup(output);
    }

    @Test
    void shouldCleanupWithJVM() {
        String output = runProcess(processExecutor -> {
            processExecutor.environment("TESTCONTAINERS_RYUK_DISABLED", "true");
        });

        assertCleanup(output);
    }

    @SneakyThrows
    private void assertCleanup(String output) {
        Map<String, String> labels = new ObjectMapper()
            .readValue(findMarker(output, SimpleUsage.LABELS_MARKER), Map.class);
        String danglingImageId = findMarker(output, SimpleUsage.DANGLING_IMAGE_MARKER);

        DockerClient client = DockerClientFactory.instance().client();
        ConditionFactory awaitFactory = Awaitility
            .await()
            .atMost(Duration.ofMinutes(1))
            .pollInterval(Duration.ofSeconds(1));

        List<String> labelValues = labels
            .entrySet()
            .stream()
            .map(it -> it.getKey() + "=" + it.getValue())
            .collect(Collectors.toList());

        awaitFactory.untilAsserted(() -> {
            assertThat(client.listContainersCmd().withFilter("label", labelValues).withShowAll(true).exec()).isEmpty();
        });

        awaitFactory.untilAsserted(() -> {
            assertThat(client.listNetworksCmd().withFilter("label", labelValues).exec()).isEmpty();
        });

        awaitFactory.untilAsserted(() -> {
            assertThat(client.listVolumesCmd().withFilter("label", labelValues).exec().getVolumes()).isEmpty();
        });

        awaitFactory.untilAsserted(() -> {
            assertThat(catchThrowable(() -> client.inspectImageCmd(danglingImageId).exec()))
                .isInstanceOf(NotFoundException.class);
        });
    }

    private static String findMarker(String output, String marker) {
        return Stream
            .of(output.split("\n"))
            .filter(it -> it.startsWith(marker))
            .map(it -> it.substring(marker.length()).trim())
            .findFirst()
            .get();
    }

    @SneakyThrows
    private String runProcess(Consumer<ProcessExecutor> processExecutorConsumer) {
        ProcessExecutor processExecutor = new ProcessExecutor(
            new File(System.getProperty("java.home")).toPath().resolve("bin").resolve("java").toString(),
            "-ea",
            "-classpath",
            System.getProperty("java.class.path"),
            SimpleUsage.class.getName()
        );
        processExecutor.readOutput(true);
        processExecutor.redirectOutput(System.out);
        processExecutor.redirectError(System.err);
        processExecutorConsumer.accept(processExecutor);

        ProcessResult result = processExecutor.execute();
        assertThat(result.getExitValue()).isEqualTo(0);

        return result.outputUTF8();
    }

    public static class SimpleUsage {

        static final String LABELS_MARKER = "LABELS:";

        static final String DANGLING_IMAGE_MARKER = "DANGLING_IMAGE:";

        @SneakyThrows
        @SuppressWarnings("deprecation")
        public static void main(String[] args) {
            System.out.println(
                LABELS_MARKER + new ObjectMapper().writeValueAsString(ResourceReaper.instance().getLabels())
            );

            GenericContainer<?> container = new GenericContainer<>("testcontainers/helloworld:1.1.0")
                .withNetwork(org.testcontainers.containers.Network.newNetwork())
                .withExposedPorts(8080);

            container.start();

            // An untagged image carrying the session labels, like the leftovers of a re-tagged ImageFromDockerfile build
            DockerClient client = DockerClientFactory.instance().client();
            Map<String, String> imageLabels = new HashMap<>(DockerClientFactory.DEFAULT_LABELS);
            imageLabels.putAll(ResourceReaper.instance().getLabels());
            String imageId = client.commitCmd(container.getContainerId()).withLabels(imageLabels).exec();
            System.out.println(DANGLING_IMAGE_MARKER + imageId);
        }
    }
}
