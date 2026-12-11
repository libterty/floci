package io.floci.aws.services.bedrockruntime.backend;

import io.floci.aws.core.common.AwsException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Validation and Converse building blocks shared by the InvokeModel body formats in
 * {@link AnthropicMessages} and {@link OpenAiChatCompletions}. Values are moved into the Converse
 * request by reference, not copied, so a large message or image is held in memory once.
 */
final class InvokeModelBodies {

    private InvokeModelBodies() {
    }

    /** The 400 {@code ValidationException} for a malformed InvokeModel body. */
    static AwsException invalid(String message) {
        return new AwsException("ValidationException", message, 400);
    }

    /** Whether {@code body} has {@code field} with a value other than JSON null. */
    static boolean present(JsonNode body, String field) {
        JsonNode value = body.get(field);
        return value != null && !value.isNull();
    }

    /** The value of {@code field} as a positive int, or -1 when it is not one. */
    static int positiveInt(JsonNode body, String field) {
        JsonNode value = body.get(field);
        return value != null && value.isIntegralNumber() && value.canConvertToInt() && value.intValue() > 0
                ? value.intValue() : -1;
    }

    /** Copies a numeric sampling parameter, when present, under its Converse name. */
    static void putNumber(ObjectNode inferenceConfig, String converseName, JsonNode body, String field) {
        if (!present(body, field)) {
            return;
        }
        JsonNode value = body.get(field);
        if (!value.isNumber()) {
            throw invalid(field + " must be a number.");
        }
        inferenceConfig.set(converseName, value);
    }

    /**
     * Copies stop sequences, when present, to {@code stopSequences}: an array of strings, or a
     * single string when {@code allowString} is set.
     */
    static void putStopSequences(ObjectNode inferenceConfig, JsonNode body, String field, boolean allowString) {
        if (!present(body, field)) {
            return;
        }
        JsonNode value = body.get(field);
        String expected = allowString ? " must be a string or an array of strings." : " must be an array of strings.";
        ArrayNode sequences = inferenceConfig.putArray("stopSequences");
        if (allowString && value.isString()) {
            sequences.add(value);
            return;
        }
        if (!value.isArray()) {
            throw invalid(field + expected);
        }
        for (JsonNode sequence : value) {
            if (!sequence.isString()) {
                throw invalid(field + expected);
            }
            sequences.add(sequence);
        }
    }

    /** A Converse {@code toolSpec} entry. {@code description} may be null. */
    static ObjectNode toolSpec(ObjectMapper mapper, String name, JsonNode description, JsonNode schema) {
        ObjectNode entry = mapper.createObjectNode();
        ObjectNode spec = entry.putObject("toolSpec");
        spec.put("name", name);
        if (description != null && description.isString()) {
            spec.set("description", description);
        }
        spec.putObject("inputSchema").set("json", schema);
        return entry;
    }

    /** A Converse {@code toolChoice} with one of the keys {@code auto}, {@code any} or {@code tool}. */
    static ObjectNode toolChoice(ObjectMapper mapper, String kind, String toolName) {
        ObjectNode choice = mapper.createObjectNode();
        ObjectNode body = choice.putObject(kind);
        if (toolName != null) {
            body.put("name", toolName);
        }
        return choice;
    }

    /**
     * Moves every field of {@code body} not in {@code handled} to {@code additionalModelRequestFields},
     * where Converse carries model-specific parameters.
     */
    static void putAdditionalFields(ObjectNode converse, ObjectNode body, Set<String> handled) {
        ObjectNode additional = null;
        for (Map.Entry<String, JsonNode> field : body.properties()) {
            if (handled.contains(field.getKey())) {
                continue;
            }
            if (additional == null) {
                additional = converse.putObject("additionalModelRequestFields");
            }
            additional.set(field.getKey(), field.getValue());
        }
    }

    /** A Converse usage counter, or 0 when the response has none. */
    static long usageCounter(ObjectNode converseResponse, String field) {
        JsonNode value = converseResponse.path("usage").get(field);
        return value != null && value.isIntegralNumber() && value.canConvertToLong() ? value.longValue() : 0L;
    }

    /** A random identifier with the given prefix, for the response {@code id}. */
    static String responseId(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "");
    }
}
