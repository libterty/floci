package io.floci.aws.services.bedrockruntime;

import io.floci.aws.testing.AwsTestClients;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.Tool;
import software.amazon.awssdk.services.bedrockruntime.model.ToolInputSchema;
import software.amazon.awssdk.services.bedrockruntime.model.ToolResultBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolResultContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolSpecification;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ValidationException;

import java.util.Map;
import java.util.stream.Stream;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Converse and ConverseStream refuse a malformed tool configuration or tool history with Bedrock's
 * own 400 ValidationException, measured on AWS for floci-io/floci#11251, before the stub backend
 * answers.
 */
@QuarkusTest
class BedrockRuntimeToolValidationIntegrationTest {

    private static final String ACCESS_KEY = "AKID";
    private static final String AUTH_HEADER =
            "AWS4-HMAC-SHA256 Credential=" + ACCESS_KEY + "/20260101/us-east-1/bedrock/aws4_request";
    private static final String MODEL = "amazon.nova-micro-v1:0";
    private static final String USER_HI = """
            {"role": "user", "content": [{"text": "hi"}]}""";
    private static final String TOOL_A = """
            {"toolSpec": {"name": "a", "inputSchema": {"json": {"type": "object"}}}}""";

    static Stream<Arguments> refused() {
        return Stream.of(
                Arguments.of(body(USER_HI, "{\"tools\": []}"),
                        "The provided request is not valid"),
                Arguments.of(body(USER_HI, "{\"tools\": [" + TOOL_A + ", " + TOOL_A + "]}"),
                        "The tool a is already defined at toolConfig.tools.1."),
                Arguments.of(body(USER_HI, "{\"tools\": [" + TOOL_A.replace("\"a\"", "\"bad name!\"") + "]}"),
                        "1 validation error detected: Value 'bad name!' at 'toolConfig.tools.1.member.toolSpec.name'"
                                + " failed to satisfy constraint: Member must satisfy regular expression pattern:"
                                + " [a-zA-Z0-9_-]+"),
                Arguments.of(body(USER_HI, "{\"tools\": [" + TOOL_A.replace("\"a\"", "\"" + "a".repeat(65) + "\"")
                                + "]}"),
                        "1 validation error detected: Value '" + "a".repeat(65)
                                + "' at 'toolConfig.tools.1.member.toolSpec.name' failed to satisfy constraint:"
                                + " Member must have length less than or equal to 64"),
                Arguments.of(body(USER_HI, "{\"tools\": [" + TOOL_A + "], \"toolChoice\": {\"tool\": {\"name\": \"missing\"}}}"),
                        "The tool missing at toolConfig.toolChoice.name is not defined in tools."),
                Arguments.of(body(USER_HI + ", " + toolUse("tooluse_a1") + ", " + toolResult("tooluse_a1"), null),
                        "The toolConfig field must be defined when using toolUse and toolResult content blocks."),
                Arguments.of(body(USER_HI + ", " + toolUse("tooluse_a1") + ", " + toolResult("tooluse_zz"),
                                "{\"tools\": [" + TOOL_A + "]}"),
                        "Expected toolResult blocks at messages.2.content for the following Ids: tooluse_a1,"
                                + " but found: tooluse_zz"),
                Arguments.of(body(USER_HI + ", " + toolUse("tooluse_a1", "tooluse_a2") + ", " + toolResult("tooluse_a1"),
                                "{\"tools\": [" + TOOL_A + "]}"),
                        "Expected toolResult blocks at messages.2.content for the following Ids: tooluse_a2"));
    }

    @ParameterizedTest
    @MethodSource("refused")
    void converse_refusesWithBedrocksMessage(String body, String message) {
        given()
            .contentType("application/json")
            .header("Authorization", AUTH_HEADER)
            .body(body)
        .when()
            .post("/model/" + MODEL + "/converse")
        .then()
            .statusCode(400)
            .body("__type", equalTo("ValidationException"))
            .body("message", equalTo(message));
    }

