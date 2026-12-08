package org.testcontainers.images;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.PullImageCmd;
import com.github.dockerjava.api.command.VersionCmd;
import com.github.dockerjava.api.exception.DockerClientException;
import com.github.dockerjava.api.exception.InternalServerErrorException;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.Version;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.ContainerFetchException;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.ImageNameSubstitutor;

import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RemoteDockerImagePullTest {

    private static final DockerImageName IMAGE = DockerImageName.parse("example/image:1.0");

    private static final String NO_MATCHING_MANIFEST =
        "no matching manifest for linux/arm64/v8 in the manifest list entries";

    private final DockerClient dockerClient = mock(DockerClient.class);

    private final PullImageCmd pullImageCmd = mock(PullImageCmd.class);

    private final VersionCmd versionCmd = mock(VersionCmd.class);

    private final Version daemonVersion = mock(Version.class);

    private final RemoteDockerImage image = new RemoteDockerImage(
        CompletableFuture.completedFuture(IMAGE),
        PullPolicy.alwaysPull(),
        ImageNameSubstitutor.noop(),
        dockerClient
    );

    @BeforeEach
    void setUp() {
        when(dockerClient.pullImageCmd(IMAGE.getUnversionedPart())).thenReturn(pullImageCmd);
        when(pullImageCmd.withTag(IMAGE.getVersionPart())).thenReturn(pullImageCmd);
        when(pullImageCmd.withPlatform("linux/amd64")).thenReturn(pullImageCmd);
        when(dockerClient.versionCmd()).thenReturn(versionCmd);
        when(versionCmd.exec()).thenReturn(daemonVersion);
    }

    @Test
    void fallsBackForClassicManifestMismatchOnArm64() throws InterruptedException {
        assertFallback("arm64", new DockerClientException("Could not pull image: " + NO_MATCHING_MANIFEST));
    }

    @Test
    void fallsBackForContainerdManifestMismatchOnAarch64() throws InterruptedException {
        assertFallback(
            "aarch64",
            new NotFoundException("{\"message\":\"no match for platform in manifest: not found\"}")
        );
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = { "amd64", "ppc64le", "s390x", "arm" })
    void doesNotFallBackForOtherOrUnknownDaemonArchitectures(String architecture) throws InterruptedException {
        when(daemonVersion.getArch()).thenReturn(architecture);
        NotFoundException failure = new NotFoundException(NO_MATCHING_MANIFEST);
        TimeLimitedLoggedPullImageResultCallback callback = failedPull(failure);
        when(pullImageCmd.exec(any(TimeLimitedLoggedPullImageResultCallback.class))).thenReturn(callback);

        assertThatThrownBy(image::get).isSameAs(failure);
        verify(pullImageCmd, never()).withPlatform(anyString());
        verify(versionCmd).exec();
    }

    @Test
    void doesNotFallBackForRegistryQuotaErrors() throws InterruptedException {
        DockerClientException failure = new DockerClientException(
            "Could not pull image: toomanyrequests: Quota exceeded"
        );
        TimeLimitedLoggedPullImageResultCallback callback = failedPull(failure);
        when(pullImageCmd.exec(any(TimeLimitedLoggedPullImageResultCallback.class))).thenReturn(callback);

        assertThatThrownBy(image::get).isInstanceOf(ContainerFetchException.class).hasCause(failure);
        verify(pullImageCmd, never()).withPlatform(anyString());
        verify(dockerClient, never()).versionCmd();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = { "manifest unknown", "unsupported platform", "no matching manifest for requested tag" })
    void doesNotFallBackForUnrecognizedErrors(String message) throws InterruptedException {
        NotFoundException failure = new NotFoundException(message);
        TimeLimitedLoggedPullImageResultCallback callback = failedPull(failure);
        when(pullImageCmd.exec(any(TimeLimitedLoggedPullImageResultCallback.class))).thenReturn(callback);

        assertThatThrownBy(image::get).isSameAs(failure);
        verify(pullImageCmd, never()).withPlatform(anyString());
        verify(dockerClient, never()).versionCmd();
    }

    @Test
    void preservesOriginalFailureWhenDaemonVersionCannotBeRead() throws InterruptedException {
        when(versionCmd.exec()).thenThrow(new InternalServerErrorException("version lookup failed"));
        NotFoundException failure = new NotFoundException(NO_MATCHING_MANIFEST);
        TimeLimitedLoggedPullImageResultCallback callback = failedPull(failure);
        when(pullImageCmd.exec(any(TimeLimitedLoggedPullImageResultCallback.class))).thenReturn(callback);

        assertThatThrownBy(image::get).isSameAs(failure);
        verify(pullImageCmd, never()).withPlatform(anyString());
        verify(versionCmd).exec();
    }

    @Test
    void retriesHttp500WithoutSwitchingPlatforms() throws InterruptedException {
        IllegalStateException terminalFailure = new IllegalStateException("end of retry test");
        TimeLimitedLoggedPullImageResultCallback callback = failedPull(terminalFailure);
        when(pullImageCmd.exec(any(TimeLimitedLoggedPullImageResultCallback.class)))
            .thenThrow(new InternalServerErrorException(NO_MATCHING_MANIFEST))
            .thenReturn(callback);

        assertThatThrownBy(image::get).isSameAs(terminalFailure);
        verify(pullImageCmd, never()).withPlatform(anyString());
        verify(dockerClient, never()).versionCmd();
        verify(pullImageCmd, times(2)).exec(any(TimeLimitedLoggedPullImageResultCallback.class));
    }

    private void assertFallback(String architecture, RuntimeException firstFailure) throws InterruptedException {
        when(daemonVersion.getArch()).thenReturn(architecture);
        // End at the pull command, before a successful pull would refresh the shared Docker cache.
        NotFoundException fallbackFailure = new NotFoundException("fallback image unavailable");
        TimeLimitedLoggedPullImageResultCallback initialCallback = failedPull(firstFailure);
        TimeLimitedLoggedPullImageResultCallback fallbackCallback = failedPull(fallbackFailure);
        when(pullImageCmd.exec(any(TimeLimitedLoggedPullImageResultCallback.class)))
            .thenReturn(initialCallback)
            .thenReturn(fallbackCallback);

        assertThatThrownBy(image::get).isSameAs(fallbackFailure);
        verify(versionCmd).exec();
        verify(pullImageCmd).withPlatform("linux/amd64");
        verify(pullImageCmd, times(2)).exec(any(TimeLimitedLoggedPullImageResultCallback.class));
    }

    private TimeLimitedLoggedPullImageResultCallback failedPull(RuntimeException failure) throws InterruptedException {
        TimeLimitedLoggedPullImageResultCallback callback = mock(TimeLimitedLoggedPullImageResultCallback.class);
        when(callback.awaitCompletion()).thenThrow(failure);
        return callback;
    }
}
