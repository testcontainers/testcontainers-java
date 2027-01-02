package org.testcontainers.images;

import com.github.dockerjava.api.command.PullImageResultCallback;
import com.github.dockerjava.api.model.PullResponseItem;
import org.slf4j.Logger;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.utility.TestcontainersConfiguration;

import java.io.Closeable;
import java.io.IOException;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@link PullImageResultCallback} with improved logging of pull progress and a 'watchdog' which will abort the pull
 * if progress is not being made, to prevent a hanging test
 */
public class TimeLimitedLoggedPullImageResultCallback extends LoggedPullImageResultCallback {

    private static final AtomicInteger THREAD_ID = new AtomicInteger(0);

    private static final ScheduledExecutorService PROGRESS_WATCHDOG_EXECUTOR = Executors.newScheduledThreadPool(
        0,
        runnable -> {
            Thread t = new Thread(DockerClientFactory.TESTCONTAINERS_THREAD_GROUP, runnable);
            t.setDaemon(true);
            t.setName("testcontainers-pull-watchdog-" + THREAD_ID.incrementAndGet());
            return t;
        }
    );

    private static final Duration PULL_PAUSE_TOLERANCE = Duration.ofSeconds(
        TestcontainersConfiguration.getInstance().getImagePullPauseTimeout()
    );

    private final Logger logger;

    private final Duration pauseTolerance;

    // A future which, if it ever fires, will kill the pull
    private ScheduledFuture<?> nextCheckForProgress;

    // Set once the pull has completed, failed or been aborted; the watchdog must not be armed after that
    private boolean finished;

    // All threads that are 'awaiting' this pull
    private final Set<Thread> waitingThreads = new HashSet<>();

    public TimeLimitedLoggedPullImageResultCallback(Logger logger) {
        this(logger, PULL_PAUSE_TOLERANCE);
    }

    TimeLimitedLoggedPullImageResultCallback(Logger logger, Duration pauseTolerance) {
        super(logger);
        this.logger = logger;
        this.pauseTolerance = pauseTolerance;
    }

    @Override
    public TimeLimitedLoggedPullImageResultCallback awaitCompletion() throws InterruptedException {
        startWaiting();
        try {
            super.awaitCompletion();
            return this;
        } finally {
            stopWaiting();
        }
    }

    @Override
    public boolean awaitCompletion(long timeout, TimeUnit timeUnit) throws InterruptedException {
        startWaiting();
        try {
            return super.awaitCompletion(timeout, timeUnit);
        } finally {
            stopWaiting();
        }
    }

    @Override
    public void onNext(PullResponseItem item) {
        if (item.getProgressDetail() != null) {
            resetProgressWatchdog(false);
        }
        super.onNext(item);
    }

    @Override
    public void onStart(Closeable stream) {
        resetProgressWatchdog(false);
        super.onStart(stream);
        if (isFinished()) {
            // Docker answered only after the pull had been aborted
            closeQuietly();
        }
    }

    @Override
    public void onError(Throwable throwable) {
        resetProgressWatchdog(true);
        super.onError(throwable);
    }

    @Override
    public void onComplete() {
        resetProgressWatchdog(true);
        super.onComplete();
    }

    /*
     * Docker sends no response at all until the registry has answered, so onStart may never be called.
     * The watchdog therefore has to be running as soon as a thread waits for the pull.
     */
    private synchronized void startWaiting() {
        waitingThreads.add(Thread.currentThread());
        if (nextCheckForProgress == null) {
            resetProgressWatchdog(false);
        }
    }

    private synchronized void stopWaiting() {
        waitingThreads.remove(Thread.currentThread());
    }

    private synchronized boolean isFinished() {
        return finished;
    }

    /*
     * This method schedules a future task which will interrupt the waiting waiting threads if ever fired.
     * Every time this method is called (from startWaiting, onStart or onNext), the task is cancelled and recreated 30s in
     * the future, ensuring that it will only fire if the method stops being called regularly (e.g. if the pull has hung).
     */
    private synchronized void resetProgressWatchdog(boolean isFinished) {
        finished |= isFinished;
        if (nextCheckForProgress != null && !nextCheckForProgress.isCancelled()) {
            nextCheckForProgress.cancel(false);
        }
        if (!finished) {
            nextCheckForProgress =
                PROGRESS_WATCHDOG_EXECUTOR.schedule(this::abortPull, pauseTolerance.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    private void abortPull() {
        synchronized (this) {
            if (finished) {
                return;
            }
            finished = true;
            logger.error("Docker image pull has not made progress in {}s - aborting pull", pauseTolerance.getSeconds());
            // Interrupt any threads that are waiting, before closing streams, because the stream can take
            //  an indeterminate amount of time to close
            waitingThreads.forEach(Thread::interrupt);
        }
        closeQuietly();
    }

    private void closeQuietly() {
        try {
            close();
        } catch (IOException ignored) {
            // no action
        }
    }
}
