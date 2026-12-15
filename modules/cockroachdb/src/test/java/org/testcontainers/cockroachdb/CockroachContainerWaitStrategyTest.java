package org.testcontainers.cockroachdb;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.AbstractWaitStrategy;
import org.testcontainers.containers.wait.strategy.WaitAllStrategy;
import org.testcontainers.containers.wait.strategy.WaitStrategy;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CockroachContainerWaitStrategyTest {

    @Test
    void newPackagePreservesOneMinuteStartupTimeout() throws Exception {
        try (CockroachContainer container = new CockroachContainer("cockroachdb/cockroach:v26.1.1")) {
            assertWaitStrategyTimeout(container, Duration.ofMinutes(1));
        }
    }

    @Test
    void legacyPackagePreservesOneMinuteStartupTimeout() throws Exception {
        try (
            org.testcontainers.containers.CockroachContainer container = new org.testcontainers.containers.CockroachContainer(
                "cockroachdb/cockroach:v26.1.1"
            )
        ) {
            assertWaitStrategyTimeout(container, Duration.ofMinutes(1));
        }
    }

    private static void assertWaitStrategyTimeout(GenericContainer<?> container, Duration expectedTimeout)
        throws Exception {
        Method getWaitStrategy = GenericContainer.class.getDeclaredMethod("getWaitStrategy");
        getWaitStrategy.setAccessible(true);
        WaitStrategy waitStrategy = (WaitStrategy) getWaitStrategy.invoke(container);

        assertThat(waitStrategy).isInstanceOf(WaitAllStrategy.class);

        Field timeoutField = WaitAllStrategy.class.getDeclaredField("timeout");
        timeoutField.setAccessible(true);
        Duration outerTimeout = (Duration) timeoutField.get(waitStrategy);
        assertThat(outerTimeout).isEqualTo(expectedTimeout);

        Field strategiesField = WaitAllStrategy.class.getDeclaredField("strategies");
        strategiesField.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<WaitStrategy> strategies = (List<WaitStrategy>) strategiesField.get(waitStrategy);
        assertThat(strategies).hasSize(2);

        Field childTimeoutField = AbstractWaitStrategy.class.getDeclaredField("startupTimeout");
        childTimeoutField.setAccessible(true);
        for (WaitStrategy child : strategies) {
            Duration childTimeout = (Duration) childTimeoutField.get(child);
            assertThat(childTimeout).isEqualTo(expectedTimeout);
        }
    }
}
