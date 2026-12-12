package org.testcontainers.utility;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.Image;
import com.github.dockerjava.api.model.PruneType;
import lombok.extern.slf4j.Slf4j;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * A {@link ResourceReaper} implementation that uses {@link Runtime#addShutdownHook(Thread)}
 * to cleanup containers.
 */
@Slf4j
class JVMHookResourceReaper extends ResourceReaper {

    JVMHookResourceReaper() {
        super();
    }

    JVMHookResourceReaper(DockerClient dockerClient) {
        super(dockerClient);
    }

    @Override
    public void init() {
        setHook();
    }

    @Override
    public synchronized void performCleanup() {
        super.performCleanup();
        synchronized (DEATH_NOTE) {
            DEATH_NOTE.forEach(filters -> prune(PruneType.CONTAINERS, filters));
            DEATH_NOTE.forEach(filters -> prune(PruneType.NETWORKS, filters));
            DEATH_NOTE.forEach(filters -> prune(PruneType.VOLUMES, filters));
            DEATH_NOTE.forEach(filters -> prune(PruneType.IMAGES, filters));
        }
    }

    void prune(PruneType pruneType, List<Map.Entry<String, String>> filters) {
        String[] labels = filters
            .stream()
            .filter(it -> "label".equals(it.getKey()))
            .map(Map.Entry::getValue)
            .toArray(String[]::new);
        switch (pruneType) {
            // Docker only prunes stopped containers, so we have to do it manually
            case CONTAINERS:
                List<Container> containers = dockerClient
                    .listContainersCmd()
                    .withFilter("label", Arrays.asList(labels))
                    .withShowAll(true)
                    .exec();

                containers
                    .parallelStream()
                    .forEach(container -> {
                        dockerClient
                            .removeContainerCmd(container.getId())
                            .withForce(true)
                            .withRemoveVolumes(true)
                            .exec();
                    });
                break;
            // Don't use the image prune API: with the containerd image store, it deletes the leases of every
            // in-flight pull and build on the daemon, whatever the filters, which breaks concurrent builds.
            // See https://github.com/moby/moby/issues/53321
            case IMAGES:
                List<Image> images = dockerClient
                    .listImagesCmd()
                    .withFilter("label", Arrays.asList(labels))
                    .withDanglingFilter(true)
                    .exec();

                images.forEach(image -> {
                    try {
                        dockerClient.removeImageCmd(image.getId()).exec();
                    } catch (Exception e) {
                        log.debug("Unable to remove image {}", image.getId(), e);
                    }
                });
                break;
            default:
                dockerClient.pruneCmd(pruneType).withLabelFilter(labels).exec();
                break;
        }
    }
}
