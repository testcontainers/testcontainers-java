# Files and volumes

## Copying files

Files can be copied into the container before startup, or can be copied from the container after the container has started.

!!! note
    This is the recommended approach for portability cross-docker environments.

### Why copy instead of mounting

A bind mount (`withFileSystemBind`) asks the Docker daemon to mount a path from *its own* file system.
That only works when the daemon runs on the same machine as your tests and can see that path.
It often fails, or silently mounts an empty directory, when:

* the daemon is remote (for example a remote `DOCKER_HOST` or a cloud-hosted runtime),
* the tests run inside a container that talks to the host's daemon (see [Patterns for running tests inside a Docker container](../supported_docker_environment/continuous_integration/dind_patterns.md)),
* the path is not shared with the VM that Docker Desktop and similar tools use.

Bind mounts can also leave files owned by the container's user (often `root`) on your machine, and may need SELinux labels.

The copy APIs send the file content to the daemon through the Docker API instead, so they work the same way in all of these environments.
For this reason `withFileSystemBind` is deprecated in favour of `withCopyToContainer`,
and `withClasspathResourceMapping` with `BindMode.READ_ONLY` already copies the resource instead of mounting it.
Only `BindMode.READ_WRITE` still creates a bind mount.

The copy APIs are:

* `withCopyFileToContainer(MountableFile, String)` and `withCopyToContainer(Transferable, String)`: copy files before the container starts.
* `copyFileToContainer(MountableFile, String)` and `copyFileToContainer(Transferable, String)`: copy files into a container that has already been created or started.
* `copyFileFromContainer(String, String)` and `copyFileFromContainer(String, ThrowingFunction<InputStream, T>)`: read a file back from the container.

A `MountableFile` can point at a classpath resource (`MountableFile.forClasspathResource`) or a host path (`MountableFile.forHostPath`), and can be a single file or a directory.
Both factory methods have an overload that takes a file mode.

### Copying to a container before startup

<!--codeinclude-->
[Copying files using MountableFile](../../core/src/test/java/org/testcontainers/junit/CopyFileToContainerTest.java) inside_block:copyToContainer
<!--/codeinclude-->

Using `Transferable`, file content will be placed in the specified location.

<!--codeinclude-->
[Copying files using Transferable](../../core/src/test/java/org/testcontainers/containers/GenericContainerTest.java) inside_block:transferableFile
<!--/codeinclude-->

Setting file mode is also possible. 

<!--codeinclude-->
[Copying files using Transferable with file mode](../../core/src/test/java/org/testcontainers/containers/GenericContainerTest.java) inside_block:transferableWithFileMode
<!--/codeinclude-->

### Copying to a running container

Files can also be copied into a container after it has started, for example to change its input during a test.

<!--codeinclude-->
[Copying a file into a running container](../../core/src/test/java/org/testcontainers/junit/FileOperationsTest.java) inside_block:copyToRunningContainer
<!--/codeinclude-->

### Copying a file from a running container

`copyFileFromContainer` with a destination path writes the file to the host.

<!--codeinclude-->
[Copying files from a container](../../core/src/test/java/org/testcontainers/junit/CopyFileToContainerTest.java) inside_block:copyFileFromContainer
<!--/codeinclude-->

To read the content without writing a file on the host, pass a function that receives an `InputStream` of the file and returns a value.
This also works after the container has exited, which is useful to collect results from a short-lived container.

<!--codeinclude-->
[Reading a file from an exited container](../../core/src/test/java/org/testcontainers/junit/FileOperationsTest.java) inside_block:copyFromExitedContainer
<!--/codeinclude-->

`copyFileFromContainer` copies a single file. The container must have been created first, otherwise an `IllegalStateException` is thrown.
