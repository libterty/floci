package io.floci.aws.services.bedrockruntime;

import io.floci.aws.core.common.AwsException;
import io.floci.aws.core.common.SmithyValidationErrors;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The tool checks Bedrock makes on a Converse or ConverseStream request before any model runs, with
 * the messages measured on AWS (floci-io/floci#11251). Tool indexes count from 1, as Bedrock's
 * constraint messages do; message indexes count from 0.
 */
final class ConverseToolValidator {

    private static final String TOOL_NAME_PATTERN = "[a-zA-Z0-9_-]+";
    private static final Pattern TOOL_NAME = Pattern.compile(TOOL_NAME_PATTERN);
    private static final int TOOL_NAME_MAX_LENGTH = 64;

    private ConverseToolValidator() {
    }

    static void validate(JsonNode request) {
        JsonNode toolConfig = request.path("toolConfig");
        JsonNode messages = request.path("messages");
        if (!toolConfig.isObject()) {
            if (hasToolBlocks(messages)) {
                throw invalid("The toolConfig field must be defined when using toolUse and toolResult content blocks.");
            }
            return;
        }
        validateToolConfig(toolConfig);
        validateToolResults(messages);
    }

    private static void validateToolConfig(JsonNode toolConfig) {
        JsonNode tools = toolConfig.path("tools");
        if (!tools.isArray()) {
            return;
        }
        if (tools.isEmpty()) {
            throw invalid("The provided request is not valid");
        }
        List<String> violations = new ArrayList<>();
        Map<String, Integer> firstDefinitions = new HashMap<>();
        String duplicate = null;
        for (int i = 0; i < tools.size(); i++) {
            JsonNode nameNode = tools.get(i).path("toolSpec").path("name");
            if (!nameNode.isString()) {
                continue;
            }
            String name = nameNode.asString();
            int index = i + 1;
            String path = "toolConfig.tools." + index + ".member.toolSpec.name";
            String length = SmithyValidationErrors.lengthOutOfRange(path, name, 1, TOOL_NAME_MAX_LENGTH);
            if (length != null) {
                violations.add(length);
            }
            if (!TOOL_NAME.matcher(name).matches()) {
                violations.add(SmithyValidationErrors.pattern(path, name, TOOL_NAME_PATTERN));
            }
            Integer first = firstDefinitions.putIfAbsent(name, index);
            if (first != null && duplicate == null) {
                duplicate = "The tool " + name + " is already defined at toolConfig.tools." + first + ".";
            }
        }
        if (!violations.isEmpty()) {
            throw SmithyValidationErrors.validationException(violations);
        }
        if (duplicate != null) {
            throw invalid(duplicate);
        }
        JsonNode chosen = toolConfig.path("toolChoice").path("tool").path("name");
        if (chosen.isString() && !firstDefinitions.containsKey(chosen.asString())) {
            throw invalid("The tool " + chosen.asString() + " at toolConfig.toolChoice.name is not defined in tools.");
        }
    }

    /**
     * A user turn that follows an assistant turn with toolUse blocks must answer each of them with a
     * toolResult. The ids it leaves unanswered are listed; the toolResult ids that answer none of them
     * follow after "but found", as Bedrock answered a toolResult for an unknown id.
     */
    private static void validateToolResults(JsonNode messages) {
        for (int m = 1; m < messages.size(); m++) {
            JsonNode previous = messages.get(m - 1);
            JsonNode current = messages.get(m);
            if (!"assistant".equals(previous.path("role").asString(""))
                    || !"user".equals(current.path("role").asString(""))) {
                continue;
            }
            Set<String> expected = blockIds(previous.path("content"), "toolUse");
            Set<String> found = blockIds(current.path("content"), "toolResult");
            List<String> missing = new ArrayList<>(expected);
            missing.removeAll(found);
            if (missing.isEmpty()) {
                continue;
            }
            List<String> unexpected = new ArrayList<>(found);
            unexpected.removeAll(expected);
            String message = "Expected toolResult blocks at messages." + m
                    + ".content for the following Ids: " + String.join(", ", missing);
            if (!unexpected.isEmpty()) {
                message += ", but found: " + String.join(", ", unexpected);
            }
            throw invalid(message);
        }
    }

    private static boolean hasToolBlocks(JsonNode messages) {
        for (JsonNode message : messages) {
            for (JsonNode block : message.path("content")) {
                if (block.has("toolUse") || block.has("toolResult")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Set<String> blockIds(JsonNode content, String blockType) {
        Set<String> ids = new LinkedHashSet<>();
        for (JsonNode block : content) {
            JsonNode id = block.path(blockType).path("toolUseId");
            if (id.isString()) {
                ids.add(id.asString());
            }
        }
        return ids;
    }

    private static AwsException invalid(String message) {
        return new AwsException("ValidationException", message, 400);
    }
}
