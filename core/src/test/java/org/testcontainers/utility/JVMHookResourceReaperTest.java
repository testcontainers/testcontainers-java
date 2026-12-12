package org.testcontainers.utility;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.PruneType;
import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;
import org.mockito.Mockito;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.TestImages;

import java.util.AbstractMap.SimpleEntry;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class JVMHookResourceReaperTest {

    @Test
    void shouldRemoveDanglingImagesWithoutUsingImagePrune() {
        DockerClient realClient = DockerClientFactory.instance().client();
        DockerClient client = Mockito.mock(DockerClient.class, AdditionalAnswers.delegatesTo(realClient));

        String labelKey = "org.testcontainers.test.jvm-hook-reaper";
        String labelValue = UUID.randomUUID().toString();

        // Committing a container without a tag creates a dangling image carrying the label
        String containerId = realClient
            .createContainerCmd(TestImages.TINY_IMAGE.asCanonicalNameString())
            .exec()
            .getId();
        String imageId;
        try {
            imageId =
                realClient.commitCmd(containerId).withLabels(Collections.singletonMap(labelKey, labelValue)).exec();
        } finally {
            realClient.removeContainerCmd(containerId).withForce(true).exec();
        }

        List<Map.Entry<String, String>> filter = Collections.singletonList(
            new SimpleEntry<>("label", labelKey + "=" + labelValue)
        );
        new JVMHookResourceReaper(client).prune(PruneType.IMAGES, filter);

        assertThat(catchThrowable(() -> realClient.inspectImageCmd(imageId).exec()))
            .as("dangling image with the session label is removed")
            .isInstanceOf(NotFoundException.class);

        // The image prune API deletes the leases of all in-flight pulls and builds on the daemon
        // when the containerd image store is used (https://github.com/moby/moby/issues/53321)
        verify(client, never()).pruneCmd(any());
    }
}
