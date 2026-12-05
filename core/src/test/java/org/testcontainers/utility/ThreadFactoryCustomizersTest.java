package org.testcontainers.utility;

import org.junit.jupiter.api.Test;
import org.testcontainers.core.ThreadFactoryCustomizer;
import org.testcontainers.custom.TestThreadFactoryCustomizer;
import org.testcontainers.lifecycle.Startable;
import org.testcontainers.lifecycle.Startables;

import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.ServiceConfigurationError;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class ThreadFactoryCustomizersTest {

    @Test
    void appliesRegisteredCustomizersToSharedPools() {
        AtomicReference<Thread> startedOn = new AtomicReference<>();
        Startable startable = new Startable() {
            @Override
            public void start() {
                startedOn.set(Thread.currentThread());
            }

            @Override
            public void stop() {}
        };

        Startables.deepStart(startable).join();

        assertThat(startedOn.get().getName()).startsWith("testcontainers-lifecycle-");
        assertThat(TestThreadFactoryCustomizer.CREATED).contains(startedOn.get());
    }

    @Test
    void appliesCustomizersInOrder() {
        ThreadFactory base = runnable -> new Thread(runnable, "base");
        ThreadFactoryCustomizer first = factory -> runnable -> rename(factory.newThread(runnable), "-first");
        ThreadFactoryCustomizer second = factory -> runnable -> rename(factory.newThread(runnable), "-second");

        Thread thread = ThreadFactoryCustomizers.customize(base, Arrays.asList(first, second)).newThread(() -> {});

        assertThat(thread.getName()).isEqualTo("base-first-second");
    }

    @Test
    void skipsCustomizersThatFailOrReturnNull() {
        ThreadFactory base = runnable -> new Thread(runnable, "base");
        ThreadFactoryCustomizer failing = factory -> {
            throw new IllegalStateException("boom");
        };
        ThreadFactoryCustomizer returningNull = factory -> null;

        assertThat(ThreadFactoryCustomizers.customize(base, Arrays.asList(failing, returningNull))).isSameAs(base);
        assertThat(ThreadFactoryCustomizers.customize(base, Collections.emptyList())).isSameAs(base);
    }

    @Test
    void stopsAtAProviderThatCannotBeLoaded() {
        ThreadFactoryCustomizer loaded = factory -> factory;
        ThreadFactoryCustomizer afterTheError = factory -> factory;
        Iterator<ThreadFactoryCustomizer> providers = Arrays
            .<Supplier<ThreadFactoryCustomizer>>asList(
                () -> loaded,
                () -> {
                    throw new ServiceConfigurationError("provider could not be instantiated");
                },
                () -> afterTheError
            )
            .stream()
            .map(Supplier::get)
            .iterator();

        assertThat(ThreadFactoryCustomizers.load(providers)).containsExactly(loaded);
    }

    @Test
    void doesNotRetryAProviderAfterAnError() {
        // an iterator that never moves past the failing provider, which ServiceLoader's contract allows;
        // a retry fails the test immediately, since load only catches ServiceConfigurationError
        AtomicInteger attempts = new AtomicInteger();
        Iterator<ThreadFactoryCustomizer> providers = new Iterator<ThreadFactoryCustomizer>() {
            @Override
            public boolean hasNext() {
                return true;
            }

            @Override
            public ThreadFactoryCustomizer next() {
                if (attempts.incrementAndGet() > 1) {
                    throw new AssertionError("retried the failing provider");
                }
                throw new ServiceConfigurationError("provider could not be instantiated");
            }
        };

        assertThat(ThreadFactoryCustomizers.load(providers)).isEmpty();
        assertThat(attempts).hasValue(1);
    }

    @Test
    void stopsWhenTheProvidersCannotBeListed() {
        ThreadFactoryCustomizer loaded = factory -> factory;
        Iterator<ThreadFactoryCustomizer> providers = new Iterator<ThreadFactoryCustomizer>() {
            private boolean returned = false;

            @Override
            public boolean hasNext() {
                if (returned) {
                    throw new ServiceConfigurationError("unreadable provider configuration");
                }
                return true;
            }

            @Override
            public ThreadFactoryCustomizer next() {
                returned = true;
                return loaded;
            }
        };

        assertThat(ThreadFactoryCustomizers.load(providers)).containsExactly(loaded);
    }

    @Test
    void stopsWhenAProviderCannotBeLinkedInNext() {
        // Java 8's ServiceLoader lets a provider's linkage failure, such as a missing superclass, escape from next()
        ThreadFactoryCustomizer loaded = factory -> factory;
        Iterator<ThreadFactoryCustomizer> providers = Arrays
            .<Supplier<ThreadFactoryCustomizer>>asList(
                () -> loaded,
                () -> {
                    throw new NoClassDefFoundError("com/example/MissingSuperclass");
                }
            )
            .stream()
            .map(Supplier::get)
            .iterator();

        assertThat(ThreadFactoryCustomizers.load(providers)).containsExactly(loaded);
    }

    @Test
    void stopsWhenAProviderCannotBeLinkedInHasNext() {
        // later versions load the provider class ahead of time, so the same failure escapes from hasNext()
        ThreadFactoryCustomizer loaded = factory -> factory;
        Iterator<ThreadFactoryCustomizer> providers = new Iterator<ThreadFactoryCustomizer>() {
            private boolean returned = false;

            @Override
            public boolean hasNext() {
                if (returned) {
                    throw new NoClassDefFoundError("com/example/MissingSuperclass");
                }
                return true;
            }

            @Override
            public ThreadFactoryCustomizer next() {
                returned = true;
                return loaded;
            }
        };

        assertThat(ThreadFactoryCustomizers.load(providers)).containsExactly(loaded);
    }

    @Test
    void skipsCustomizersThatCannotBeLinked() {
        ThreadFactory base = runnable -> new Thread(runnable, "base");
        ThreadFactoryCustomizer unlinkable = factory -> {
            throw new NoClassDefFoundError("com/example/MissingDependency");
        };

        assertThat(ThreadFactoryCustomizers.customize(base, Collections.singletonList(unlinkable))).isSameAs(base);
    }

    private static Thread rename(Thread thread, String suffix) {
        thread.setName(thread.getName() + suffix);
        return thread;
    }
}
