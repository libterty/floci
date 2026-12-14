package io.floci.aws.services.cloudformation.provisioners;

import io.floci.aws.core.common.AwsException;
import io.floci.aws.core.common.JacksonConfig;
import io.floci.aws.services.bedrock.BedrockService;
import io.floci.aws.services.bedrock.model.Guardrail;
import io.floci.aws.services.cloudformation.model.StackResource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BedrockCfnProvisionerGuardrailTest {

    private static final String GUARDRAIL = "AWS::Bedrock::Guardrail";
    private static final String GUARDRAIL_VERSION = "AWS::Bedrock::GuardrailVersion";
    private static final String REGION = "us-east-1";
    private static final String ACCOUNT = "000000000000";
    private static final String ID = "abcdef123456";
    private static final String ARN = "arn:aws:bedrock:us-east-1:000000000000:guardrail/" + ID;
    private static final String KMS_KEY =
            "arn:aws:kms:us-east-1:000000000000:key/11111111-2222-3333-4444-555555555555";
    private static final String PROFILE_ARN =
            "arn:aws:bedrock:us-east-1:000000000000:guardrail-profile/us.guardrail.v1:0";
    private static final String REASONING_POLICY =
            "arn:aws:bedrock:us-east-1:000000000000:automated-reasoning-policy/abcdefghijkl";
    private static final Instant CREATED = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant UPDATED = Instant.parse("2026-01-02T00:00:00Z");
    private static final Set<String> GUARDRAIL_ATTRIBUTES = Set.of("CreatedAt", "FailureRecommendations",
            "GuardrailArn", "GuardrailId", "Status", "StatusReasons", "UpdatedAt", "Version");
    private static final Set<String> VERSION_ATTRIBUTES = Set.of("GuardrailArn", "GuardrailId", "Version");
    private static final String PRIOR_GUARDRAIL_PROPERTIES =
            "{\"Name\":\"guard\",\"BlockedInputMessaging\":\"in\",\"BlockedOutputsMessaging\":\"out\"}";

    private final BedrockService bedrock = mock(BedrockService.class);
    private final BedrockCfnProvisioner provisioner = new BedrockCfnProvisioner(bedrock);
    private final ObjectMapper mapper = JacksonConfig.jsonMapper();

    private static StackResource resource(String type, String logicalId) {
        StackResource resource = new StackResource();
        resource.setLogicalId(logicalId);
        resource.setResourceType(type);
        resource.setAttributes(new HashMap<>());
        return resource;
    }

    /** A real engine, so the schema typing the guardrail arm reads through resolves as in a stack. */
    private static ProvisionContext createContext() {
        return ProvisionContexts.standalone(null, null);
    }

    private static ProvisionContext updateContext(String priorPhysicalId, String priorProperties) {
        return ProvisionContexts.standalone(priorPhysicalId, ProvisionContexts.json(priorProperties));
    }

    private static Guardrail guardrail(String version) {
        Guardrail guardrail = new Guardrail();
        guardrail.setGuardrailId(ID);
        guardrail.setGuardrailArn(ARN);
        guardrail.setVersion(version);
        guardrail.setCreatedAt(CREATED);
        guardrail.setUpdatedAt(UPDATED);
        return guardrail;
    }

    private ObjectNode guardrailProperties() throws Exception {
        return (ObjectNode) mapper.readTree("""
                {
                  "Name": "guard",
                  "Description": "blocks things",
                  "BlockedInputMessaging": "in",
                  "BlockedOutputsMessaging": "out",
                  "KmsKeyArn": "%s",
                  "ContentPolicyConfig": {
                    "FiltersConfig": [{"Type": "HATE", "InputStrength": "HIGH", "OutputStrength": "LOW",
                                       "InputEnabled": true}],
                    "ContentFiltersTierConfig": {"TierName": "STANDARD"}
                  },
                  "TopicPolicyConfig": {
                    "TopicsConfig": [{"Name": "finance", "Definition": "money advice", "Type": "DENY",
                                      "Examples": ["what stock"]}],
                    "TopicsTierConfig": {"TierName": "CLASSIC"}
                  },
                  "WordPolicyConfig": {
                    "WordsConfig": [{"Text": "badword"}],
                    "ManagedWordListsConfig": [{"Type": "PROFANITY"}]
                  },
                  "SensitiveInformationPolicyConfig": {
                    "PiiEntitiesConfig": [{"Type": "EMAIL", "Action": "ANONYMIZE"}],
                    "RegexesConfig": [{"Name": "ids", "Pattern": "id-[0-9]+", "Action": "BLOCK"}]
                  },
                  "ContextualGroundingPolicyConfig": {"FiltersConfig": [{"Type": "GROUNDING", "Threshold": 0.5}]},
                  "AutomatedReasoningPolicyConfig": {"Policies": ["%s"], "ConfidenceThreshold": 0.8},
                  "CrossRegionConfig": {"GuardrailProfileArn": "%s"},
                  "Tags": [{"Key": "team", "Value": "ml"}]
                }
                """.formatted(KMS_KEY, REASONING_POLICY, PROFILE_ARN));
    }

    @Test
    void createSendsTheApiShapeAndPublishesEveryGetAttAttribute() throws Exception {
        ArgumentCaptor<JsonNode> request = ArgumentCaptor.forClass(JsonNode.class);
        when(bedrock.createGuardrail(request.capture(), eq(REGION))).thenReturn(guardrail("DRAFT"));
        StackResource resource = resource(GUARDRAIL, "Guard");

        provisioner.provision(resource, guardrailProperties(), createContext());

        JsonNode sent = request.getValue();
        assertEquals("guard", sent.path("name").asString());
        assertEquals("blocks things", sent.path("description").asString());
        assertEquals("in", sent.path("blockedInputMessaging").asString());
        assertEquals("out", sent.path("blockedOutputsMessaging").asString());
        assertEquals(KMS_KEY, sent.path("kmsKeyId").asString());
        assertFalse(sent.has("kmsKeyArn"));
        assertEquals(PROFILE_ARN, sent.path("crossRegionConfig").path("guardrailProfileIdentifier").asString());
        assertFalse(sent.path("crossRegionConfig").has("guardrailProfileArn"));
        assertEquals(REASONING_POLICY, sent.path("automatedReasoningPolicyConfig").path("policies").get(0).asString());
        assertEquals(0.8, sent.path("automatedReasoningPolicyConfig").path("confidenceThreshold").doubleValue());
        JsonNode content = sent.path("contentPolicyConfig");
        assertEquals("HATE", content.path("filtersConfig").get(0).path("type").asString());
        assertEquals("HIGH", content.path("filtersConfig").get(0).path("inputStrength").asString());
        assertTrue(content.path("filtersConfig").get(0).path("inputEnabled").booleanValue());
        assertEquals("STANDARD", content.path("tierConfig").path("tierName").asString());
        JsonNode topics = sent.path("topicPolicyConfig");
        assertEquals("finance", topics.path("topicsConfig").get(0).path("name").asString());
        assertEquals("what stock", topics.path("topicsConfig").get(0).path("examples").get(0).asString());
        assertEquals("CLASSIC", topics.path("tierConfig").path("tierName").asString());
        assertEquals("badword", sent.path("wordPolicyConfig").path("wordsConfig").get(0).path("text").asString());
        assertEquals("PROFANITY", sent.path("wordPolicyConfig").path("managedWordListsConfig").get(0)
                .path("type").asString());
        assertEquals("ANONYMIZE", sent.path("sensitiveInformationPolicyConfig").path("piiEntitiesConfig").get(0)
                .path("action").asString());
        assertEquals("id-[0-9]+", sent.path("sensitiveInformationPolicyConfig").path("regexesConfig").get(0)
                .path("pattern").asString());
        assertEquals(0.5, sent.path("contextualGroundingPolicyConfig").path("filtersConfig").get(0)
                .path("threshold").doubleValue());
        assertEquals("team", sent.path("tags").get(0).path("key").asString());
        assertEquals("ml", sent.path("tags").get(0).path("value").asString());

        assertEquals(ARN, resource.getPhysicalId());
        assertEquals(GUARDRAIL_ATTRIBUTES, resource.getAttributes().keySet());
        assertEquals(ARN, resource.getAttributes().get("GuardrailArn"));
        assertEquals(ID, resource.getAttributes().get("GuardrailId"));
        assertEquals("DRAFT", resource.getAttributes().get("Version"));
        assertEquals("READY", resource.getAttributes().get("Status"));
        assertEquals("[]", resource.getAttributes().get("StatusReasons"));
        assertEquals("[]", resource.getAttributes().get("FailureRecommendations"));
        assertEquals(CREATED.toString(), resource.getAttributes().get("CreatedAt"));
        assertEquals(UPDATED.toString(), resource.getAttributes().get("UpdatedAt"));
        assertEquals(Set.of("FailureRecommendations", "StatusReasons"),
                provisioner.jsonAttributes().get(GUARDRAIL));
        assertTrue(provisioner.resourceTypes().containsAll(Set.of(GUARDRAIL, GUARDRAIL_VERSION)));
    }

    @Test
    void updateAppliesTheTemplateInPlaceAndDrivesTagsToTheTemplate() throws Exception {
        ArgumentCaptor<JsonNode> request = ArgumentCaptor.forClass(JsonNode.class);
        when(bedrock.updateGuardrail(eq(ARN), request.capture(), eq(REGION))).thenReturn(guardrail("DRAFT"));
        when(bedrock.listTags(ARN, REGION)).thenReturn(Map.of("team", "old", "stale", "x"));
        StackResource resource = resource(GUARDRAIL, "Guard");
        resource.setPhysicalId(ARN);

        provisioner.provision(resource, guardrailProperties(), updateContext(ARN, PRIOR_GUARDRAIL_PROPERTIES));

        assertEquals("guard", request.getValue().path("name").asString());
        assertFalse(request.getValue().has("tags"), "UpdateGuardrail takes no tags");
        verify(bedrock).untagResource(ARN, List.of("stale"), REGION);
        verify(bedrock).tagResource(ARN, Map.of("team", "ml"), REGION);
        verify(bedrock, never()).createGuardrail(any(), anyString());
        assertEquals(ARN, resource.getPhysicalId());
        assertEquals(GUARDRAIL_ATTRIBUTES, resource.getAttributes().keySet());
    }

    @Test
    void updateWithoutTagsRemovesEveryTagAndTagsNothing() throws Exception {
        ObjectNode properties = (ObjectNode) mapper.readTree(PRIOR_GUARDRAIL_PROPERTIES);
        when(bedrock.updateGuardrail(eq(ARN), any(), eq(REGION))).thenReturn(guardrail("DRAFT"));
        when(bedrock.listTags(ARN, REGION)).thenReturn(Map.of("team", "ml"));
        StackResource resource = resource(GUARDRAIL, "Guard");
        resource.setPhysicalId(ARN);

        provisioner.provision(resource, properties, updateContext(ARN, PRIOR_GUARDRAIL_PROPERTIES));

        verify(bedrock).untagResource(ARN, List.of("team"), REGION);
        verify(bedrock, never()).tagResource(anyString(), any(), anyString());
    }

    @Test
    void updateOfADispatcherStubCreatesTheGuardrail() throws Exception {
        when(bedrock.createGuardrail(any(), eq(REGION))).thenReturn(guardrail("DRAFT"));
        StackResource resource = resource(GUARDRAIL, "Guard");
        String stubId = "Guard-01234567";
        resource.setPhysicalId(stubId);
        resource.getAttributes().put("Arn", "arn:aws:stub:::Guard");

        provisioner.provision(resource, guardrailProperties(), updateContext(stubId, PRIOR_GUARDRAIL_PROPERTIES));

        verify(bedrock, never()).updateGuardrail(anyString(), any(), anyString());
        assertEquals(ARN, resource.getPhysicalId());
    }

    @Test
    void malformedTagsFailBeforeBedrockIsCalled() throws Exception {
        ObjectNode properties = guardrailProperties();
        properties.set("Tags", mapper.readTree("[{\"Key\":\"bad?key\",\"Value\":\"ml\"}]"));

        AwsException error = assertThrows(AwsException.class,
                () -> provisioner.provision(resource(GUARDRAIL, "Guard"), properties, createContext()));

        assertEquals("ValidationError", error.getErrorCode());
        verifyNoInteractions(bedrock);
    }

    @Test
    void versionCreatePublishesTheIdPipeVersionRefAndItsAttributes() throws Exception {
        when(bedrock.createGuardrailVersion(ARN, "first", REGION)).thenReturn(guardrail("1"));
        StackResource resource = resource(GUARDRAIL_VERSION, "Version");
        ObjectNode properties = mapper.createObjectNode().put("GuardrailIdentifier", ARN).put("Description", "first");

        provisioner.provision(resource, properties, createContext());

        assertEquals(ID + "|1", resource.getPhysicalId());
        assertEquals(VERSION_ATTRIBUTES, resource.getAttributes().keySet());
        assertEquals(ARN, resource.getAttributes().get("GuardrailArn"));
        assertEquals(ID, resource.getAttributes().get("GuardrailId"));
        assertEquals("1", resource.getAttributes().get("Version"));
    }

    @Test
    void versionRequiresGuardrailIdentifier() {
        AwsException error = assertThrows(AwsException.class, () -> provisioner.provision(
                resource(GUARDRAIL_VERSION, "Version"), mapper.createObjectNode(), createContext()));

        assertEquals("ValidationError", error.getErrorCode());
        verifyNoInteractions(bedrock);
    }

    @Test
    void versionDescriptionChangePublishesANewVersion() throws Exception {
        when(bedrock.createGuardrailVersion(ARN, "second", REGION)).thenReturn(guardrail("2"));
        StackResource resource = resource(GUARDRAIL_VERSION, "Version");
        resource.setPhysicalId(ID + "|1");
        ObjectNode properties = mapper.createObjectNode().put("GuardrailIdentifier", ARN).put("Description", "second");

        provisioner.provision(resource, properties, updateContext(ID + "|1",
                "{\"GuardrailIdentifier\":\"" + ARN + "\",\"Description\":\"first\"}"));

        assertEquals(ID + "|2", resource.getPhysicalId());
        assertEquals("2", resource.getAttributes().get("Version"));
    }

    @Test
    void unchangedVersionKeepsThePublishedVersion() throws Exception {
        when(bedrock.getGuardrail(ID, "1", REGION)).thenReturn(guardrail("1"));
        StackResource resource = resource(GUARDRAIL_VERSION, "Version");
        resource.setPhysicalId(ID + "|1");
        ObjectNode properties = mapper.createObjectNode().put("GuardrailIdentifier", ARN).put("Description", "first");

        provisioner.provision(resource, properties, updateContext(ID + "|1",
                "{\"GuardrailIdentifier\":\"" + ARN + "\",\"Description\":\"first\"}"));

        verify(bedrock, never()).createGuardrailVersion(anyString(), any(), anyString());
        assertEquals(ID + "|1", resource.getPhysicalId());
    }

    @Test
    void deleteRemovesTheWholeGuardrailAndToleratesOneAlreadyGone() {
        provisioner.delete(GUARDRAIL, ARN, REGION);
        verify(bedrock).deleteGuardrail(ARN, null, REGION);

        doThrow(new AwsException("ResourceNotFoundException", "gone", 404))
                .when(bedrock).deleteGuardrail("other", null, REGION);
        provisioner.delete(GUARDRAIL, "other", REGION);
    }

    @Test
    void deleteRemovesOneVersionAndPropagatesARealFailure() {
        provisioner.delete(GUARDRAIL_VERSION, ID + "|1", REGION);
        verify(bedrock).deleteGuardrail(ID, "1", REGION);

        doThrow(new AwsException("ResourceNotFoundException", "gone", 404))
                .when(bedrock).deleteGuardrail(ID, "2", REGION);
        provisioner.delete(GUARDRAIL_VERSION, ID + "|2", REGION);

        doThrow(new AwsException("ValidationException", "enforced", 400))
                .when(bedrock).deleteGuardrail(ID, "3", REGION);
        AwsException error = assertThrows(AwsException.class,
                () -> provisioner.delete(GUARDRAIL_VERSION, ID + "|3", REGION));
        assertEquals("ValidationException", error.getErrorCode());
    }

    @Test
    void enforcedGuardrailDeleteFailurePropagates() {
        doThrow(new AwsException("ValidationException", "enforced", 400))
                .when(bedrock).deleteGuardrail(ARN, null, REGION);

        AwsException error = assertThrows(AwsException.class, () -> provisioner.delete(GUARDRAIL, ARN, REGION));

        assertEquals("ValidationException", error.getErrorCode());
    }

    @Test
    void numberAndBooleanTextIsSentTypedAsTheSchemaDeclares() throws Exception {
        ArgumentCaptor<JsonNode> request = ArgumentCaptor.forClass(JsonNode.class);
        when(bedrock.createGuardrail(request.capture(), eq(REGION))).thenReturn(guardrail("DRAFT"));
        ObjectNode properties = guardrailProperties();
        properties.set("ContextualGroundingPolicyConfig", mapper.readTree("""
                {"FiltersConfig": [{"Type": "GROUNDING", "Threshold": " 0.75 ", "Enabled": "TRUE"}]}"""));
        properties.set("ContentPolicyConfig", mapper.readTree("""
                {"FiltersConfig": [{"Type": "HATE", "InputStrength": "HIGH", "OutputStrength": "LOW",
                                    "InputEnabled": "false", "OutputEnabled": true}]}"""));

        provisioner.provision(resource(GUARDRAIL, "Guard"), properties, createContext());

        JsonNode grounding = request.getValue().path("contextualGroundingPolicyConfig").path("filtersConfig").get(0);
        assertTrue(grounding.path("threshold").isNumber(), "Threshold must be sent as a number");
        assertEquals(0.75, grounding.path("threshold").doubleValue());
        assertTrue(grounding.path("enabled").isBoolean(), "Enabled must be sent as a boolean");
        assertTrue(grounding.path("enabled").booleanValue());
        JsonNode filter = request.getValue().path("contentPolicyConfig").path("filtersConfig").get(0);
        assertTrue(filter.path("inputEnabled").isBoolean());
        assertFalse(filter.path("inputEnabled").booleanValue());
        assertTrue(filter.path("outputEnabled").booleanValue());
    }

    @Test
    void textThatIsNotANumberFailsModelValidationBeforeBedrockIsCalled() throws Exception {
        ObjectNode properties = guardrailProperties();
        properties.set("ContextualGroundingPolicyConfig", mapper.readTree("""
                {"FiltersConfig": [{"Type": "GROUNDING", "Threshold": "abc"}]}"""));
        // A failed conversion lists every converted scalar too, so leave none other in the template.
        properties.remove("ContentPolicyConfig");
        properties.remove("AutomatedReasoningPolicyConfig");

        AwsException error = assertThrows(AwsException.class,
                () -> provisioner.provision(resource(GUARDRAIL, "Guard"), properties, createContext()));

        assertEquals("Model validation failed (#/ContextualGroundingPolicyConfig/FiltersConfig/0/Threshold: "
                + "expected type: Number, found: String)", error.getMessage());
        verify(bedrock, never()).createGuardrail(any(), anyString());
    }

    @Test
    void textThatIsNotABooleanFailsModelValidationBeforeBedrockIsCalled() throws Exception {
        ObjectNode properties = guardrailProperties();
        properties.set("ContextualGroundingPolicyConfig", mapper.readTree("""
                {"FiltersConfig": [{"Type": "GROUNDING", "Threshold": 0.5, "Enabled": "yes"}]}"""));

        AwsException error = assertThrows(AwsException.class,
                () -> provisioner.provision(resource(GUARDRAIL, "Guard"), properties, createContext()));

        assertEquals("Model validation failed (#/ContextualGroundingPolicyConfig/FiltersConfig/0/Enabled: "
                + "expected type: Boolean, found: String)", error.getMessage());
        verify(bedrock, never()).createGuardrail(any(), anyString());
    }

    @Test
    void versionDeleteOfAStubIdCallsNothing() {
        provisioner.delete(GUARDRAIL_VERSION, "Version-01234567", REGION);

        verifyNoInteractions(bedrock);
    }
}
