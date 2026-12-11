package io.floci.aws.services.bedrockruntime.backend;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.OutputStream;

import static io.floci.aws.services.bedrockruntime.backend.InvokeModelBodies.invalid;

/**
 * The InvokeModel body formats the cli backend answers, each translated to a Converse request for
 * the command and back to that format's response.
 *
 * <p>As on Bedrock, the model decides the format: the provider in the model ID ({@code anthropic}
 * or {@code openai}, after an optional cross-Region prefix such as {@code us.}, and after the last
 * {@code /} of an ARN). A model ID that names neither, such as an application inference profile
 * ARN or a local alias, gets the Anthropic format when the body carries {@code anthropic_version};
 * anything else is a 400 {@code ValidationException}.
 */
enum InvokeModelFormat {

    ANTHROPIC_MESSAGES,
    OPENAI_CHAT_COMPLETIONS;

    /**
     * Parses an InvokeModel body without copying it.
     *
     * @throws io.floci.aws.core.common.AwsException a 400 {@code ValidationException} when the body
     *         is not a single JSON object, including when anything follows the object
     */
    static ObjectNode readBody(ObjectMapper mapper, byte[] body) {
        JsonNode node;
        try {
            node = body == null || body.length == 0 ? null : InvokeModelBodies.readStrict(mapper, body);
        } catch (JacksonException e) {
            throw invalid("The InvokeModel body must be a JSON object.");
        }
        if (!(node instanceof ObjectNode object)) {
            throw invalid("The InvokeModel body must be a JSON object.");
        }
        return object;
    }

    /**
     * The format of {@code body} sent to {@code modelId}.
     *
     * @throws io.floci.aws.core.common.AwsException a 400 {@code ValidationException} for any other model
     */
    static InvokeModelFormat select(String modelId, ObjectNode body) {
        if (namesProvider(modelId, "anthropic")) {
            return ANTHROPIC_MESSAGES;
        }
        if (namesProvider(modelId, "openai")) {
            return OPENAI_CHAT_COMPLETIONS;
        }
        if (body.has("anthropic_version")) {
            return ANTHROPIC_MESSAGES;
        }
        throw invalid("The bedrock-runtime cli backend answers InvokeModel only with an Anthropic Claude Messages "
                + "body (an anthropic model, or a body with anthropic_version) or an OpenAI Chat Completions body "
                + "(an openai model); model " + modelId + " is neither.");
    }

    /**
     * The Converse request the command receives for {@code body}, sent with InvokeModelWithResponseStream
     * when {@code stream} is set and with InvokeModel otherwise.
     */
    ObjectNode toConverseRequest(ObjectMapper mapper, String modelId, ObjectNode body, boolean stream) {
        return switch (this) {
            case ANTHROPIC_MESSAGES -> AnthropicMessages.toConverseRequest(mapper, body);
            case OPENAI_CHAT_COMPLETIONS -> OpenAiChatCompletions.toConverseRequest(mapper, modelId, body, stream);
        };
    }

    /** The InvokeModel response body for the Converse response built from the command's answer. */
    ObjectNode toInvokeModelResponse(ObjectMapper mapper, String modelId, ObjectNode converseResponse) {
        return switch (this) {
            case ANTHROPIC_MESSAGES -> AnthropicMessages.toInvokeModelResponse(mapper, modelId, converseResponse);
            case OPENAI_CHAT_COMPLETIONS -> OpenAiChatCompletions.toInvokeModelResponse(mapper, modelId, converseResponse);
        };
    }

    /**
     * The sink that writes the InvokeModelWithResponseStream response for {@code body} to {@code out}:
     * the ConverseStream events of the command's answer as this format's stream events.
     */
    CliStreamWriter.Sink streamSink(ObjectMapper mapper, String modelId, ObjectNode body, OutputStream out,
            long startNanos) {
        return switch (this) {
            case ANTHROPIC_MESSAGES -> new AnthropicMessagesStream(mapper, out, modelId, startNanos);
            case OPENAI_CHAT_COMPLETIONS -> new OpenAiChatCompletionsStream(mapper, out, modelId,
                    OpenAiChatCompletions.includeUsage(body), startNanos);
        };
    }

    private static boolean namesProvider(String modelId, String provider) {
        String resource = modelId.substring(modelId.lastIndexOf('/') + 1);
        return resource.startsWith(provider + ".") || resource.contains("." + provider + ".");
    }
}
