package org.testcontainers.images;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.dockerjava.api.model.PullResponseItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.Closeable;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class LoggedPullImageResultCallbackTest {

    private static final Logger LOGGER = (Logger) LoggerFactory.getLogger("tc.camunda/camunda:8.7.47");

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final ListAppender<ILoggingEvent> listAppender = new ListAppender<>();

    @BeforeEach
    void setUp() {
        listAppender.start();
        LOGGER.addAppender(listAppender);
        LOGGER.setLevel(Level.DEBUG);
    }

    @Test
    void logsPullCompleteOnSuccess() {
        LoggedPullImageResultCallback callback = new LoggedPullImageResultCallback(LOGGER);
        callback.onStart(noopStream());

        callback.onNext(layerProgress("small-layer", 100L, 100L));
        callback.onNext(layerStatus("small-layer", "Pull complete"));
        callback.onNext(layerStatus("big-layer", "Pull complete"));
        callback.onNext(layerStatus("", "Status: Image is up to date for camunda/camunda:8.7.47"));

        // Reset the start time so the elapsed time is guaranteed to be under one second.
        callback.start = Instant.now();
        callback.onComplete();

        List<String> messages = messages();
        assertThat(messages)
            .withFailMessage("A successful pull must be reported as complete: %s", messages)
            .anyMatch(message -> {
                // A pull that takes less than a second must not divide by zero: the rate is computed
                // using a denominator of at least 1s, so 100 bytes are reported as 100 bytes/s.
                return message.matches(
                    "Pull complete\\. 1 layers, pulled in \\d+s \\(downloaded 100 bytes at 100 bytes/s\\)"
                );
            });
        assertThat(messages).noneMatch(message -> message.contains("Pull was aborted"));
    }

    @Test
    void logsPositiveRateForSubSecondPull() {
        LoggedPullImageResultCallback callback = new LoggedPullImageResultCallback(LOGGER);
        callback.onStart(noopStream());

        callback.onNext(layerProgress("small-layer", 1024L, 1024L));
        callback.onNext(layerStatus("small-layer", "Pull complete"));

        // Reset the start time so the elapsed time is guaranteed to be under one second.
        callback.start = Instant.now();
        callback.onComplete();

        List<String> messages = messages();
        assertThat(messages)
            .withFailMessage("A sub-second pull must report a positive transfer rate: %s", messages)
            .anyMatch(message -> {
                return message.matches("Pull complete\\. 1 layers, pulled in \\d+s \\(downloaded 1 KB at 1 KB/s\\)");
            });
    }

    @Test
    void logsPullAbortedWarnWhenAbortedAfterPartialProgress() {
        // Reproduces the scenario from the bug report: 14 small layers are downloaded/pulled,
        // the big layer makes no progress, and the pull is aborted by the watchdog.
        LoggedPullImageResultCallback callback = new LoggedPullImageResultCallback(LOGGER);
        callback.onStart(noopStream());

        for (int i = 0; i < 14; i++) {
            callback.onNext(layerProgress("layer-" + i, 1024L, 8192L));
            callback.onNext(layerStatus("layer-" + i, "Download complete"));
            callback.onNext(layerStatus("layer-" + i, "Pull complete"));
        }
        // The big layer was started (progress event), but never downloaded nor pulled.
        callback.onNext(layerProgress("big-layer", 0L, 313L * 1024 * 1024));

        callback.abort();
        callback.onComplete();

        List<String> messages = messages();
        assertThat(messages)
            .withFailMessage("An aborted pull must not be reported as complete: %s", messages)
            .noneMatch(message -> message.startsWith("Pull complete."));
        assertThat(listAppender.list)
            .withFailMessage("An aborted pull must be reported as a WARN: %s", messages)
            .anyMatch(event -> {
                return (
                    event.getLevel() == Level.WARN &&
                    event
                        .getFormattedMessage()
                        .matches(
                            "Pull was aborted after \\d+s: 15 layers tracked, 14 downloaded, 14 extracted, 1 pending \\(\\d+ .* transferred\\)"
                        )
                );
            });
    }

    @Test
    void doesNotLogPullCompleteWhenStreamCompletesWithoutPullComplete() {
        // If the stream ends (e.g. connection dropped) before any layer reports completion,
        // onComplete() is still called by docker-java but nothing was actually pulled.
        LoggedPullImageResultCallback callback = new LoggedPullImageResultCallback(LOGGER);
        callback.onStart(noopStream());

        callback.onNext(layerProgress("big-layer", 1024L, 32768L));

        callback.onComplete();

        List<String> messages = messages();
        assertThat(messages).noneMatch(message -> message.startsWith("Pull complete."));
    }

    @Test
    void timeLimitedCallbackDoesNotLogPullCompleteWhenWatchdogAborts() throws Exception {
        TimeLimitedLoggedPullImageResultCallback callback = new TimeLimitedLoggedPullImageResultCallback(LOGGER);
        callback.onStart(noopStream());

        // Partial progress only, then the watchdog fires after PULL_PAUSE_TOLERANCE seconds.
        callback.onNext(layerProgress("small-layer", 1024L, 1024L));
        callback.onNext(layerStatus("small-layer", "Pull complete"));

        // Simulate the watchdog interrupt of the waiting thread.
        Thread testThread = Thread.currentThread();
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(Duration.ofSeconds(1).toMillis());
            } catch (InterruptedException ignored) {
                return;
            }
            testThread.interrupt();
        });
        watchdog.setDaemon(true);
        watchdog.start();

        try {
            callback.awaitCompletion();
        } catch (InterruptedException expected) {
            // expected - watchdog interrupted the waiting thread
        } finally {
            Thread.interrupted();
            watchdog.interrupt();
            // Complete the callback lifecycle so the scheduled watchdog is cancelled before the test exits.
            callback.abort();
            callback.onComplete();
        }

        assertThat(messages()).noneMatch(message -> message.startsWith("Pull complete."));
    }

    private List<String> messages() {
        return listAppender.list.stream().map(ILoggingEvent::getFormattedMessage).collect(Collectors.toList());
    }

    private static Closeable noopStream() {
        return () -> {};
    }

    private static PullResponseItem layerProgress(String id, long current, long total) {
        return item(
            "{\"id\":\"" +
            id +
            "\",\"status\":\"Downloading\",\"progressDetail\":{\"current\":" +
            current +
            ",\"total\":" +
            total +
            "}}"
        );
    }

    private static PullResponseItem layerStatus(String id, String status) {
        return item("{\"id\":\"" + id + "\",\"status\":\"" + status + "\"}");
    }

    private static PullResponseItem item(String json) {
        try {
            return OBJECT_MAPPER.readValue(json, PullResponseItem.class);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
