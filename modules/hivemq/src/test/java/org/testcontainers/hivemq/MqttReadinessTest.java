package org.testcontainers.hivemq;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class MqttReadinessTest {

    @Test
    void disconnectsAfterSuccessfulConnect() throws IOException {
        ByteArrayOutputStream request = new ByteArrayOutputStream();
        ByteArrayInputStream response = new ByteArrayInputStream(new byte[] { 0x20, 2, 0, 0 });

        assertThat(HiveMQContainer.checkMqttConnection(response, request)).isTrue();
        assertThat(request.toByteArray())
            .containsExactly(0x10, 12, 0, 4, 'M', 'Q', 'T', 'T', 4, 2, 0, 0, 0, 0, 0xE0, 0);
    }

    @ParameterizedTest
    @CsvSource({ "3, false", "4, true", "5, true" })
    void distinguishesServerUnavailableFromAuthenticationRefusals(int returnCode, boolean ready) throws IOException {
        ByteArrayOutputStream request = new ByteArrayOutputStream();
        ByteArrayInputStream response = new ByteArrayInputStream(new byte[] { 0x20, 2, 0, (byte) returnCode });

        assertThat(HiveMQContainer.checkMqttConnection(response, request)).isEqualTo(ready);
        assertThat(request.size()).isEqualTo(14);
    }

    @Test
    void rejectsNonMqttResponse() throws IOException {
        ByteArrayInputStream response = new ByteArrayInputStream(new byte[] { 'H', 'T', 'T', 'P' });
        assertThat(HiveMQContainer.checkMqttConnection(response, new ByteArrayOutputStream())).isFalse();
    }

    @Test
    void requiresCompleteConnAck() {
        ByteArrayInputStream response = new ByteArrayInputStream(new byte[] { 0x20, 2, 0 });
        assertThatExceptionOfType(EOFException.class)
            .isThrownBy(() -> HiveMQContainer.checkMqttConnection(response, new ByteArrayOutputStream()));
    }
}
