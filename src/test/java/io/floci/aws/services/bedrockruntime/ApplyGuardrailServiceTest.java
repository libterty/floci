package io.floci.aws.services.bedrockruntime;

import io.floci.aws.core.common.AwsException;
import io.floci.aws.core.common.JacksonConfig;
import io.floci.aws.services.bedrock.BedrockService;
import io.floci.aws.services.bedrock.model.Guardrail;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApplyGuardrailServiceTest {

    private static final String REGION = "us-east-1";

    private final ObjectMapper mapper = JacksonConfig.jsonMapper();
    private final BedrockService bedrock = mock(BedrockService.class);
    private ApplyGuardrailService service;

    @BeforeEach
    void setUp() {
        service = new ApplyGuardrailService(bedrock);
    }

    /** A stored guardrail anonymizing each (name, pattern) pair. */
    private String guardrailWithRegexes(String... namePatterns) {
        ObjectNode policy = mapper.createObjectNode();
        ArrayNode regexes = policy.putArray("regexes");
        for (int i = 0; i < namePatterns.length; i += 2) {
            regexes.addObject().put("name", namePatterns[i]).put("pattern", namePatterns[i + 1])
                    .put("action", "ANONYMIZE");
        }
        Guardrail guardrail = new Guardrail();
        guardrail.setGuardrailId("gr1");
        guardrail.setBlockedInputMessaging("in");
        guardrail.setBlockedOutputsMessaging("out");
        guardrail.setSensitiveInformationPolicy(policy);
        when(bedrock.getGuardrail("gr1", "DRAFT", REGION)).thenReturn(guardrail);
        return "gr1";
    }

    private ObjectNode request(String source, String... texts) {
        ObjectNode request = mapper.createObjectNode().put("source", source);
        ArrayNode content = request.putArray("content");
        for (String text : texts) {
            content.addObject().putObject("text").put("text", text);
        }
        return request;
    }

    private static List<String> outputs(JsonNode response) {
        return response.path("outputs").valueStream().map(output -> output.path("text").stringValue()).toList();
    }

    @Test
    void aRequestWithoutSourceOrContentIsRefusedWithEveryViolation() {
        String id = guardrailWithRegexes("n", "x");

        AwsException error = assertThrows(AwsException.class,
                () -> service.apply(REGION, id, "DRAFT", mapper.createObjectNode().put("outputScope", "ALL")));

        assertEquals("ValidationException", error.getErrorCode());
        assertEquals("3 validation errors detected: "
                + "Value null at 'source' failed to satisfy constraint: Member must not be null; "
                + "Value null at 'content' failed to satisfy constraint: Member must not be null; "
                + "Value 'ALL' at 'outputScope' failed to satisfy constraint: "
                + "Member must satisfy enum value set: [FULL, INTERVENTIONS]", error.getMessage());
    }

    @Test
    void eachContentBlockIsMaskedOnItsOwn() {
        String id = guardrailWithRegexes("ticket", "TKT-[0-9]+");

        JsonNode response = service.apply(REGION, id, "DRAFT", request("OUTPUT", "See TKT-1.", "Fine.", "TKT-22"));

        assertEquals(List.of("See {ticket}.", "Fine.", "{ticket}"), outputs(response));
    }

    @Test
    void overlappingMatchesAreMaskedWholeByTheEarliest() {
        String id = guardrailWithRegexes("code", "AB-[0-9]{4}", "digits", "[0-9]{6}");

        JsonNode response = service.apply(REGION, id, "DRAFT", request("OUTPUT", "Code AB-123456 here."));

        assertEquals(List.of("Code {code} here."), outputs(response));
    }

    @Test
    void groundingSourcesAndQueriesAreNotGuarded() {
        String id = guardrailWithRegexes("ticket", "TKT-[0-9]+");
        ObjectNode request = request("INPUT");
        ArrayNode content = (ArrayNode) request.get("content");
        ObjectNode source = content.addObject().putObject("text").put("text", "TKT-1 source");
        source.putArray("qualifiers").add("grounding_source");
        content.addObject().putObject("text").put("text", "plain");

        JsonNode response = service.apply(REGION, id, "DRAFT", request);

        assertEquals("NONE", response.path("action").stringValue());
        JsonNode coverage = response.path("guardrailCoverage").path("textCharacters");
        assertEquals(5, coverage.path("guarded").asInt());
        assertEquals(17, coverage.path("total").asInt());
    }
}
