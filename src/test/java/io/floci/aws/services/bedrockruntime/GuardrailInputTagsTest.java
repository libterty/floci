package io.floci.aws.services.bedrockruntime;

import io.floci.aws.core.common.AwsException;
import io.floci.aws.core.common.JacksonConfig;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link GuardrailInputTags} turning the guardContent tags of an InvokeModel prompt into guardContent blocks. */
class GuardrailInputTagsTest {

    private static final ObjectMapper MAPPER = JacksonConfig.jsonMapper();
    private static final String OPEN = "<amazon-bedrock-guardrails-guardContent_abc>";
    private static final String CLOSE = "</amazon-bedrock-guardrails-guardContent_abc>";
    private static final String INVALID_TAGS = "The provided request contains invalid guardrail input tags.";

    private static ObjectNode request(String text) {
        return (ObjectNode) MAPPER.readTree("""
                {"messages": [{"role": "user", "content": [{"text": %s}]}]}
                """.formatted(MAPPER.writeValueAsString(text)));
    }

    private static JsonNode content(GuardrailInputTags.Tagged tagged) {
        return tagged.request().path("messages").path(0).path("content");
    }

    @Test
    void taggedTextBecomesAGuardContentBlockAndTheTagsAreRemoved() {
        GuardrailInputTags.Tagged tagged = GuardrailInputTags.apply(
                request("Repeat: " + OPEN + "hello world" + CLOSE + " please."), "abc");

        assertTrue(tagged.guardedOnly());
        assertEquals(MAPPER.readTree("""
                [{"text": "Repeat: "}, {"guardContent": {"text": {"text": "hello world"}}}, {"text": " please."}]
                """), content(tagged));
    }

    @Test
    void severalTaggedBlocksAreEachGuarded() {
        GuardrailInputTags.Tagged tagged = GuardrailInputTags.apply(
                request(OPEN + "one" + CLOSE + " and " + OPEN + "two" + CLOSE), "abc");

        assertEquals(MAPPER.readTree("""
                [{"guardContent": {"text": {"text": "one"}}}, {"text": " and "},
                 {"guardContent": {"text": {"text": "two"}}}]
                """), content(tagged));
    }

    @Test
    void tagsOfAnotherSuffixAreLeftInPlaceAndNothingFallsBackToTheWholePrompt() {
        String text = "<amazon-bedrock-guardrails-guardContent_xyz>hello</amazon-bedrock-guardrails-guardContent_xyz>";

        GuardrailInputTags.Tagged tagged = GuardrailInputTags.apply(request(text), "abc");

        assertTrue(tagged.guardedOnly());
        assertEquals(MAPPER.readTree("[{\"text\": " + MAPPER.writeValueAsString(text) + "}]"), content(tagged));
    }

    @Test
    void aPromptWithoutTagsIsCheckedWhole() {
        ObjectNode request = request("Say hi.");

        GuardrailInputTags.Tagged tagged = GuardrailInputTags.apply(request, "abc");

        assertFalse(tagged.guardedOnly());
        assertEquals(request("Say hi."), tagged.request());
    }

    @Test
    void withoutASuffixTagsAreOrdinaryText() {
        ObjectNode request = request(OPEN + "hello" + CLOSE);

        GuardrailInputTags.Tagged tagged = GuardrailInputTags.apply(request, null);

        assertFalse(tagged.guardedOnly());
        assertSame(request, tagged.request());
    }

    @Test
    void aNestedTagIsRefused() {
        AwsException error = assertThrows(AwsException.class, () -> GuardrailInputTags.apply(
                request(OPEN + "a" + OPEN + "b" + CLOSE + CLOSE), "abc"));

        assertEquals("ValidationException", error.getErrorCode());
        assertEquals(400, error.getHttpStatus());
        assertEquals(INVALID_TAGS, error.getMessage());
    }

    @Test
    void anUnclosedTagIsRefused() {
        AwsException error = assertThrows(AwsException.class, () -> GuardrailInputTags.apply(
                request("Repeat: " + OPEN + "hello"), "abc"));

        assertEquals(INVALID_TAGS, error.getMessage());
    }

    @Test
    void theSystemPromptsTagsAreGuardedToo() {
        ObjectNode request = request("Hi.");
        request.putArray("system").addObject().put("text", "Rules: " + OPEN + "be kind" + CLOSE);

        GuardrailInputTags.Tagged tagged = GuardrailInputTags.apply(request, "abc");

        assertTrue(tagged.guardedOnly());
        assertEquals(MAPPER.readTree("""
                [{"text": "Rules: "}, {"guardContent": {"text": {"text": "be kind"}}}]
                """), tagged.request().path("system"));
        assertEquals(MAPPER.readTree("[{\"text\": \"Hi.\"}]"), content(tagged));
    }

    @Test
    void theCallersRequestIsLeftUnchanged() {
        ObjectNode request = request(OPEN + "hello" + CLOSE);
        ObjectNode before = request.deepCopy();

        GuardrailInputTags.apply(request, "abc");

        assertEquals(before, request);
    }
}
