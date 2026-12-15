package org.testcontainers.containers.output;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.testcontainers.TestImages;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;

import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class ContainerLogsTest {

    @Test
    @Disabled("fails due to the timing of the shell's decision to flush")
    void getLogsReturnsAllLogsToDate() {
        try (GenericContainer<?> container = shortLivedContainer()) {
            container.start();

            final String logs = container.getLogs();
            assertThat(logs).as("stdout and stderr are reflected in the returned logs").isEqualTo("stdout\nstderr");
        }
    }

    @Test
    void getLogsContainsBothOutputTypes() {
        try (GenericContainer<?> container = shortLivedContainer()) {
            container.start();

            // docsGetAllLogs {
            final String logs = container.getLogs();
            // }
            assertThat(logs).as("stdout is reflected in the returned logs").contains("stdout");
            assertThat(logs).as("stderr is reflected in the returned logs").contains("stderr");
        }
    }

    @Test
    void getLogsReturnsStdOutToDate() {
        try (GenericContainer<?> container = shortLivedContainer()) {
            container.start();

            // docsGetStdOut {
            final String logs = container.getLogs(OutputFrame.OutputType.STDOUT);
            // }
            assertThat(logs).as("stdout is reflected in the returned logs").contains("stdout");
        }
    }

    @Test
    void getLogsReturnsStdErrToDate() {
        try (GenericContainer<?> container = shortLivedContainer()) {
            container.start();

            // docsGetStdErr {
            final String logs = container.getLogs(OutputFrame.OutputType.STDERR);
            // }
            assertThat(logs).as("stderr is reflected in the returned logs").contains("stderr");
        }
    }

    @Test
    void getLogsForLongRunningContainer() throws InterruptedException {
        try (GenericContainer<?> container = longRunningContainer()) {
            container.start();

            Thread.sleep(1000L);

            final String logs = container.getLogs(OutputFrame.OutputType.STDOUT);
            assertThat(logs).as("stdout is reflected in the returned logs for a running container").contains("seq=0");
        }
    }

    @Test
    void logsBothStreamsAtInfoByDefault() {
        try (GenericContainer<?> container = shortLivedContainer()) {
            container.start();
            Logger logger = new LoggerContext().getLogger("container");
            ListAppender<ILoggingEvent> logs = captureLogs(logger);

            // docsSlf4jDefault {
            Slf4jLogConsumer logConsumer = new Slf4jLogConsumer(logger);
            container.followOutput(logConsumer);
            // }

            assertLogLevels(logs, Level.INFO);
        }
    }

    @Test
    void logsStderrAtErrorWhenStreamsAreSeparated() {
        try (GenericContainer<?> container = shortLivedContainer()) {
            container.start();
            Logger logger = new LoggerContext().getLogger("container");
            ListAppender<ILoggingEvent> logs = captureLogs(logger);

            // docsSlf4jSeparate {
            Slf4jLogConsumer logConsumer = new Slf4jLogConsumer(logger).withSeparateOutputStreams();
            container.followOutput(logConsumer);
            // }

            assertLogLevels(logs, Level.ERROR);
        }
    }

    private static ListAppender<ILoggingEvent> captureLogs(Logger logger) {
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.list = new CopyOnWriteArrayList<>();
        logs.start();
        logger.addAppender(logs);
        return logs;
    }

    private static void assertLogLevels(ListAppender<ILoggingEvent> logs, Level stderrLevel) {
        await().untilAsserted(() -> assertThat(logs.list).hasSize(2));
        assertThat(logs.list)
            .filteredOn(event -> event.getFormattedMessage().endsWith("stdout"))
            .extracting(ILoggingEvent::getLevel)
            .containsExactly(Level.INFO);
        assertThat(logs.list)
            .filteredOn(event -> event.getFormattedMessage().endsWith("stderr"))
            .extracting(ILoggingEvent::getLevel)
            .containsExactly(stderrLevel);
    }

    private static GenericContainer<?> shortLivedContainer() {
        return new GenericContainer<>(TestImages.ALPINE_IMAGE)
            .withCommand("/bin/sh", "-c", "echo -n 'stdout' && echo -n 'stderr' 1>&2")
            .withStartupCheckStrategy(new OneShotStartupCheckStrategy());
    }

    private static GenericContainer<?> longRunningContainer() {
        return new GenericContainer<>(TestImages.ALPINE_IMAGE).withCommand("ping -c 100 127.0.0.1");
    }
}
