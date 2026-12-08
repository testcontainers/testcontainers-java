# DinD Module

!!! note
    This module is INCUBATING. While it is ready for use and operational in the current version of Testcontainers, it is possible that it may receive breaking changes in the future. See [our contributing guidelines](/docs/contributing.md#incubating-modules) for more information on our incubating modules policy.

The Testcontainers module for DinD (Docker in Docker).

## Usage example

Start a DinD container as follows:

<!--codeinclude-->
[Starting DinD](../../modules/dind/src/test/java/org/testcontainers/dind/DindContainerTest.java) inside_block:starting_dind
<!--/codeinclude-->

## Adding this module to your project dependencies

Add the following dependency to your `pom.xml`/`build.gradle` file:

=== "Gradle"
    ```groovy
    testImplementation "org.testcontainers:testcontainers-dind:{{latest_version}}"
    ```

=== "Maven"
    ```xml
    <dependency>
        <groupId>org.testcontainers</groupId>
        <artifactId>testcontainers-dinds</artifactId>
        <version>{{latest_version}}</version>
        <scope>test</scope>
    </dependency>
    ```
