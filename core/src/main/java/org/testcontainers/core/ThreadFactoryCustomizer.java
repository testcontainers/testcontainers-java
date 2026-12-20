package org.testcontainers.core;

import java.util.concurrent.ThreadFactory;

/**
 * Callback interface that can be used to customize the {@link ThreadFactory} of threads Testcontainers creates
 * for its own use: the threads that run wait strategy port checks, start containers in parallel, watch image pulls,
 * keep the connection to Ryuk open, or start containers for the R2DBC module. Threads created by the
 * {@code duct-tape} library, and by {@code docker-java} for streaming calls, are not covered.
 * <p>
 * Implementations are discovered via the Service Provider Interface (SPI) mechanism and must be registered in
 * {@code META-INF/services/org.testcontainers.core.ThreadFactoryCustomizer}.
 * <p>
 * Most of these threads belong to pools that are shared across the JVM and that create their threads lazily, on
 * whichever thread happens to need one. A customizer lets tooling that tracks state per thread, such as a test
 * framework that attributes output to the test that produced it, keep such state from leaking into these shared
 * threads.
 */
public interface ThreadFactoryCustomizer {
    /**
     * Callback to customize a {@link ThreadFactory}.
     *
     * @param threadFactory the factory Testcontainers would otherwise use; it names the threads and makes them daemon threads
     * @return the factory to use instead, typically one that delegates to {@code threadFactory}
     */
    ThreadFactory customize(ThreadFactory threadFactory);
}
