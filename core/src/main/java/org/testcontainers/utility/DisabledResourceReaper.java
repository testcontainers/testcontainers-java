package org.testcontainers.utility;

import java.util.Map;

/**
 * A {@link ResourceReaper} implementation that performs no automatic cleanup at all, neither via Ryuk nor via a
 * JVM shutdown hook. Explicit cleanup, such as {@code container.stop()} or try-with-resources, is unaffected,
 * since it is implemented directly on {@link ResourceReaper} and does not depend on either mechanism.
 */
class DisabledResourceReaper extends ResourceReaper {

    @Override
    public void registerLabelsFilterForCleanup(Map<String, String> labels) {
        // no-op: nothing should be scheduled for background cleanup
    }

    @Override
    @Deprecated
    public void registerContainerForCleanup(String containerId, String imageName) {
        // no-op: do not install the JVM shutdown hook
    }

    @Override
    @Deprecated
    public void registerNetworkIdForCleanup(String id) {
        // no-op: do not install the JVM shutdown hook
    }

    @Override
    @Deprecated
    public void registerImageForCleanup(String dockerImageName) {
        // no-op: do not install the JVM shutdown hook
    }
}
