package io.floci.aws.services.bedrockruntime.backend;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static io.floci.aws.services.bedrockruntime.backend.InvokeModelBodies.invalid;
import static io.floci.aws.services.bedrockruntime.backend.InvokeModelBodies.present;

/**
 * The OpenAI Chat Completions body that InvokeModel takes for OpenAI models ({@code openai.*}),
 * translated to a Converse request and back, following the field mapping Bedrock documents for
 * these models: {@code system} and {@code developer} messages become {@code system}; user,
 * assistant and tool messages become Converse messages, consecutive ones of the same Converse role
 * joined into one; {@code max_completion_tokens} (or {@code max_tokens}), {@code temperature},
 * {@code top_p} and {@code stop} become {@code inferenceConfig}; every other field except
 * {@code model}, {@code stream}, {@code stream_options} and {@code n} goes unchanged to
 * {@code additionalModelRequestFields}. As on Bedrock, the models take text input only,
 * {@code model} must match the model ID in the path, and {@code stream}, when present, must match the
 * operation: false for InvokeModel, true for InvokeModelWithResponseStream.
 */
final class OpenAiChatCompletions {

    private static final Set<String> HANDLED = Set.of("model", "stream", "stream_options", "n", "messages",
            "max_completion_tokens", "max_tokens", "temperature", "top_p", "stop", "tools", "tool_choice");

    private static final Map<String, String> FINISH_REASONS = Map.of(
            "tool_use", "tool_calls",
            "max_tokens", "length",
            "model_context_window_exceeded", "length",
            "content_filtered", "content_filter",
            "guardrail_intervened", "content_filter");

    private OpenAiChatCompletions() {
    }

    /**
     * Builds the Converse request for a Chat Completions body sent to {@code modelId}, with
     * InvokeModelWithResponseStream when {@code stream} is set and InvokeModel otherwise.
     *
     * @throws io.floci.aws.core.common.AwsException a 400 {@code ValidationException} naming the
     *         first field that is missing or malformed
     */
    static ObjectNode toConverseRequest(ObjectMapper mapper, String modelId, ObjectNode body, boolean stream) {
        if (body.has("anthropic_version")) {
            throw invalid("The model " + modelId + " takes an OpenAI Chat Completions body; remove anthropic_version.");
        }
        if (present(body, "model") && !modelId.equals(body.get("model").stringValue(null))) {
            throw invalid("model in the request body must match the model ID in the request path.");
        }
        if (present(body, "stream") && !(body.get("stream").isBoolean() && body.get("stream").booleanValue() == stream)) {
            throw invalid(stream ? "stream must be true or omitted for InvokeModelWithResponseStream."
                    : "stream must be false or omitted for InvokeModel.");
        }
        if (present(body, "n") && InvokeModelBodies.positiveInt(body, "n") != 1) {
            throw invalid("n must be 1.");
        }
        ObjectNode converse = mapper.createObjectNode();
        ArrayNode system = mapper.createArrayNode();
        converse.set("messages", messages(mapper, body.get("messages"), system));
        if (!system.isEmpty()) {
            converse.set("system", system);
        }
        ObjectNode inferenceConfig = mapper.createObjectNode();
        putMaxTokens(inferenceConfig, body);
        InvokeModelBodies.putNumber(inferenceConfig, "temperature", body, "temperature");
        InvokeModelBodies.putNumber(inferenceConfig, "topP", body, "top_p");
        InvokeModelBodies.putStopSequences(inferenceConfig, body, "stop", true);
        if (!inferenceConfig.isEmpty()) {
            converse.set("inferenceConfig", inferenceConfig);
        }
        if (present(body, "tools") || present(body, "tool_choice")) {
            converse.set("toolConfig", toolConfig(mapper, body));
        }
        InvokeModelBodies.putAdditionalFields(converse, body, HANDLED);
        return converse;
    }

