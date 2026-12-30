package org.testcontainers.images;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class TimeLimitedLoggedPullImageResultCallbackTest {

    private static final Duration PAUSE_TOLERANCE = Duration.ofMillis(200);

    private final TimeLimitedLoggedPullImageResultCallback callback = new TimeLimitedLoggedPullImageResultCallback(
        LoggerFactory.getLogger(TimeLimitedLoggedPullImageResultCallbackTest.class),
        PAUSE_TOLERANCE
    );

    @Test
    void abortsPullWhenDockerNeverResponds() {
        assertThatThrownBy(callback::awaitCompletion).isInstanceOf(InterruptedException.class);
    }

    @Test
    void abortsPullWhenDockerStopsResponding() {
        AtomicBoolean streamClosed = new AtomicBoolean();
        callback.onStart(() -> streamClosed.set(true));

        assertThatThrownBy(callback::awaitCompletion).isInstanceOf(InterruptedException.class);
        await().untilTrue(streamClosed);
    }

    @Test
    void closesStreamOfResponseThatArrivesAfterAbort() {
        assertThatThrownBy(callback::awaitCompletion).isInstanceOf(InterruptedException.class);
        AtomicBoolean streamClosed = new AtomicBoolean();

        callback.onStart(() -> streamClosed.set(true));

        await().untilTrue(streamClosed);
    }

    @Test
    void doesNotInterruptThreadWhosePullCompletedBeforeItWaited() throws Exception {
        callback.onStart(() -> {});
        callback.onComplete();

        callback.awaitCompletion();

        assertNotInterruptedLater();
    }

    @Test
    void doesNotInterruptThreadThatStoppedWaiting() throws Exception {
        assertThat(callback.awaitCompletion(1, TimeUnit.MILLISECONDS)).isFalse();

        assertNotInterruptedLater();
    }

    @Test
    void keepsPullRunningWhenTimedWaitEnds() throws Exception {
        assertThat(callback.awaitCompletion(1, TimeUnit.MILLISECONDS)).isFalse();
        AtomicBoolean streamClosed = new AtomicBoolean();

        callback.onStart(() -> streamClosed.set(true));

        assertThat(streamClosed).isFalse();
        callback.onComplete();
        assertThat(callback.awaitCompletion(1, TimeUnit.SECONDS)).isTrue();
    }

    private static void assertNotInterruptedLater() throws InterruptedException {
        TimeUnit.MILLISECONDS.sleep(PAUSE_TOLERANCE.multipliedBy(3).toMillis());
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }
}
