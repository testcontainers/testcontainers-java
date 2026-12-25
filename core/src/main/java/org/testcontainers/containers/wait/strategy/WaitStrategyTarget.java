package org.testcontainers.containers.wait.strategy;

import org.testcontainers.containers.ContainerState;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

public interface WaitStrategyTarget extends ContainerState {
    /**
     * @return the ports on which to check if the container is ready, in the order of the exposed ports
     * followed by the bound ports, so that the first one is the first exposed port
     */
    default Set<Integer> getLivenessCheckPortNumbers() {
        final Set<Integer> result = getExposedPorts()
            .stream()
            .map(this::getMappedPort)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        result.addAll(getBoundPortNumbers());
        return result;
    }
}
