package org.testcontainers.containers;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.command.InspectContainerResponse.ContainerState;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.Info;
import com.github.dockerjava.api.model.Ports;
import com.google.common.base.MoreObjects;
import com.google.common.collect.ImmutableList;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.assertj.core.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.rnorth.ducttape.unreliables.Unreliables;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.TestImages;
import org.testcontainers.containers.startupcheck.StartupCheckStrategy;
import org.testcontainers.containers.wait.strategy.AbstractWaitStrategy;
import org.testcontainers.containers.wait.strategy.LogMessageWaitStrategy;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.containers.wait.strategy.WaitStrategy;
import org.testcontainers.images.RemoteDockerImage;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assumptions.assumeThat;

class GenericContainerTest {

    @Test
    void shouldReportOOMAfterWait() {
        Info info = DockerClientFactory.instance().client().infoCmd().exec();
        // Poor man's rootless Docker detection :D
        Assumptions.assumeThat(info.getSecurityOptions()).doesNotContain("name=rootless");
        try (
            GenericContainer<?> container = new GenericContainer<>(TestImages.TINY_IMAGE)
                .withStartupCheckStrategy(new NoopStartupCheckStrategy())
                .waitingFor(new WaitForExitedState(ContainerState::getOOMKilled))
                .withCreateContainerCmdModifier(it -> {
                    it
                        .getHostConfig()
                        .withMemory(20 * FileUtils.ONE_MB)
                        .withMemorySwappiness(0L)
                        .withMemorySwap(0L)
                        .withMemoryReservation(0L)
                        .withKernelMemory(16 * FileUtils.ONE_MB);
                })
                .withCommand("sh", "-c", "A='0123456789'; for i in $(seq 0 32); do A=$A$A; done; sleep 10m")
        ) {
            assertThatThrownBy(container::start)
                .hasStackTraceContaining("Wait strategy failed. Container crashed with out-of-memory (OOMKilled)")
                .hasStackTraceContaining("Nope!");
        }
    }

    @Test
    void shouldReportErrorAfterWait() {
        try (
            GenericContainer<?> container = new GenericContainer<>(TestImages.TINY_IMAGE)
                .withStartupCheckStrategy(new NoopStartupCheckStrategy())
                .waitingFor(new WaitForExitedState(state -> state.getExitCode() > 0))
                .withCommand("sh", "-c", "usleep 100; exit 123")
        ) {
            assertThatThrownBy(container::start)
                .hasStackTraceContaining("Container startup failed for image " + TestImages.TINY_IMAGE)
                .hasStackTraceContaining("Wait strategy failed. Container exited with code 123")
                .hasStackTraceContaining("Nope!");
        }
    }

    @Test
    void shouldCopyTransferableAsFile() {
        try (
            // transferableFile {
            GenericContainer<?> container = new GenericContainer<>(TestImages.TINY_IMAGE)
                .withStartupCheckStrategy(new NoopStartupCheckStrategy())
                .withCopyToContainer(Transferable.of("test"), "/tmp/test")
                .waitingFor(new WaitForExitedState(state -> state.getExitCodeLong() > 0))
                .withCommand("sh", "-c", "grep -q test /tmp/test && exit 100")
            // }
        ) {
            assertThatThrownBy(container::start)
                .hasStackTraceContaining("Wait strategy failed. Container exited with code 100")
                .hasStackTraceContaining("Nope!");
        }
    }

    @Test
    void shouldCopyTransferableAsFileWithFileMode() {
        try (
            // transferableWithFileMode {
            GenericContainer<?> container = new GenericContainer<>(TestImages.TINY_IMAGE)
                .withStartupCheckStrategy(new NoopStartupCheckStrategy())
                .withCopyToContainer(Transferable.of("test", 0777), "/tmp/test")
                .waitingFor(new WaitForExitedState(state -> state.getExitCodeLong() > 0))
                .withCommand("sh", "-c", "ls -ll /tmp | grep '\\-rwxrwxrwx\\|test' && exit 100")
            // }
        ) {
            assertThatThrownBy(container::start)
                .hasStackTraceContaining("Wait strategy failed. Container exited with code 100")
                .hasStackTraceContaining("Nope!");
        }
    }

