package io.floci.aws.services.bedrockruntime.backend;

import io.floci.aws.core.common.AwsException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The base64 check for image data, which reads the data in chunks instead of decoding it whole.
 */
class InvokeModelBodiesTest {

    private static final String MESSAGE = "image source.data must be non-empty base64.";

    @Test
    void requireBase64_acceptsDataSpanningSeveralChunks() {
        String data = Base64.getEncoder().encodeToString(new byte[10_001]);

        assertDoesNotThrow(() -> InvokeModelBodies.requireBase64(data, MESSAGE));
    }

    @Test
    void requireBase64_rejectsABadCharacterAfterTheFirstChunk() {
        StringBuilder data = new StringBuilder(Base64.getEncoder().encodeToString(new byte[12_000]));
        data.setCharAt(9_000, '!');

        AwsException error = assertThrows(AwsException.class,
                () -> InvokeModelBodies.requireBase64(data.toString(), MESSAGE));

        assertEquals(MESSAGE, error.getMessage());
        assertEquals(400, error.getHttpStatus());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "A", "AA==AAAA", "AA=A", "QUJDé"})
    void requireBase64_rejectsMalformedData(String data) {
        assertThrows(AwsException.class, () -> InvokeModelBodies.requireBase64(data, MESSAGE));
    }

    @Test
    void requireBase64_rejectsPaddingAtTheEndOfAnEarlierChunk() {
        String chunk = "A".repeat(4_092) + "AA==";
        String data = chunk + "AAAA";

        assertThrows(AwsException.class, () -> InvokeModelBodies.requireBase64(data, MESSAGE));
    }
}
