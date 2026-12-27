package org.testcontainers.containers;

import com.orientechnologies.orient.core.db.ODatabaseSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.utility.DockerImageName;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class OrientDBContainerScriptTest {

    @Test
    void shouldFindScriptThroughContextClassLoader(@TempDir Path resources) throws Exception {
        // A script that only a child classloader can see, as when Testcontainers is loaded by a
        // parent classloader (application servers, build tool plugins).
        Files.write(
            resources.resolve("child-only-script.osql"),
            "CREATE CLASS Person EXTENDS V;\nINSERT INTO Person set name=\"john\";\n".getBytes(StandardCharsets.UTF_8)
        );

        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        try (
            URLClassLoader child = new URLClassLoader(new URL[] { resources.toUri().toURL() }, original);
            OrientDBContainer orientdb = new OrientDBContainer(DockerImageName.parse("orientdb:3.2.0-tp3"))
                .withScriptPath("child-only-script.osql")
        ) {
            orientdb.start();
            thread.setContextClassLoader(child);

            ODatabaseSession session = orientdb.getSession();

            assertThat(session.query("SELECT FROM Person").stream()).hasSize(1);
        } finally {
            thread.setContextClassLoader(original);
        }
    }

    @Test
    void shouldFallBackWhenThereIsNoContextClassLoader() {
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        try (
            OrientDBContainer orientdb = new OrientDBContainer(DockerImageName.parse("orientdb:3.2.0-tp3"))
                .withScriptPath("initscript.osql")
        ) {
            orientdb.start();
            thread.setContextClassLoader(null);

            ODatabaseSession session = orientdb.getSession();

            assertThat(session.query("SELECT FROM Person").stream()).hasSize(4);
        } finally {
            thread.setContextClassLoader(original);
        }
    }
}
