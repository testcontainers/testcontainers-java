package org.testcontainers.containers.wait.strategy;

import org.junit.jupiter.api.Test;
import org.testcontainers.custom.TestThreadFactoryCustomizer;

import static org.assertj.core.api.Assertions.assertThat;

class AbstractWaitStrategyExecutorTest {

    @Test
    void waitStrategyThreadsAreCreatedByTheCustomizedFactory() throws Exception {
        Thread thread = AbstractWaitStrategy.EXECUTOR.submit(Thread::currentThread).get();

        assertThat(thread.getName()).startsWith("testcontainers-wait-");
        assertThat(thread.isDaemon()).isTrue();
        assertThat(TestThreadFactoryCustomizer.CREATED).contains(thread);
    }
}
