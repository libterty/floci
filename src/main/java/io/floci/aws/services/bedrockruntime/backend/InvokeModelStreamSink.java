package io.floci.aws.services.bedrockruntime.backend;

import io.floci.aws.core.common.AwsEventStreamWriter;
import io.floci.aws.core.common.JacksonExceptions;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Writes an InvokeModelWithResponseStream response: each model-native stream event goes out as soon
 * as it is built, in a {@code chunk} event whose {@code bytes} is the base64 of the event's JSON.
 * Stream exceptions keep their ConverseStream names, which the {@code ResponseStream} union of this
 * operation also has, except a timeout: {@code ResponseStream} has its own {@code modelTimeoutException}
 * member for it. Subclasses translate the ConverseStream events into their format.
 */
abstract class InvokeModelStreamSink implements CliStreamWriter.Sink {

    /** This operation's stream exception for a timeout. */
    static final String TIMEOUT_EXCEPTION = "modelTimeoutException";

    private static final byte[] CHUNK_PREFIX = "{\"bytes\":\"".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] CHUNK_SUFFIX = "\"}".getBytes(StandardCharsets.US_ASCII);

    protected final ObjectMapper mapper;
    protected final String modelId;
    private final OutputStream out;
    private final long startNanos;
    private long firstByteMillis = -1;
    private ObjectNode lastChunkFields;
    private String guardrailResponseId;

    /** {@code startNanos} is when the request started on {@link System#nanoTime}, for {@code firstByteLatency}. */
    InvokeModelStreamSink(ObjectMapper mapper, OutputStream out, String modelId, long startNanos) {
        this.mapper = mapper;
        this.out = out;
        this.modelId = modelId;
        this.startNanos = startNanos;
    }

    @Override
    public final void exception(String exceptionType, ObjectNode payload) {
        AwsEventStreamWriter.writeException(mapper, out, exceptionType, payload);
    }

    @Override
    public final String timeoutExceptionType() {
        return TIMEOUT_EXCEPTION;
    }

    /** Fields a guardrail adds to the last chunk, next to the invocation metrics. */
    final void lastChunkFields(ObjectNode fields) {
        this.lastChunkFields = fields;
    }

    /** Marks an answer the guardrail wrote without the model: its own response id, and no invocation metrics. */
    final void answeredByGuardrail(String responseId) {
        this.guardrailResponseId = responseId;
    }

    /** The response id: the guardrail's for an answer it wrote, otherwise {@code own}. */
    protected final String responseId(String own) {
        return guardrailResponseId == null ? own : guardrailResponseId;
    }

    /** The protocol error for a toolUse delta on a Converse block that no tool-use contentBlockStart opened. */
    static CliProtocol.ProtocolException toolUseDeltaWithoutStart(int converseIndex) {
        return new CliProtocol.ProtocolException("cli command output: a toolUse delta needs a "
                + "contentBlockStart for block " + converseIndex + " first.");
    }

    /** Writes one native stream event in a {@code chunk} frame and flushes it. */
    protected final void chunk(ObjectNode event) {
        byte[] json;
        try {
            json = mapper.writeValueAsBytes(event);
        } catch (JacksonException e) {
            throw new UncheckedIOException(JacksonExceptions.asIOException(e));
        }
        // Base64 needs no JSON escaping, so the payload is assembled without another serialization pass.
        byte[] encoded = Base64.getEncoder().encode(json);
        byte[] payload = new byte[CHUNK_PREFIX.length + encoded.length + CHUNK_SUFFIX.length];
        System.arraycopy(CHUNK_PREFIX, 0, payload, 0, CHUNK_PREFIX.length);
        System.arraycopy(encoded, 0, payload, CHUNK_PREFIX.length, encoded.length);
        System.arraycopy(CHUNK_SUFFIX, 0, payload, CHUNK_PREFIX.length + encoded.length, CHUNK_SUFFIX.length);
        if (firstByteMillis < 0) {
            firstByteMillis = (System.nanoTime() - startNanos) / 1_000_000;
        }
        AwsEventStreamWriter.writeEvent(out, "chunk", payload);
    }

    /** Writes {@code event} as the last chunk, with the invocation metrics of {@code metadata}. */
    protected final void lastChunk(ObjectNode event, ObjectNode metadata) {
        if (guardrailResponseId == null) {
            event.set("amazon-bedrock-invocationMetrics", invocationMetrics(metadata));
        }
        if (lastChunkFields != null) {
            event.setAll(lastChunkFields);
        }
        chunk(event);
    }

    /**
     * The {@code amazon-bedrock-invocationMetrics} Bedrock adds to the last native event: token counts
     * from the {@code metadata} usage, {@code invocationLatency} from its {@code metrics.latencyMs}, and
     * {@code firstByteLatency} measured when the first chunk was written.
     */
    private ObjectNode invocationMetrics(ObjectNode metadata) {
        InvokeModelResult.Metrics measured = InvokeModelResult.Metrics.of(metadata);
        ObjectNode metrics = mapper.createObjectNode();
        metrics.put("inputTokenCount", measured.inputTokenCount());
        metrics.put("outputTokenCount", measured.outputTokenCount());
        metrics.put("invocationLatency", measured.invocationLatencyMs());
        metrics.put("firstByteLatency", Math.max(firstByteMillis, 0L));
        return metrics;
    }
}
