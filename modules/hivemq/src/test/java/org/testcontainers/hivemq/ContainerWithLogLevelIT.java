package org.testcontainers.hivemq;

import com.hivemq.client.mqtt.mqtt5.Mqtt5BlockingClient;
import com.hivemq.client.mqtt.mqtt5.Mqtt5Client;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;

class ContainerWithLogLevelIT {

    @Test
    void startsAtInfo() {
        assertMqttConnection(Level.INFO);
    }

    @Test
    void startsAtWarn() {
        assertMqttConnection(Level.WARN);
    }

    @Test
    void startsAtError() {
        assertMqttConnection(Level.ERROR);
    }

    private void assertMqttConnection(Level level) {
        DockerImageName image = DockerImageName.parse("hivemq/hivemq-ce:2024.3");
        try (HiveMQContainer broker = new HiveMQContainer(image).withLogLevel(level)) {
            broker.start();

            Mqtt5BlockingClient client = Mqtt5Client
                .builder()
                .serverHost(broker.getHost())
                .serverPort(broker.getMqttPort())
                .buildBlocking();

            client.connect();
            try {
                assertThat(client.getState().isConnected()).isTrue();
            } finally {
                client.disconnect();
            }
        }
    }
}