    /**
     * Builds the chat completion for a Converse response: one choice whose content is the answer
     * text, preceded by any reasoning wrapped in {@code <reasoning>} tags as Bedrock's InvokeModel
     * returns it, and whose {@code tool_calls} carry the tool-use blocks.
     */
    static ObjectNode toInvokeModelResponse(ObjectMapper mapper, String modelId, ObjectNode converse) {
        StringBuilder reasoning = new StringBuilder();
        StringBuilder text = new StringBuilder();
        ArrayNode toolCalls = mapper.createArrayNode();
        for (JsonNode block : converse.path("output").path("message").path("content")) {
            if (block.path("text").isString()) {
                text.append(block.path("text").stringValue());
            } else if (block.get("toolUse") instanceof ObjectNode toolUse) {
                ObjectNode call = toolCalls.addObject();
                call.set("id", toolUse.get("toolUseId"));
                call.put("type", "function");
                ObjectNode function = call.putObject("function");
                function.set("name", toolUse.get("name"));
                function.put("arguments", mapper.writeValueAsString(toolUse.path("input")));
            } else if (block.path("reasoningContent").path("reasoningText").path("text").isString()) {
                reasoning.append(block.path("reasoningContent").path("reasoningText").path("text").stringValue());
            }
        }
        ObjectNode response = mapper.createObjectNode();
        response.put("id", InvokeModelBodies.responseId("chatcmpl-"));
        response.put("object", "chat.completion");
        response.put("created", Instant.now().getEpochSecond());
        response.put("model", modelId);
        ObjectNode choice = response.putArray("choices").addObject();
        choice.put("index", 0);
        ObjectNode message = choice.putObject("message");
        message.put("role", "assistant");
        if (!reasoning.isEmpty()) {
            text.insert(0, "<reasoning>" + reasoning + "</reasoning>");
        }
        if (text.isEmpty() && !toolCalls.isEmpty()) {
            message.putNull("content");
        } else {
            message.put("content", text.toString());
        }
        if (!toolCalls.isEmpty()) {
            message.set("tool_calls", toolCalls);
        }
        choice.put("finish_reason", finishReason(converse.path("stopReason").stringValue("end_turn")));
        response.set("usage", usage(mapper, converse));
        return response;
    }

    /** The Chat Completions {@code finish_reason} for a Converse {@code stopReason}. */
    static String finishReason(String converseStopReason) {
        return FINISH_REASONS.getOrDefault(converseStopReason, "stop");
    }

    /**
     * The Chat Completions {@code usage} for {@code converse}, a Converse response or a ConverseStream
     * {@code metadata}: both carry {@code usage}.
     */
    static ObjectNode usage(ObjectMapper mapper, ObjectNode converse) {
        ObjectNode usage = mapper.createObjectNode();
        usage.put("prompt_tokens", InvokeModelBodies.usageCounter(converse, "inputTokens"));
        usage.put("completion_tokens", InvokeModelBodies.usageCounter(converse, "outputTokens"));
        usage.put("total_tokens", InvokeModelBodies.usageCounter(converse, "totalTokens"));
        return usage;
    }

    /** Whether the body asks for a final usage chunk with {@code stream_options.include_usage}. */
    static boolean includeUsage(ObjectNode body) {
        JsonNode includeUsage = body.path("stream_options").path("include_usage");
        return includeUsage.isBoolean() && includeUsage.booleanValue();
    }

    private static void putMaxTokens(ObjectNode inferenceConfig, ObjectNode body) {
        for (String field : new String[] {"max_completion_tokens", "max_tokens"}) {
            if (present(body, field)) {
                int value = InvokeModelBodies.positiveInt(body, field);
                if (value < 0) {
                    throw invalid(field + " must be a positive integer.");
                }
                inferenceConfig.put("maxTokens", value);
                return;
            }
        }
    }

    private static ArrayNode messages(ObjectMapper mapper, JsonNode messages, ArrayNode system) {
        if (messages == null || !messages.isArray() || messages.isEmpty()) {
            throw invalid("messages is required and must be a non-empty array.");
        }
        ArrayNode converted = mapper.createArrayNode();
        for (int i = 0; i < messages.size(); i++) {
            JsonNode message = messages.get(i);
            String where = "messages[" + i + "]";
            switch (message.path("role").stringValue("")) {
                case "system", "developer" -> textBlocks(message.get("content"), where, system);
                case "user" -> textBlocks(message.get("content"), where, contentOf(converted, "user"));
                case "assistant" -> assistant(mapper, message, where, contentOf(converted, "assistant"));
                case "tool" -> contentOf(converted, "user").addObject().set("toolResult", toolResult(mapper, message, where));
                default -> throw invalid(where + ".role must be system, developer, user, assistant or tool.");
            }
        }
        if (converted.isEmpty()) {
            throw invalid("messages must contain at least one user message.");
        }
        return converted;
    }

    /** The content of the last Converse message when it has {@code role}, or of a new one. */
    private static ArrayNode contentOf(ArrayNode converted, String role) {
        if (!converted.isEmpty() && converted.get(converted.size() - 1) instanceof ObjectNode last
                && role.equals(last.path("role").stringValue(null)) && last.get("content") instanceof ArrayNode content) {
            return content;
        }
        ObjectNode message = converted.addObject();
        message.put("role", role);
        return message.putArray("content");
    }