    @Test
    void shouldCopyTransferableAfterMountableFile() {
        try (
            GenericContainer<?> container = new GenericContainer<>(TestImages.TINY_IMAGE)
                .withStartupCheckStrategy(new NoopStartupCheckStrategy())
                .withCopyFileToContainer(MountableFile.forClasspathResource("test_copy_to_container.txt"), "/tmp/test")
                .withCopyToContainer(Transferable.of("test"), "/tmp/test")
                .waitingFor(new WaitForExitedState(state -> state.getExitCodeLong() > 0))
                .withCommand("sh", "-c", "grep -q test /tmp/test && exit 100")
        ) {
            assertThatThrownBy(container::start)
                .hasStackTraceContaining("Wait strategy failed. Container exited with code 100")
                .hasStackTraceContaining("Nope!");
        }
    }

    @Test
    void shouldOnlyPublishExposedPorts() {
        ImageFromDockerfile image = new ImageFromDockerfile("publish-multiple")
            .withDockerfileFromBuilder(builder -> {
                builder
                    .from("testcontainers/helloworld:1.1.0") //
                    .expose(8080, 8081)
                    .build();
            });
        try (GenericContainer<?> container = new GenericContainer<>(image).withExposedPorts(8080)) {
            container.start();

            InspectContainerResponse inspectedContainer = container.getContainerInfo();

            List<Integer> exposedPorts = Arrays
                .stream(inspectedContainer.getConfig().getExposedPorts())
                .map(ExposedPort::getPort)
                .collect(Collectors.toList());

            assertThat(exposedPorts).as("the exposed ports are all of those EXPOSEd by the image").contains(8080, 8081);

            Map<ExposedPort, Ports.Binding[]> hostBindings = inspectedContainer
                .getHostConfig()
                .getPortBindings()
                .getBindings();
            assertThat(hostBindings).as("only 1 port is bound on the host (published)").hasSize(1);

            Integer mappedPort = container.getMappedPort(8080);
            assertThat(mappedPort != 8080).as("port 8080 is bound to a different port on the host").isTrue();

            assertThat(catchThrowable(() -> container.getMappedPort(8081)))
                .as("trying to get a non-bound port mapping fails")
                .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void shouldWaitUntilExposedPortIsMapped() {
        ImageFromDockerfile image = new ImageFromDockerfile("publish-multiple")
            .withDockerfileFromBuilder(builder -> {
                builder
                    .from("testcontainers/helloworld:1.1.0")
                    .expose(8080, 8081) // one additional port exposed in image
                    .build();
            });

        try (
            GenericContainer container = new GenericContainer<>(image)
                .withExposedPorts(8080)
                .withCreateContainerCmdModifier(it -> it.withExposedPorts(ExposedPort.tcp(8082))) // another port exposed by modifier
        ) {
            container.start();

            assertThat(container.getExposedPorts()).as("Only withExposedPort should be exposed").hasSize(1);
            assertThat(container.getExposedPorts()).as("withExposedPort should be exposed").contains(8080);
        }
    }

    @Test
    void testArchitectureCheck() {
        assumeThat(DockerClientFactory.instance().client().versionCmd().exec().getArch()).isNotEqualTo("amd64");
        // Choose an image that is *different* from the server architecture--this ensures we always get a warning.
        final String image;
        if (DockerClientFactory.instance().client().versionCmd().exec().getArch().equals("amd64")) {
            // arm64 image
            image = "testcontainers/sshd@sha256:f701fa4ae2cd25ad2b2ea2df1aad00980f67bacdd03958a2d7d52ee63d7fb3e8";
        } else {
            // amd64 image
            image = "testcontainers/sshd@sha256:7879c6c99eeab01f1c6beb2c240d49a70430ef2d52f454765ec9707f547ef6f1";
        }

        try (GenericContainer container = new GenericContainer<>(image)) {
            // Grab a copy of everything that is logged when we start the container
            ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) container.logger();
            ListAppender<ILoggingEvent> listAppender = new ListAppender<>();
            listAppender.start();
            logger.addAppender(listAppender);

            container.start();

            String regexMatch = "The architecture '\\S+' for image .*";
            assertThat(listAppender.list)
                .describedAs(
                    "Received log list does not have a message matching '" +
                    regexMatch +
                    "': " +
                    listAppender.list.toString()
                )
                .filteredOn(event -> event.getMessage().matches(regexMatch))
                .isNotEmpty();
        }
    }

    @Test
    void shouldReturnTheProvidedImage() {
        GenericContainer container = new GenericContainer(TestImages.REDIS_IMAGE);
        assertThat(container.getImage().get()).isEqualTo("redis:6-alpine");
        container.setImage(new RemoteDockerImage(TestImages.ALPINE_IMAGE));
        assertThat(container.getImage().get()).isEqualTo("alpine:3.17");
    }

    @Test
    void shouldContainDefaultNetworkAlias() {
        try (GenericContainer<?> container = new GenericContainer<>("testcontainers/helloworld:1.1.0")) {
            container.start();
            assertThat(container.getNetworkAliases()).hasSize(1);
        }
    }

    @Test
    void shouldContainDefaultNetworkAliasWhenUsingGenericContainer() {
        try (HelloWorldContainer container = new HelloWorldContainer("testcontainers/helloworld:1.1.0")) {
            container.start();
            assertThat(container.getNetworkAliases()).hasSize(1);
        }
    }

    @Test
    void shouldContainDefaultNetworkAliasWhenUsingContainerDef() {
        try (TcHelloWorldContainer container = new TcHelloWorldContainer("testcontainers/helloworld:1.1.0")) {
            container.start();
            assertThat(container.getNetworkAliases()).hasSize(1);
        }
    }

    @Test
    void shouldRespectWaitStrategy() {
        try (
            HelloWorldLogStrategyContainer container = new HelloWorldLogStrategyContainer(
                "testcontainers/helloworld:1.1.0"
            )
        ) {
            container.setWaitStrategy(Wait.forLogMessage(".*Starting server on port.*", 1));
            container.start();
            assertThat((LogMessageWaitStrategy) container.getWaitStrategy())
                .extracting("regEx", "times")
                .containsExactly(".*Starting server on port.*", 1);
        }
    }

    @Test
    void testStartupAttemptsDoesNotLeaveContainersRunningWhenWrongWaitStrategyIsUsed() {
        try (
            GenericContainer<?> container = new GenericContainer<>(TestImages.TINY_IMAGE)
                .withLabel("waitstrategy", "wrong")
                .withStartupAttempts(3)
                .waitingFor(
                    Wait.forLogMessage("this text does not exist in logs", 1).withStartupTimeout(Duration.ofMillis(1))
                )
                .withCommand("tail", "-f", "/dev/null");
        ) {
            assertThatThrownBy(container::start).hasStackTraceContaining("Retry limit hit with exception");
        }
        assertThat(reportLeakedContainers()).isEmpty();
    }

    private static Optional<String> reportLeakedContainers() {
        @SuppressWarnings("resource") // Throws when close is attempted, as this is a global instance.
        DockerClient dockerClient = DockerClientFactory.lazyClient();

        List<Container> containers = dockerClient
            .listContainersCmd()
            .withAncestorFilter(Collections.singletonList("alpine:3.17"))
            .withLabelFilter(
                Arrays.asList(
                    DockerClientFactory.TESTCONTAINERS_SESSION_ID_LABEL + "=" + DockerClientFactory.SESSION_ID,
                    "waitstrategy=wrong"
                )
            )
            // ignore status "exited" - for example, failed containers after using `withStartupAttempts()`
            .withStatusFilter(Arrays.asList("created", "restarting", "running", "paused"))
            .exec()
            .stream()
            .collect(ImmutableList.toImmutableList());

        if (containers.isEmpty()) {
            return Optional.empty();
        }

        return Optional.of(
            String.format(
                "Leaked containers: %s",
                containers
                    .stream()
                    .map(container -> {
                        return MoreObjects
                            .toStringHelper("container")
                            .add("id", container.getId())
                            .add("image", container.getImage())
                            .add("imageId", container.getImageId())
                            .toString();
                    })
                    .collect(Collectors.joining(", ", "[", "]"))
            )
        );
    }

    static class NoopStartupCheckStrategy extends StartupCheckStrategy {

        @Override
        public StartupStatus checkStartupState(DockerClient dockerClient, String containerId) {
            return StartupStatus.SUCCESSFUL;
        }
    }

    @RequiredArgsConstructor
    @FieldDefaults(makeFinal = true)
    @Slf4j
    static class WaitForExitedState extends AbstractWaitStrategy {

        Predicate<ContainerState> predicate;

        @Override
        @SneakyThrows
        protected void waitUntilReady() {
            Unreliables.retryUntilTrue(
                5,
                TimeUnit.SECONDS,
                () -> {
                    ContainerState state = waitStrategyTarget.getCurrentContainerInfo().getState();

                    log.debug("Current state: {}", state);
                    if (!"exited".equalsIgnoreCase(state.getStatus())) {
                        Thread.sleep(100);
                        return false;
                    }
                    return predicate.test(state);
                }
            );

            throw new IllegalStateException("Nope!");
        }
    }

    static class HelloWorldContainer extends GenericContainer<HelloWorldContainer> {

        public HelloWorldContainer(String image) {
            super(DockerImageName.parse(image));
            withExposedPorts(8080);
        }
    }

    static class TcHelloWorldContainer extends GenericContainer<HelloWorldContainer> {

        public TcHelloWorldContainer(String image) {
            super(DockerImageName.parse(image));
        }

        @Override
        ContainerDef createContainerDef() {
            return new HelloWorldContainerDef();
        }

        class HelloWorldContainerDef extends ContainerDef {

            HelloWorldContainerDef() {
                addExposedTcpPort(8080);
            }
        }
    }

    static class HelloWorldLogStrategyContainer extends GenericContainer<HelloWorldContainer> {

        public HelloWorldLogStrategyContainer(String image) {
            super(DockerImageName.parse(image));
            withExposedPorts(8080);
            waitingFor(Wait.forLogMessage(".*Starting server on port.*", 2));
        }
    }

    @Test
    void withStartupTimeoutShouldNotMutateSharedDefaultWaitStrategy() {
        // Regression test for #12171: withStartupTimeout() was mutating the shared DEFAULT_WAIT_STRATEGY
        // causing all containers using the default wait strategy to share the same timeout.
        // No container startup is needed - we just verify the wait strategy instances.

        // Container with no startup timeout - should use the default wait strategy
        try (GenericContainer<?> defaultContainer = new GenericContainer<>(TestImages.TINY_IMAGE)) {
            WaitStrategy defaultWs = defaultContainer.getWaitStrategy();
            assertThat(defaultWs).isSameAs(GenericContainer.DEFAULT_WAIT_STRATEGY);
        }

        // Container with startup timeout - should get a COPY of the default wait strategy
        try (GenericContainer<?> container1 = new GenericContainer<>(TestImages.TINY_IMAGE)
                .withStartupTimeout(Duration.ofSeconds(1))) {
            WaitStrategy ws1 = container1.getWaitStrategy();
            assertThat(ws1).isNotSameAs(GenericContainer.DEFAULT_WAIT_STRATEGY);
            assertThat(ws1).isNotSameAs(GenericContainer.DEFAULT_WAIT_STRATEGY);
        }

        // Another container with different timeout - should get a DIFFERENT copy
        try (GenericContainer<?> container2 = new GenericContainer<>(TestImages.TINY_IMAGE)
                .withStartupTimeout(Duration.ofSeconds(60))) {
            WaitStrategy ws2 = container2.getWaitStrategy();
            assertThat(ws2).isNotSameAs(GenericContainer.DEFAULT_WAIT_STRATEGY);
        }

        // Verify the two timeout containers have different wait strategy instances
        try (GenericContainer<?> container1 = new GenericContainer<>(TestImages.TINY_IMAGE)
                .withStartupTimeout(Duration.ofSeconds(1));
             GenericContainer<?> container2 = new GenericContainer<>(TestImages.TINY_IMAGE)
                .withStartupTimeout(Duration.ofSeconds(60))) {
            WaitStrategy ws1 = container1.getWaitStrategy();
            WaitStrategy ws2 = container2.getWaitStrategy();
            assertThat(ws1).isNotSameAs(ws2);
            assertThat(ws1).isNotSameAs(GenericContainer.DEFAULT_WAIT_STRATEGY);
            assertThat(ws2).isNotSameAs(GenericContainer.DEFAULT_WAIT_STRATEGY);
        }
    }
}
