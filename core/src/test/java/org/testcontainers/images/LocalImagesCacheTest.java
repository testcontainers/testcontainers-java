package org.testcontainers.images;

import com.github.dockerjava.api.model.Image;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.testcontainers.utility.DockerImageName;

import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;

class LocalImagesCacheTest {

    private static final String DIGEST = "sha256:" + String.join("", Collections.nCopies(64, "a"));

    @AfterEach
    void tearDown() {
        LocalImagesCacheAccessor.clearCache();
    }

    @Test
    void shouldIndexImagesByTag() {
        Image image = image(1_000L, new String[] { "alpine:3.20" }, null);

        LocalImagesCache.INSTANCE.populateFromList(Collections.singletonList(image));

        assertThat(LocalImagesCache.INSTANCE.cache).containsOnlyKeys(DockerImageName.parse("alpine:3.20"));
    }

    @Test
    void shouldIndexImagesByDigest() {
        Image image = image(1_000L, new String[] { "alpine:3.20" }, new String[] { "alpine@" + DIGEST });

        LocalImagesCache.INSTANCE.populateFromList(Collections.singletonList(image));

        assertThat(LocalImagesCache.INSTANCE.cache)
            .containsOnlyKeys(DockerImageName.parse("alpine:3.20"), new DockerImageName("alpine@" + DIGEST));
    }

    @Test
    void shouldIndexImagesThatOnlyHaveDigests() {
        Image image = image(1_000L, null, new String[] { "alpine@" + DIGEST });

        LocalImagesCache.INSTANCE.populateFromList(Collections.singletonList(image));

        assertThat(LocalImagesCache.INSTANCE.cache).containsOnlyKeys(new DockerImageName("alpine@" + DIGEST));
    }

    @Test
    void shouldSkipImagesWithoutTagsAndDigests() {
        Image image = image(1_000L, null, null);

        LocalImagesCache.INSTANCE.populateFromList(Collections.singletonList(image));

        assertThat(LocalImagesCache.INSTANCE.cache).isEmpty();
    }

    @Test
    void shouldTolerateDuplicateReferences() {
        Image image = image(
            1_000L,
            new String[] { "alpine:3.20", "alpine:3.20" },
            new String[] { "alpine@" + DIGEST, "alpine@" + DIGEST }
        );

        LocalImagesCache.INSTANCE.populateFromList(Collections.singletonList(image));

        assertThat(LocalImagesCache.INSTANCE.cache).hasSize(2);
    }

    private static Image image(Long created, String[] repoTags, String[] repoDigests) {
        Image image = Mockito.mock(Image.class);
        Mockito.when(image.getCreated()).thenReturn(created);
        Mockito.when(image.getRepoTags()).thenReturn(repoTags);
        Mockito.when(image.getRepoDigests()).thenReturn(repoDigests);
        return image;
    }
}
