package org.testcontainers.containers;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SolrClientUtilsTest {

    @Test
    void uploadConfigurationClosesConfigAndSchemaStreams() throws Exception {
        AtomicBoolean configClosed = new AtomicBoolean();
        AtomicBoolean schemaClosed = new AtomicBoolean();
        URL config = trackingUrl("solrconfig.xml", "<config/>", configClosed);
        URL schema = trackingUrl("schema.xml", "<schema/>", schemaClosed);

        int unusedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            unusedPort = socket.getLocalPort();
        }

        // The zip is built before the upload request, which fails since nothing listens on the port
        assertThatThrownBy(() -> SolrClientUtils.uploadConfiguration("localhost", unusedPort, "test", config, schema))
            .isInstanceOf(IOException.class);

        assertThat(configClosed).as("solrconfig.xml stream closed").isTrue();
        assertThat(schemaClosed).as("schema.xml stream closed").isTrue();
    }

    private static URL trackingUrl(String name, String content, AtomicBoolean closed) throws IOException {
        URLStreamHandler handler = new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(URL u) {
                return new URLConnection(u) {
                    @Override
                    public void connect() {}

                    @Override
                    public InputStream getInputStream() {
                        return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)) {
                            @Override
                            public void close() throws IOException {
                                closed.set(true);
                                super.close();
                            }
                        };
                    }
                };
            }
        };
        return new URL(null, "tracking:" + name, handler);
    }
}
