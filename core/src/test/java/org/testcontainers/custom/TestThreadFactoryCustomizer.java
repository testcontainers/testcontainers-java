package org.testcontainers.custom;

import org.testcontainers.core.ThreadFactoryCustomizer;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ThreadFactory;

public class TestThreadFactoryCustomizer implements ThreadFactoryCustomizer {

    public static final Set<Thread> CREATED = Collections.synchronizedSet(
        Collections.newSetFromMap(new WeakHashMap<>())
    );

    @Override
    public ThreadFactory customize(ThreadFactory threadFactory) {
        return runnable -> {
            Thread thread = threadFactory.newThread(runnable);
            CREATED.add(thread);
            return thread;
        };
    }
}
