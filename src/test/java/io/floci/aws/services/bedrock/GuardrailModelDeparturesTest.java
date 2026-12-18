package io.floci.aws.services.bedrock;

import io.floci.aws.core.common.JacksonConfig;
import io.floci.aws.core.common.VendoredResources;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Each departure from the generated Bedrock shapes holds only while botocore still says what AWS was measured not to
 * do. When a botocore bump catches up with AWS, the matching assertion fails and the departure goes.
 */
class GuardrailModelDeparturesTest {

    private static final JsonNode SHAPES = VendoredResources.read("aws/bedrock-request-shapes.json",
            "Bedrock request shapes", input -> JacksonConfig.jsonMapper().readTree(input)).path("shapes");

    private static List<String> enumValues(String shape) {
        List<String> values = new ArrayList<>();
        SHAPES.path(shape).path("enum").forEach(value -> values.add(value.stringValue()));
        return values;
    }

    @Test
    void theModelStillListsDenyAsTheOnlyTopicType() {
        assertEquals(List.of("DENY"), enumValues("GuardrailTopicType"));
    }

    @Test
    void theModelStillBoundsTheQuotasAwsAnswersWithItsOwnMessages() {
        assertEquals(30, SHAPES.path("GuardrailTopicsConfig").path("max").asInt());
        assertEquals(5, SHAPES.path("GuardrailTopicExamples").path("max").asInt());
        assertEquals(100, SHAPES.path("GuardrailWordConfigTextString").path("max").asInt());
    }

    @Test
    void theModelStillAllowsTheElevenRegexesAwsAccepted() {
        // H3 measured eleven; the model's own maximum needs no departure while it is at least that.
        assertTrue(SHAPES.path("GuardrailRegexesConfig").path("max").asInt() >= 11);
    }

    @Test
    void theModelStillLeavesTheFilterTypeAndStrengthUnmarked() {
        assertFalse(SHAPES.path("GuardrailContentFilterType").path("sensitive").asBoolean(false));
        assertFalse(SHAPES.path("GuardrailFilterStrength").path("sensitive").asBoolean(false));
    }

    @Test
    void theModelStillMarksTheModalityAndNotItsList() {
        assertTrue(SHAPES.path("GuardrailModality").path("sensitive").asBoolean(false));
        assertFalse(SHAPES.path("GuardrailModalities").path("sensitive").asBoolean(false));
    }
}