    /** Adds a string or an array of text parts as Converse text blocks. */
    private static void textBlocks(JsonNode content, String where, ArrayNode blocks) {
        if (content != null && content.isString()) {
            blocks.addObject().set("text", content);
            return;
        }
        if (content == null || !content.isArray()) {
            throw invalid(where + ".content must be a string or an array of text parts.");
        }
        for (int i = 0; i < content.size(); i++) {
            JsonNode part = content.get(i);
            if (!"text".equals(part.path("type").stringValue(null)) || !part.path("text").isString()) {
                throw invalid(where + ".content[" + i + "] must be a text part: OpenAI models on Bedrock take "
                        + "text input only.");
            }
            blocks.addObject().set("text", part.get("text"));
        }
    }

    private static void assistant(ObjectMapper mapper, JsonNode message, String where, ArrayNode blocks) {
        JsonNode content = message.get("content");
        if (content != null && !content.isNull() && !(content.isString() && content.stringValue().isEmpty())) {
            textBlocks(content, where, blocks);
        }
        JsonNode toolCalls = message.get("tool_calls");
        if (toolCalls == null || toolCalls.isNull()) {
            return;
        }
        if (!toolCalls.isArray()) {
            throw invalid(where + ".tool_calls must be an array.");
        }
        for (int i = 0; i < toolCalls.size(); i++) {
            JsonNode call = toolCalls.get(i);
            String callWhere = where + ".tool_calls[" + i + "]";
            JsonNode function = call.path("function");
            if (!call.path("id").isString() || !function.path("name").isString()) {
                throw invalid(callWhere + " must be a function call with a string id and function.name.");
            }
            ObjectNode toolUse = blocks.addObject().putObject("toolUse");
            toolUse.set("toolUseId", call.get("id"));
            toolUse.set("name", function.get("name"));
            toolUse.set("input", arguments(mapper, function.path("arguments").stringValue(""), callWhere));
        }
    }

    private static ObjectNode arguments(ObjectMapper mapper, String arguments, String where) {
        if (arguments.isBlank()) {
            return mapper.createObjectNode();
        }
        JsonNode parsed;
        try {
            parsed = mapper.readTree(arguments);
        } catch (JacksonException e) {
            throw invalid(where + ".function.arguments must be a JSON object string.");
        }
        if (!(parsed instanceof ObjectNode object)) {
            throw invalid(where + ".function.arguments must be a JSON object string.");
        }
        return object;
    }

    private static ObjectNode toolResult(ObjectMapper mapper, JsonNode message, String where) {
        if (!message.path("tool_call_id").isString()) {
            throw invalid(where + ".tool_call_id is required.");
        }
        ObjectNode toolResult = mapper.createObjectNode();
        toolResult.set("toolUseId", message.get("tool_call_id"));
        textBlocks(message.get("content"), where, toolResult.putArray("content"));
        return toolResult;
    }

    private static ObjectNode toolConfig(ObjectMapper mapper, ObjectNode body) {
        ObjectNode toolConfig = mapper.createObjectNode();
        ArrayNode tools = toolConfig.putArray("tools");
        JsonNode raw = body.get("tools");
        if (raw != null && !raw.isNull()) {
            if (!raw.isArray()) {
                throw invalid("tools must be an array.");
            }
            for (int i = 0; i < raw.size(); i++) {
                JsonNode tool = raw.get(i);
                JsonNode function = tool.path("function");
                if (!"function".equals(tool.path("type").stringValue(null)) || !function.path("name").isString()) {
                    throw invalid("tools[" + i + "] must be a function tool with a string function.name.");
                }
                JsonNode parameters = function.get("parameters");
                if (parameters == null || parameters.isNull()) {
                    // Converse requires an input schema; OpenAI's default is a function without parameters.
                    parameters = mapper.createObjectNode().put("type", "object").set("properties", mapper.createObjectNode());
                } else if (!parameters.isObject()) {
                    throw invalid("tools[" + i + "].function.parameters must be an object.");
                }
                tools.add(InvokeModelBodies.toolSpec(mapper, function.path("name").stringValue(),
                        function.get("description"), parameters));
            }
        }
        if (present(body, "tool_choice")) {
            toolConfig.set("toolChoice", toolChoice(mapper, body.get("tool_choice")));
        }
        return toolConfig;
    }

    private static ObjectNode toolChoice(ObjectMapper mapper, JsonNode choice) {
        if (choice.isString() && choice.stringValue().equals("auto")) {
            return InvokeModelBodies.toolChoice(mapper, "auto", null);
        }
        if (choice.isString() && choice.stringValue().equals("required")) {
            return InvokeModelBodies.toolChoice(mapper, "any", null);
        }
        JsonNode name = choice.path("function").path("name");
        if ("function".equals(choice.path("type").stringValue(null)) && name.isString()) {
            return InvokeModelBodies.toolChoice(mapper, "tool", name.stringValue());
        }
        throw invalid("tool_choice must be auto, required or a function choice; none is not supported by the cli backend.");
    }
}