    @ParameterizedTest
    @MethodSource("refused")
    void converseStream_refusesBeforeStreaming(String body, String message) {
        given()
            .contentType("application/json")
            .header("Authorization", AUTH_HEADER)
            .body(body)
        .when()
            .post("/model/" + MODEL + "/converse-stream")
        .then()
            .statusCode(400)
            .contentType("application/json")
            .body("__type", equalTo("ValidationException"))
            .body("message", equalTo(message));
    }

    @Test
    void converse_acceptsToolChoiceAnyAndAMatchingToolResult() {
        given()
            .contentType("application/json")
            .header("Authorization", AUTH_HEADER)
            .body(body(USER_HI + ", " + toolUse("tooluse_a1", "tooluse_a2") + ", "
                    + toolResult("tooluse_a2", "tooluse_a1"),
                    "{\"tools\": [" + TOOL_A + "], \"toolChoice\": {\"any\": {}}}"))
        .when()
            .post("/model/" + MODEL + "/converse")
        .then()
            .statusCode(200)
            .body("output.message.role", equalTo("assistant"));
    }

    @Test
    void sdkConverse_refusesADuplicateToolName() {
        try (BedrockRuntimeClient client = bedrockRuntime()) {
            ValidationException error = assertThrows(ValidationException.class,
                    () -> client.converse(request -> request.modelId(MODEL)
                            .messages(userText())
                            .toolConfig(config -> config.tools(tool("a"), tool("a")))));

            assertEquals(400, error.statusCode());
            assertEquals("The tool a is already defined at toolConfig.tools.1.", error.awsErrorDetails().errorMessage());
        }
    }

    @Test
    void sdkConverse_refusesAToolResultForAnotherId() {
        Message assistant = Message.builder().role(ConversationRole.ASSISTANT)
                .content(ContentBlock.fromToolUse(ToolUseBlock.builder().toolUseId("tooluse_a1").name("a")
                        .input(Document.mapBuilder().build()).build()))
                .build();
        Message result = Message.builder().role(ConversationRole.USER)
                .content(ContentBlock.fromToolResult(ToolResultBlock.builder().toolUseId("tooluse_zz")
                        .content(ToolResultContentBlock.fromText("ok")).build()))
                .build();

        try (BedrockRuntimeClient client = bedrockRuntime()) {
            ValidationException error = assertThrows(ValidationException.class,
                    () -> client.converse(request -> request.modelId(MODEL)
                            .messages(userText(), assistant, result)
                            .toolConfig(config -> config.tools(tool("a")))));

            assertEquals(400, error.statusCode());
            assertEquals("Expected toolResult blocks at messages.2.content for the following Ids: tooluse_a1,"
                    + " but found: tooluse_zz", error.awsErrorDetails().errorMessage());
        }
    }

    private static BedrockRuntimeClient bedrockRuntime() {
        return AwsTestClients.create(BedrockRuntimeClient.builder(), ACCESS_KEY, "test", Region.US_EAST_1);
    }

    private static Message userText() {
        return Message.builder().role(ConversationRole.USER).content(ContentBlock.fromText("hi")).build();
    }

    private static Tool tool(String name) {
        Document schema = Document.fromMap(Map.of("type", Document.fromString("object")));
        return Tool.fromToolSpec(ToolSpecification.builder().name(name)
                .inputSchema(ToolInputSchema.fromJson(schema)).build());
    }

    private static String body(String messages, String toolConfig) {
        return "{\"messages\": [" + messages + "]"
                + (toolConfig == null ? "" : ", \"toolConfig\": " + toolConfig) + "}";
    }

    private static String toolUse(String... ids) {
        StringBuilder content = new StringBuilder();
        for (String id : ids) {
            content.append(content.isEmpty() ? "" : ", ")
                    .append("{\"toolUse\": {\"toolUseId\": \"").append(id).append("\", \"name\": \"a\", \"input\": {}}}");
        }
        return "{\"role\": \"assistant\", \"content\": [" + content + "]}";
    }

    private static String toolResult(String... ids) {
        StringBuilder content = new StringBuilder();
        for (String id : ids) {
            content.append(content.isEmpty() ? "" : ", ")
                    .append("{\"toolResult\": {\"toolUseId\": \"").append(id)
                    .append("\", \"content\": [{\"text\": \"ok\"}]}}");
        }
        return "{\"role\": \"user\", \"content\": [" + content + "]}";
    }
}
