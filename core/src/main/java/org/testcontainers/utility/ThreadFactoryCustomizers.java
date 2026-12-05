package org.testcontainers.utility;

import lombok.extern.slf4j.Slf4j;
import org.testcontainers.UnstableAPI;
import org.testcontainers.core.ThreadFactoryCustomizer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.concurrent.ThreadFactory;

/**
 * Applies the {@link ThreadFactoryCustomizer}s registered via SPI to the thread factories Testcontainers uses
 * for its own threads.
 */
@UnstableAPI
@Slf4j
public final class ThreadFactoryCustomizers {

    private ThreadFactoryCustomizers() {}

    /**
     * Returns {@code threadFactory} customized by every registered {@link ThreadFactoryCustomizer}, in the order
     * they are found. A customizer that throws, including a {@link LinkageError} such as a missing class, or returns
     * {@code null} is skipped.
     */
    public static ThreadFactory customize(ThreadFactory threadFactory) {
        return customize(threadFactory, Holder.CUSTOMIZERS);
    }

    static ThreadFactory customize(ThreadFactory threadFactory, Iterable<ThreadFactoryCustomizer> customizers) {
        ThreadFactory customized = threadFactory;
        for (ThreadFactoryCustomizer customizer : customizers) {
            try {
                ThreadFactory next = customizer.customize(customized);
                if (next != null) {
                    customized = next;
                } else {
                    log.warn("Ignoring null ThreadFactory returned by {}", customizer.getClass().getName());
                }
            } catch (Exception | LinkageError e) {
                log.warn("Ignoring ThreadFactoryCustomizer {} that failed", customizer.getClass().getName(), e);
            }
        }
        return customized;
    }

    /**
     * Collects the customizers from {@code providers}, in order. If a provider can't be loaded, or the providers can't
     * be listed any further, loading stops with a warning and the customizers loaded so far are kept. It stops rather
     * than skipping to the next provider because {@link ServiceLoader} doesn't guarantee that its iterator recovers
     * after an error. Besides {@link ServiceConfigurationError}, a provider that can't be linked, for example because a
     * class it needs is missing, makes {@link ServiceLoader} throw a {@link LinkageError}, from {@code next()} on Java 8
     * and from {@code hasNext()} on later versions, so that is handled the same way. This never throws, since it runs
     * while the shared pools are being initialized.
     */
    static List<ThreadFactoryCustomizer> load(Iterator<ThreadFactoryCustomizer> providers) {
        List<ThreadFactoryCustomizer> customizers = new ArrayList<>();
        try {
            while (providers.hasNext()) {
                customizers.add(providers.next());
            }
        } catch (ServiceConfigurationError | LinkageError e) {
            log.warn(
                "Stopped loading ThreadFactoryCustomizers after an error, keeping the {} loaded",
                customizers.size(),
                e
            );
        }
        return Collections.unmodifiableList(customizers);
    }

    // loaded once, on first use, so that customizers are in place before the first shared pool is created
    private static final class Holder {

        private static final List<ThreadFactoryCustomizer> CUSTOMIZERS = load(
            ServiceLoader.load(ThreadFactoryCustomizer.class).iterator()
        );
    }
}
