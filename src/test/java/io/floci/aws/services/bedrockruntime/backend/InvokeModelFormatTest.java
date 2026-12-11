package io.floci.aws.services.bedrockruntime.backend;

import io.floci.aws.core.common.AwsException;
import io.floci.aws.core.common.JacksonConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * How the cli backend reads an InvokeModel body and picks its format.
 */
class InvokeModelFormatTest {

    private static final ObjectMapper MAPPER = JacksonConfig.jsonMapper();
    private static final ObjectNode ANTHROPIC_BODY = body("""
            {"anthropic_version": "bedrock-2023-05-31", "max_tokens": 10, "messages": []}
            """);
    private static final ObjectNode OPENAI_BODY = body("{\"messages\": []}");

    @ParameterizedTest
    @ValueSource(strings = {
        "anthropic.claude-3-haiku-20240307-v1:0",
        "us.anthropic.claude-sonnet-4-5-20250929-v1:0",
        "global.anthropic.claude-sonnet-4-5-20250929-v1:0",
        "arn:aws:bedrock:us-east-1::foundation-model/anthropic.claude-3-haiku-20240307-v1:0",
        "arn:aws:bedrock:us-east-1:123456789012:inference-profile/us.anthropic.claude-3-5-sonnet-20241022-v2:0",
    })
    void select_picksAnthropicMessagesForAnthropicModels(String modelId) {
        assertEquals(InvokeModelFormat.ANTHROPIC_MESSAGES, InvokeModelFormat.select(modelId, OPENAI_BODY));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "openai.gpt-oss-20b-1:0",
        "us.openai.gpt-oss-120b-1:0",
        "arn:aws:bedrock:us-west-2::foundation-model/openai.gpt-oss-120b-1:0",
    })
    void select_picksOpenAiChatCompletionsForOpenAiModels(String modelId) {
        assertEquals(InvokeModelFormat.OPENAI_CHAT_COMPLETIONS, InvokeModelFormat.select(modelId, ANTHROPIC_BODY));
    }

    @Test
    void select_picksAnthropicMessagesByBodyWhenTheModelIdNamesNoProvider() {
        String profile = "arn:aws:bedrock:us-east-1:123456789012:application-inference-profile/a1b2c3d4";

        assertEquals(InvokeModelFormat.ANTHROPIC_MESSAGES, InvokeModelFormat.select(profile, ANTHROPIC_BODY));
    }

    @ParameterizedTest
    @ValueSource(strings = {"meta.llama3-8b-instruct-v1:0", "my-local-model"})
    void select_rejectsOtherModelsWithoutAnAnthropicBody(String modelId) {
        AwsException error = assertThrows(AwsException.class, () -> InvokeModelFormat.select(modelId, OPENAI_BODY));

        assertEquals("ValidationException", error.getErrorCode());
        assertEquals(400, error.getHttpStatus());
        assertEquals("The bedrock-runtime cli backend answers InvokeModel only with an Anthropic Claude Messages "
                + "body (an anthropic model, or a body with anthropic_version) or an OpenAI Chat Completions body "
                + "(an openai model); model " + modelId + " is neither.", error.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not json", "[1, 2]", "\"text\"", "{} {}", "{\"messages\": []} garbage"})
    void readBody_rejectsABodyThatIsNotAJsonObject(String body) {
        AwsException error = assertThrows(AwsException.class,
                () -> InvokeModelFormat.readBody(MAPPER, body.getBytes(StandardCharsets.UTF_8)));

        assertEquals("ValidationException", error.getErrorCode());
        assertEquals("The InvokeModel body must be a JSON object.", error.getMessage());
    }

    @Test
    void select_appliesTheFallbackOnlyToAnAnthropicVersionKey() {
        ObjectNode body = body("{\"anthropic_version\": \"bedrock-2024-01-01\", \"max_tokens\": 10, \"messages\": []}");

        assertEquals(InvokeModelFormat.ANTHROPIC_MESSAGES, InvokeModelFormat.select("my-local-model", body));
        AwsException error = assertThrows(AwsException.class,
                () -> InvokeModelFormat.ANTHROPIC_MESSAGES.toConverseRequest(MAPPER, "my-local-model", body, false));
        assertEquals("anthropic_version must be bedrock-2023-05-31.", error.getMessage());
    }

    private static ObjectNode body(String json) {
        return assertInstanceOf(ObjectNode.class, MAPPER.readTree(json));
    }
}
