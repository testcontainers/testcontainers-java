package org.testcontainers.azure;

import com.azure.core.amqp.exception.AmqpErrorCondition;
import com.azure.core.amqp.exception.AmqpException;
import com.azure.core.util.IterableStream;
import com.azure.messaging.eventhubs.EventData;
import com.azure.messaging.eventhubs.EventHubClientBuilder;
import com.azure.messaging.eventhubs.EventHubConsumerClient;
import com.azure.messaging.eventhubs.EventHubProducerClient;
import com.azure.messaging.eventhubs.models.EventPosition;
import com.azure.messaging.eventhubs.models.PartitionEvent;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Network;
import org.testcontainers.utility.MountableFile;

import java.time.Duration;
import java.util.Collections;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.waitAtMost;

class EventHubsEmulatorContainerTest {

    @Test
    public void testWithEventHubsClient() {
        try (
            // network {
            Network network = Network.newNetwork();
            // }
            // azuriteContainer {
            AzuriteContainer azuriteContainer = new AzuriteContainer("mcr.microsoft.com/azure-storage/azurite:3.33.0")
                .withNetwork(network);
            // }
            // emulatorContainer {
            EventHubsEmulatorContainer emulator = new EventHubsEmulatorContainer(
                "mcr.microsoft.com/azure-messaging/eventhubs-emulator:2.0.1"
            )
                .acceptLicense()
                .withNetwork(network)
                .withConfig(MountableFile.forClasspathResource("/eventhubs_config.json"))
                .withAzuriteContainer(azuriteContainer);
            // }
        ) {
            emulator.start();
            // createProducerAndConsumer {
            EventHubProducerClient producer = new EventHubClientBuilder()
                .connectionString(emulator.getConnectionString())
                .fullyQualifiedNamespace("emulatorNs1")
                .eventHubName("eh1")
                .buildProducerClient();
            EventHubConsumerClient consumer = new EventHubClientBuilder()
                .connectionString(emulator.getConnectionString())
                .fullyQualifiedNamespace("emulatorNs1")
                .eventHubName("eh1")
                .consumerGroup("cg1")
                .buildConsumerClient();
            // }
            // The emulator logs "Emulator Service is Successfully Up!" before the entities from the config file
            // always accept links, so the first send can fail with "messaging entity ... could not be found".
            // Only that NOT_FOUND condition is retried; any other failure fails the test right away.
            waitAtMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofSeconds(1))
                .ignoreExceptionsMatching(EventHubsEmulatorContainerTest::isEntityNotFound)
                .until(() -> {
                    producer.send(Collections.singletonList(new EventData("test")));
                    return true;
                });

            waitAtMost(Duration.ofSeconds(30))
                .pollDelay(Duration.ofSeconds(5))
                .untilAsserted(() -> {
                    IterableStream<PartitionEvent> events = consumer.receiveFromPartition(
                        "0",
                        1,
                        EventPosition.earliest(),
                        Duration.ofSeconds(2)
                    );
                    Optional<PartitionEvent> event = events.stream().findFirst();
                    assertThat(event).isPresent();
                    assertThat(event.get().getData().getBodyAsString()).isEqualTo("test");
                });
        }
    }

    private static boolean isEntityNotFound(Throwable e) {
        return e instanceof AmqpException && ((AmqpException) e).getErrorCondition() == AmqpErrorCondition.NOT_FOUND;
    }
}
