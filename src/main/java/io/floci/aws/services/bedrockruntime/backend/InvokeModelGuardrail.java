package io.floci.aws.services.bedrockruntime.backend;

import tools.jackson.databind.node.ObjectNode;

import java.io.OutputStream;
import java.util.HexFormat;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * The guardrail of one InvokeModel or InvokeModelWithResponseStream call, applied around the Converse request its body
 * is translated to. The rules are documented in {@code docs/services/bedrock-runtime.md}.
 */
public interface InvokeModelGuardrail {

    /** The guarded answer: the InvokeModel body, and the Converse response its metrics are read from. */
    record Answer(ObjectNode body, ObjectNode converse) {
    }

    /** Refuses a request the guardrail cannot apply to, and returns {@code body} as the model reads it. */
    ObjectNode prepare(ObjectNode body);

    /** Answers {@code request} through {@code model}; {@code toBody} turns a Converse response into the body. */
    Answer invoke(ObjectNode request, UnaryOperator<ObjectNode> model, UnaryOperator<ObjectNode> toBody);

    /** Like {@link #invoke}, as ConverseStream event frames; the input is checked before this returns. */
    Consumer<OutputStream> invokeStream(ObjectNode request, Function<ObjectNode, Consumer<OutputStream>> model);

    /** The fields the stream's last chunk carries, once the stream {@link #invokeStream} returned was written. */
    ObjectNode lastChunkFields();

    /** Whether the guardrail blocked the input, so the stream {@link #invokeStream} returned is its own answer. */
    boolean inputBlocked();

    /** The id of an answer the guardrail wrote itself, as AWS was measured answering one. */
    static String responseId() {
        return "bedrock-guardrails-" + HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextInt());
    }
}
