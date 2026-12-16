package io.floci.aws.services.bedrockruntime;

import io.floci.aws.core.common.AwsException;
import io.floci.aws.core.common.JacksonConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The tool checks Bedrock makes on a Converse request before any model runs, with the messages
 * measured on AWS (floci-io/floci#11251).
 */
class ConverseToolValidatorTest {

    private static final ObjectMapper MAPPER = JacksonConfig.jsonMapper();
    private static final String NAME_64 = "a".repeat(64);
    private static final String NAME_65 = "a".repeat(65);
    private static final String USER_HI = "{\"role\":\"user\",\"content\":[{\"text\":\"hi\"}]}";

    static Stream<Arguments> refused() {
        return Stream.of(
                Arguments.of("empty tools",
                        request(USER_HI, "{\"tools\":[]}"),
                        "The provided request is not valid"),
                Arguments.of("duplicate tool name",
                        request(USER_HI, tools("a", "a")),
                        "The tool a is already defined at toolConfig.tools.1."),
                Arguments.of("duplicate tool name names the first definition",
                        request(USER_HI, tools("x", "a", "b", "a")),
                        "The tool a is already defined at toolConfig.tools.2."),
                Arguments.of("tool name outside the pattern",
                        request(USER_HI, tools("bad name!")),
                        "1 validation error detected: Value 'bad name!' at 'toolConfig.tools.1.member.toolSpec.name'"
                                + " failed to satisfy constraint: Member must satisfy regular expression pattern:"
                                + " [a-zA-Z0-9_-]+"),
                Arguments.of("tool name of 65 characters",
                        request(USER_HI, tools(NAME_65)),
                        "1 validation error detected: Value '" + NAME_65
                                + "' at 'toolConfig.tools.1.member.toolSpec.name' failed to satisfy constraint:"
                                + " Member must have length less than or equal to 64"),
                Arguments.of("second tool name outside the pattern counts tools from 1",
                        request(USER_HI, tools("ok", "no.dots")),
                        "1 validation error detected: Value 'no.dots' at 'toolConfig.tools.2.member.toolSpec.name'"
                                + " failed to satisfy constraint: Member must satisfy regular expression pattern:"
                                + " [a-zA-Z0-9_-]+"),
                Arguments.of("toolChoice names no tool",
                        request(USER_HI, "{\"tools\":[" + tool("a") + "],\"toolChoice\":{\"tool\":{\"name\":\"missing\"}}}"),
                        "The tool missing at toolConfig.toolChoice.name is not defined in tools."),
                Arguments.of("toolUse history without toolConfig",
                        request(USER_HI + "," + assistantToolUse("tooluse_a1") + "," + userToolResult("tooluse_a1"),
                                null),
                        "The toolConfig field must be defined when using toolUse and toolResult content blocks."),
                Arguments.of("toolResult alone without toolConfig",
                        request(userToolResult("tooluse_a1"), null),
                        "The toolConfig field must be defined when using toolUse and toolResult content blocks."),
                Arguments.of("toolResult id not in the previous assistant turn",
                        request(USER_HI + "," + assistantToolUse("tooluse_a1") + "," + userToolResult("tooluse_zz"),
                                tools("a")),
                        "Expected toolResult blocks at messages.2.content for the following Ids: tooluse_a1,"
                                + " but found: tooluse_zz"),
                Arguments.of("two toolUse blocks, one toolResult",
                        request(USER_HI + "," + assistantToolUse("tooluse_a1", "tooluse_a2") + ","
                                + userToolResult("tooluse_a1"), tools("a")),
                        "Expected toolResult blocks at messages.2.content for the following Ids: tooluse_a2"),
                Arguments.of("user turn without any toolResult after a toolUse",
                        request(USER_HI + "," + assistantToolUse("tooluse_a1", "tooluse_a2") + "," + USER_HI,
                                tools("a")),
                        "Expected toolResult blocks at messages.2.content for the following Ids: tooluse_a1,"
                                + " tooluse_a2"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refused")
    void refusesWithBedrocksMessage(String description, JsonNode request, String message) {
        AwsException e = assertThrows(AwsException.class, () -> ConverseToolValidator.validate(request));

        assertEquals("ValidationException", e.getErrorCode());
        assertEquals(400, e.getHttpStatus());
        assertEquals(message, e.getMessage());
    }

    static Stream<Arguments> accepted() {
        return Stream.of(
                Arguments.of("no toolConfig and no tool blocks", request(USER_HI, null)),
                Arguments.of("tool name of 64 characters", request(USER_HI, tools(NAME_64))),
                Arguments.of("tool name with digits, underscore and hyphen", request(USER_HI, tools("get_Weather-2"))),
                Arguments.of("toolChoice any",
                        request(USER_HI, "{\"tools\":[" + tool("a") + "],\"toolChoice\":{\"any\":{}}}")),
                Arguments.of("toolChoice auto",
                        request(USER_HI, "{\"tools\":[" + tool("a") + "],\"toolChoice\":{\"auto\":{}}}")),
                Arguments.of("toolChoice naming a defined tool",
                        request(USER_HI, "{\"tools\":[" + tool("a") + "," + tool("b")
                                + "],\"toolChoice\":{\"tool\":{\"name\":\"b\"}}}")),
                Arguments.of("matching toolResult",
                        request(USER_HI + "," + assistantToolUse("tooluse_a1") + "," + userToolResult("tooluse_a1"),
                                tools("a"))),
                Arguments.of("parallel toolResults in another order",
                        request(USER_HI + "," + assistantToolUse("tooluse_a1", "tooluse_a2") + ","
                                + userToolResult("tooluse_a2", "tooluse_a1"), tools("a"))),
                Arguments.of("error toolResult",
                        request(USER_HI + "," + assistantToolUse("tooluse_a1") + ","
                                + "{\"role\":\"user\",\"content\":[{\"toolResult\":{\"toolUseId\":\"tooluse_a1\","
                                + "\"content\":[{\"text\":\"boom\"}],\"status\":\"error\"}}]}", tools("a"))),
                Arguments.of("toolUse as the last turn",
                        request(USER_HI + "," + assistantToolUse("tooluse_a1"), tools("a"))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("accepted")
    void accepts(String description, JsonNode request) {
        assertDoesNotThrow(() -> ConverseToolValidator.validate(request));
    }

    @Test
    void reportsEveryToolNameViolation() {
        JsonNode request = request(USER_HI, tools("bad name!", NAME_65));

        AwsException e = assertThrows(AwsException.class, () -> ConverseToolValidator.validate(request));

        assertEquals("2 validation errors detected: Value 'bad name!' at 'toolConfig.tools.1.member.toolSpec.name'"
                + " failed to satisfy constraint: Member must satisfy regular expression pattern: [a-zA-Z0-9_-]+;"
                + " Value '" + NAME_65 + "' at 'toolConfig.tools.2.member.toolSpec.name' failed to satisfy"
                + " constraint: Member must have length less than or equal to 64", e.getMessage());
    }

    private static JsonNode request(String messages, String toolConfig) {
        String body = "{\"messages\":[" + messages + "]"
                + (toolConfig == null ? "" : ",\"toolConfig\":" + toolConfig) + "}";
        return MAPPER.readTree(body);
    }

    private static String tools(String... names) {
        StringBuilder tools = new StringBuilder("{\"tools\":[");
        for (int i = 0; i < names.length; i++) {
            tools.append(i == 0 ? "" : ",").append(tool(names[i]));
        }
        return tools.append("]}").toString();
    }

    private static String tool(String name) {
        return "{\"toolSpec\":{\"name\":\"" + name + "\",\"inputSchema\":{\"json\":{\"type\":\"object\"}}}}";
    }

    private static String assistantToolUse(String... ids) {
        StringBuilder content = new StringBuilder();
        for (String id : ids) {
            content.append(content.isEmpty() ? "" : ",")
                    .append("{\"toolUse\":{\"toolUseId\":\"").append(id).append("\",\"name\":\"a\",\"input\":{}}}");
        }
        return "{\"role\":\"assistant\",\"content\":[" + content + "]}";
    }

    private static String userToolResult(String... ids) {
        StringBuilder content = new StringBuilder();
        for (String id : ids) {
            content.append(content.isEmpty() ? "" : ",")
                    .append("{\"toolResult\":{\"toolUseId\":\"").append(id)
                    .append("\",\"content\":[{\"text\":\"ok\"}]}}");
        }
        return "{\"role\":\"user\",\"content\":[" + content + "]}";
    }
}
