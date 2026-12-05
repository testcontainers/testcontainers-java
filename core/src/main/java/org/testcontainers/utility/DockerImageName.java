package org.testcontainers.utility;

import com.google.common.net.HostAndPort;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.With;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.testcontainers.utility.Versioning.Sha256Versioning;
import org.testcontainers.utility.Versioning.TagVersioning;

import java.util.regex.Pattern;

@EqualsAndHashCode(exclude = { "rawName", "compatibleSubstituteFor" })
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class DockerImageName {

    /* Regex patterns used for validation */
    private static final String ALPHA_NUMERIC = "[a-z0-9]+";

    private static final String SEPARATOR = "([.]|_{1,2}|-+)";

    private static final String REPO_NAME_PART = ALPHA_NUMERIC + "(" + SEPARATOR + ALPHA_NUMERIC + ")*";

    private static final Pattern REPO_NAME = Pattern.compile(REPO_NAME_PART + "(/" + REPO_NAME_PART + ")*");

    private static final String LIBRARY_PREFIX = "library/";

    /* Registry names that refer to Docker Hub, which is also used when no registry is given */
    private static final String DOCKER_HUB_REGISTRY = "docker.io";

    private static final String LEGACY_DOCKER_HUB_REGISTRY = "index.docker.io";

    private final String rawName;

    @With
    @Getter
    private final String registry;

    @With
    @Getter
    private final String repository;

    @NotNull
    @With(AccessLevel.PRIVATE)
    private final Versioning versioning;

    @Nullable
    @With(AccessLevel.PRIVATE)
    private final DockerImageName compatibleSubstituteFor;

    /**
     * Parses a docker image name from a provided string.
     *
     * @param fullImageName in standard Docker format, e.g. <code>name:tag</code>,
     *                      <code>some.registry/path/name:tag</code>,
     *                      <code>some.registry/path/name@sha256:abcdef...</code>, etc.
     */
    public static DockerImageName parse(String fullImageName) {
        return new DockerImageName(fullImageName);
    }

    /**
     * Parses a docker image name from a provided string.
     *
     * @param fullImageName in standard Docker format, e.g. <code>name:tag</code>,
     *                      <code>some.registry/path/name:tag</code>,
     *                      <code>some.registry/path/name@sha256:abcdef...</code>, etc.
     * @deprecated use {@link DockerImageName#parse(String)} instead
     */
    @Deprecated
    public DockerImageName(String fullImageName) {
        this.rawName = fullImageName;
        final int slashIndex = fullImageName.indexOf('/');

        String remoteName;
        if (
            slashIndex == -1 ||
            (
                !fullImageName.substring(0, slashIndex).contains(".") &&
                !fullImageName.substring(0, slashIndex).contains(":") &&
                !fullImageName.substring(0, slashIndex).equals("localhost")
            )
        ) {
            registry = "";
            remoteName = fullImageName;
        } else {
            registry = fullImageName.substring(0, slashIndex);
            remoteName = fullImageName.substring(slashIndex + 1);
        }

        if (remoteName.contains("@sha256:")) {
            String beforeDigest = remoteName.split("@sha256:")[0];
            if (beforeDigest.contains(":")) {
                repository = beforeDigest.split(":")[0];
                String tag = beforeDigest.split(":", 2)[1];
                versioning = new Sha256Versioning(remoteName.split("@sha256:")[1], tag);
            } else {
                repository = beforeDigest;
                versioning = new Sha256Versioning(remoteName.split("@sha256:")[1]);
            }
        } else if (remoteName.contains(":")) {
            repository = remoteName.split(":")[0];
            versioning = new TagVersioning(remoteName.split(":")[1]);
        } else {
            repository = remoteName;
            versioning = Versioning.ANY;
        }

        compatibleSubstituteFor = null;
    }

    /**
     * Parses a docker image name from a provided string, and uses a separate provided version.
     *
     * @param nameWithoutTag in standard Docker format, e.g. <code>name</code>,
     *                       <code>some.registry/path/name</code>,
     *                       <code>some.registry/path/name</code>, etc.
     * @param version        a docker image version identifier, either as a tag or sha256 checksum, e.g.
     *                       <code>tag</code>,
     *                       <code>sha256:abcdef...</code>.
     * @deprecated use {@link DockerImageName#parse(String)}.{@link DockerImageName#withTag(String)} instead
     */
    @Deprecated
    public DockerImageName(String nameWithoutTag, @NotNull String version) {
        this.rawName = nameWithoutTag;
        final int slashIndex = nameWithoutTag.indexOf('/');

        String remoteName;
        if (
            slashIndex == -1 ||
            (
                !nameWithoutTag.substring(0, slashIndex).contains(".") &&
                !nameWithoutTag.substring(0, slashIndex).contains(":") &&
                !nameWithoutTag.substring(0, slashIndex).equals("localhost")
            )
        ) {
            registry = "";
            remoteName = nameWithoutTag;
        } else {
            registry = nameWithoutTag.substring(0, slashIndex);
            remoteName = nameWithoutTag.substring(slashIndex + 1);
        }

        if (version.startsWith("sha256:")) {
            repository = remoteName;
            versioning = new Sha256Versioning(version.replace("sha256:", ""));
        } else {
            repository = remoteName;
            versioning = new TagVersioning(version);
        }

        compatibleSubstituteFor = null;
    }

    /**
     * @return the unversioned (non 'tag') part of this name
     */
    public String getUnversionedPart() {
        if (!"".equals(registry)) {
            return registry + "/" + repository;
        } else {
            return repository;
        }
    }

    /**
     * @return the versioned part of this name (tag or sha256). When both tag and digest are present,
     *         the tag is returned.
     */
    public String getVersionPart() {
        if (versioning instanceof Sha256Versioning) {
            String tag = ((Sha256Versioning) versioning).getTag();
            if (tag != null) {
                return tag;
            }
        }
        return versioning.toString();
    }

    /**
     * @return the sha256 digest if present, or null
     */
    @Nullable
    public String getDigest() {
        if (versioning instanceof Sha256Versioning) {
            return versioning.toString();
        }
        return null;
    }

    /**
     * @return canonical name for the image
     */
    public String asCanonicalNameString() {
        if (versioning instanceof Sha256Versioning) {
            String tag = ((Sha256Versioning) versioning).getTag();
            if (tag != null) {
                return getUnversionedPart() + ":" + tag + "@" + versioning;
            }
        }
        return getUnversionedPart() + versioning.getSeparator() + getVersionPart();
    }

    @Override
    public String toString() {
        return asCanonicalNameString();
    }

    /**
     * Is the image name valid?
     *
     * @throws IllegalArgumentException if not valid
     */
    public void assertValid() {
        //noinspection UnstableApiUsage
        HostAndPort.fromString(registry); // return value ignored - this throws if registry is not a valid host:port string
        if (!REPO_NAME.matcher(repository).matches()) {
            throw new IllegalArgumentException(repository + " is not a valid Docker image name (in " + rawName + ")");
        }
        if (!versioning.isValid()) {
            throw new IllegalArgumentException(
                versioning + " is not a valid image versioning identifier (in " + rawName + ")"
            );
        }
    }

    /**
     * @param newTag version tag for the copy to use
     * @return an immutable copy of this {@link DockerImageName} with the new version tag
     */
    public DockerImageName withTag(final String newTag) {
        return withVersioning(new TagVersioning(newTag));
    }

    /**
     * Declare that this {@link DockerImageName} is a compatible substitute for another image - i.e. that this image
     * behaves as the other does, and is compatible with Testcontainers' assumptions about the other image.
     *
     * @param otherImageName the image name of the other image
     * @return an immutable copy of this {@link DockerImageName} with the compatibility declaration attached.
     */
    public DockerImageName asCompatibleSubstituteFor(String otherImageName) {
        return withCompatibleSubstituteFor(DockerImageName.parse(otherImageName));
    }

    /**
     * Declare that this {@link DockerImageName} is a compatible substitute for another image - i.e. that this image
     * behaves as the other does, and is compatible with Testcontainers' assumptions about the other image.
     *
     * @param otherImageName the image name of the other image
     * @return an immutable copy of this {@link DockerImageName} with the compatibility declaration attached.
     */
    public DockerImageName asCompatibleSubstituteFor(DockerImageName otherImageName) {
        return withCompatibleSubstituteFor(otherImageName);
    }

    /**
     * Test whether this {@link DockerImageName} has declared compatibility with another image (set using
     * {@link DockerImageName#asCompatibleSubstituteFor(String)} or
     * {@link DockerImageName#asCompatibleSubstituteFor(DockerImageName)}.
     * <p>
     * If a version tag part is present in the <code>other</code> image name, the tags must exactly match, unless it
     * is 'latest'. If a version part is not present in the <code>other</code> image name, the tag contents are ignored.
     * <p>
     * Docker Hub names are compared in their normalized form: an explicit Docker Hub registry (<code>docker.io</code> or
     * <code>index.docker.io</code>) is treated the same as no registry, and single-segment official image names are
     * treated the same with or without the <code>library/</code> prefix. For example,
     * <code>docker.io/library/postgres:16</code>, <code>docker.io/postgres:16</code> and <code>library/postgres:16</code>
     * are all compatible with <code>postgres</code>.
     *
     * @param other the other image that we are trying to test compatibility with
     * @return whether this image has declared compatibility.
     */
    public boolean isCompatibleWith(DockerImageName other) {
        if (normalizeDockerHubName(other).equals(normalizeDockerHubName(this))) {
            return true;
        }

        if (this.compatibleSubstituteFor == null) {
            return false;
        }

        return this.compatibleSubstituteFor.isCompatibleWith(other);
    }

    /**
     * Returns the name in the form Docker resolves it to on Docker Hub: without a Docker Hub registry and, for
     * single-segment official image names, with the <code>library/</code> prefix. Other names are returned unchanged.
     */
    private static DockerImageName normalizeDockerHubName(DockerImageName image) {
        DockerImageName normalized = image;
        if (DOCKER_HUB_REGISTRY.equals(image.registry) || LEGACY_DOCKER_HUB_REGISTRY.equals(image.registry)) {
            normalized = normalized.withRegistry("");
        }
        if (normalized.registry.isEmpty() && normalized.repository.indexOf('/') == -1) {
            normalized = normalized.withRepository(LIBRARY_PREFIX + normalized.repository);
        }
        return normalized;
    }

    /**
     * Behaves as {@link DockerImageName#isCompatibleWith(DockerImageName)} but throws an exception
     * rather than returning false if a mismatch is detected.
     *
     * @param anyOthers the other image(s) that we are trying to check compatibility with. If more
     *                  than one is provided, this method will check compatibility with at least one
     *                  of them.
     * @throws IllegalStateException if {@link DockerImageName#isCompatibleWith(DockerImageName)}
     *                               returns false
     */
    public void assertCompatibleWith(DockerImageName... anyOthers) {
        if (anyOthers.length == 0) {
            throw new IllegalArgumentException("anyOthers parameter must be non-empty");
        }

        for (DockerImageName anyOther : anyOthers) {
            if (this.isCompatibleWith(anyOther)) {
                return;
            }
        }

        final DockerImageName exampleOther = anyOthers[0];

        throw new IllegalStateException(
            String.format(
                "Failed to verify that image '%s' is a compatible substitute for '%s'. This generally means that " +
                "you are trying to use an image that Testcontainers has not been designed to use. If this is " +
                "deliberate, and if you are confident that the image is compatible, you should declare " +
                "compatibility in code using the `asCompatibleSubstituteFor` method. For example:\n" +
                "   DockerImageName myImage = DockerImageName.parse(\"%s\").asCompatibleSubstituteFor(\"%s\");\n" +
                "and then use `myImage` instead.",
                this.rawName,
                exampleOther.rawName,
                this.rawName,
                exampleOther.rawName
            )
        );
    }
}
