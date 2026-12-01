package org.testcontainers.containers.wait.strategy;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

class WaitStrategyTargetTest {

    @Test
    void livenessCheckPortsFollowTheExposedPortsOrder() {
        WaitStrategyTarget target = mock(WaitStrategyTarget.class, CALLS_REAL_METHODS);
        doReturn(Arrays.asList(8090, 8091)).when(target).getExposedPorts();
        // a HashSet would iterate 50000 first, making 8091 the "first" port
        doReturn(50001).when(target).getMappedPort(8090);
        doReturn(50000).when(target).getMappedPort(8091);
        doReturn(Collections.emptyList()).when(target).getBoundPortNumbers();

        assertThat(target.getLivenessCheckPortNumbers()).containsExactly(50001, 50000);
    }

    @Test
    void boundPortsComeAfterTheExposedPorts() {
        WaitStrategyTarget target = mock(WaitStrategyTarget.class, CALLS_REAL_METHODS);
        doReturn(Collections.singletonList(8090)).when(target).getExposedPorts();
        doReturn(50001).when(target).getMappedPort(8090);
        doReturn(Collections.singletonList(40000)).when(target).getBoundPortNumbers();

        assertThat(target.getLivenessCheckPortNumbers()).containsExactly(50001, 40000);
    }
}
