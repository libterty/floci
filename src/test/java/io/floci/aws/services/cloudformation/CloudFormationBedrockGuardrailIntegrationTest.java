package io.floci.aws.services.cloudformation;

import io.floci.aws.services.bedrock.BedrockService;
import io.floci.aws.services.bedrock.model.Guardrail;
import io.floci.aws.services.cloudformation.model.StackResource;
import io.floci.aws.services.cloudformation.provisioners.CfnResourceDispatcher;
import io.floci.aws.testing.AwsTestClients;
import io.floci.aws.testing.CfnStackWaits;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrock.BedrockClient;
import software.amazon.awssdk.services.bedrock.model.GetGuardrailResponse;
import software.amazon.awssdk.services.bedrock.model.GuardrailContentFilterType;
import software.amazon.awssdk.services.bedrock.model.ResourceNotFoundException;
import software.amazon.awssdk.services.bedrock.model.Tag;
import software.amazon.awssdk.services.cloudformation.CloudFormationClient;
import software.amazon.awssdk.services.cloudformation.model.Stack;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class CloudFormationBedrockGuardrailIntegrationTest {

    private static final String ACCOUNT = "000000000000";
    private static final Region REGION = Region.US_EAST_1;
    private static final String STACK = "cfn-bedrock-guardrail-it";
    private static final String NAME = "cfn-bedrock-guardrail";
    private static final Set<String> GUARDRAIL_GET_ATT = Set.of("CreatedAt", "FailureRecommendations",
            "GuardrailArn", "GuardrailId", "Status", "StatusReasons", "UpdatedAt", "Version");
    private static final Set<String> VERSION_GET_ATT = Set.of("GuardrailArn", "GuardrailId", "Version");
    private static final String WORD_POLICY = """
            ,"WordPolicyConfig": {"WordsConfig": [{"Text": "forbidden"}]}""";

    @Inject
    CloudFormationService cloudFormationService;

    @Inject
    CfnResourceDispatcher dispatcher;

    @Inject
    BedrockService bedrockService;

    private static String template(String description, String wordPolicy, String tagValue,
                                   String versionDescription) {
        return """
            {
              "Resources": {
                "Guard": {
                  "Type": "AWS::Bedrock::Guardrail",
                  "Properties": {
                    "Name": "%s",
                    "Description": "%s",
                    "BlockedInputMessaging": "input blocked",
                    "BlockedOutputsMessaging": "output blocked",
                    "ContentPolicyConfig": {
                      "FiltersConfig": [{"Type": "HATE", "InputStrength": "HIGH", "OutputStrength": "HIGH",
                                         "InputEnabled": "false"}]
                    },
                    "ContextualGroundingPolicyConfig": {
                      "FiltersConfig": [{"Type": "GROUNDING", "Threshold": "0.75", "Enabled": "true"}]
                    }%s,
                    "Tags": [{"Key": "team", "Value": "%s"}]
                  }
                },
                "Version": {
                  "Type": "AWS::Bedrock::GuardrailVersion",
                  "Properties": {
                    "GuardrailIdentifier": {"Ref": "Guard"},
                    "Description": "%s"
                  }
                }
              },
              "Outputs": {
                "GuardRef": {"Value": {"Ref": "Guard"}},
                "GuardArn": {"Value": {"Fn::GetAtt": ["Guard", "GuardrailArn"]}},
                "GuardId": {"Value": {"Fn::GetAtt": ["Guard", "GuardrailId"]}},
                "GuardVersion": {"Value": {"Fn::GetAtt": ["Guard", "Version"]}},
                "GuardStatus": {"Value": {"Fn::GetAtt": ["Guard", "Status"]}},
                "GuardCreatedAt": {"Value": {"Fn::GetAtt": ["Guard", "CreatedAt"]}},
                "GuardUpdatedAt": {"Value": {"Fn::GetAtt": ["Guard", "UpdatedAt"]}},
                "VersionRef": {"Value": {"Ref": "Version"}},
                "VersionArn": {"Value": {"Fn::GetAtt": ["Version", "GuardrailArn"]}},
                "VersionId": {"Value": {"Fn::GetAtt": ["Version", "GuardrailId"]}},
                "VersionNumber": {"Value": {"Fn::GetAtt": ["Version", "Version"]}}
              }
            }
            """.formatted(NAME, description, wordPolicy, tagValue, versionDescription);
    }

    private StackResource stackResource(String logicalId) {
        return cloudFormationService.describeStackResources(STACK, REGION.id()).stream()
                .filter(item -> logicalId.equals(item.getLogicalId()))
                .findFirst().orElseThrow();
    }

    private static List<Tag> tags(BedrockClient bedrock, String arn) {
        return bedrock.listTagsForResource(request -> request.resourceARN(arn)).tags();
    }

    @Test
    void stackCreatesUpdatesInPlaceReplacesTheVersionAndDeletesTheGuardrail() {
        try (CloudFormationClient cfn = AwsTestClients.create(CloudFormationClient.builder(), ACCOUNT, REGION);
             BedrockClient bedrock = AwsTestClients.create(BedrockClient.builder(), ACCOUNT, REGION)) {
            String id = null;
            try {
                Stack created = CfnStackWaits.createStack(cfn, STACK,
                        template("first", WORD_POLICY, "infra", "v1"), "CREATE_COMPLETE");
                id = CfnStackWaits.output(created, "GuardId");
                String guardrailId = id;
                String arn = "arn:aws:bedrock:us-east-1:" + ACCOUNT + ":guardrail/" + id;
                assertEquals(arn, CfnStackWaits.output(created, "GuardRef"));
                assertEquals(arn, CfnStackWaits.output(created, "GuardArn"));
                assertEquals("DRAFT", CfnStackWaits.output(created, "GuardVersion"));
                assertEquals("READY", CfnStackWaits.output(created, "GuardStatus"));
                assertEquals(id + "|1", CfnStackWaits.output(created, "VersionRef"));
                assertEquals(arn, CfnStackWaits.output(created, "VersionArn"));
                assertEquals(id, CfnStackWaits.output(created, "VersionId"));
                assertEquals("1", CfnStackWaits.output(created, "VersionNumber"));

                StackResource guard = stackResource("Guard");
                assertEquals(GUARDRAIL_GET_ATT, guard.getAttributes().keySet());
                assertEquals(VERSION_GET_ATT, stackResource("Version").getAttributes().keySet());
                for (String listAttribute : List.of("StatusReasons", "FailureRecommendations")) {
                    JsonNode value = dispatcher.attributeValue(guard.getResourceType(), listAttribute,
                            guard.getAttributes().get(listAttribute));
                    assertTrue(value.isArray() && value.isEmpty(), listAttribute + " must be an empty array");
                }

                GetGuardrailResponse draft = bedrock.getGuardrail(request -> request.guardrailIdentifier(arn));
                assertEquals(NAME, draft.name());
                assertEquals("first", draft.description());
                assertEquals("input blocked", draft.blockedInputMessaging());
                assertEquals("output blocked", draft.blockedOutputsMessaging());
                assertEquals(GuardrailContentFilterType.HATE, draft.contentPolicy().filters().getFirst().type());
                assertEquals("forbidden", draft.wordPolicy().words().getFirst().text());
                assertEquals(Boolean.FALSE, draft.contentPolicy().filters().getFirst().inputEnabled());
                assertEquals(0.75, draft.contextualGroundingPolicy().filters().getFirst().threshold().doubleValue());
                assertEquals(Boolean.TRUE, draft.contextualGroundingPolicy().filters().getFirst().enabled());
                Guardrail stored = bedrockService.getGuardrail(arn, null, REGION.id());
                JsonNode grounding = stored.getContextualGroundingPolicy().path("filters").get(0);
                assertTrue(grounding.path("threshold").isNumber(), "the string Threshold must be stored as a number");
                assertTrue(grounding.path("enabled").isBoolean(), "the string Enabled must be stored as a boolean");
                assertTrue(stored.getContentPolicy().path("filters").get(0).path("inputEnabled").isBoolean(),
                        "the string InputEnabled must be stored as a boolean");
                assertEquals(draft.createdAt(), Instant.parse(CfnStackWaits.output(created, "GuardCreatedAt")));
                assertEquals(draft.updatedAt(), Instant.parse(CfnStackWaits.output(created, "GuardUpdatedAt")));
                assertEquals(List.of(Tag.builder().key("team").value("infra").build()), tags(bedrock, arn));
                assertEquals("v1", bedrock.getGuardrail(request -> request.guardrailIdentifier(guardrailId)
                        .guardrailVersion("1")).description());

                Stack updated = CfnStackWaits.updateStack(cfn, STACK,
                        template("second", "", "platform", "v1"), "UPDATE_COMPLETE");
                assertEquals(arn, CfnStackWaits.output(updated, "GuardRef"));
                assertEquals(id + "|1", CfnStackWaits.output(updated, "VersionRef"));
                GetGuardrailResponse updatedDraft = bedrock.getGuardrail(request -> request.guardrailIdentifier(arn));
                assertEquals("second", updatedDraft.description());
                assertNull(updatedDraft.wordPolicy(), "a word policy the template drops must be cleared");
                assertEquals(List.of(Tag.builder().key("team").value("platform").build()), tags(bedrock, arn));

                Stack replaced = CfnStackWaits.updateStack(cfn, STACK,
                        template("second", "", "platform", "v2"), "UPDATE_COMPLETE");
                String versionRef = CfnStackWaits.output(replaced, "VersionRef");
                assertNotEquals(id + "|1", versionRef);
                assertEquals(id + "|2", versionRef);
                assertEquals("2", CfnStackWaits.output(replaced, "VersionNumber"));
                assertEquals("v2", bedrock.getGuardrail(request -> request.guardrailIdentifier(guardrailId)
                        .guardrailVersion("2")).description());
                assertThrows(ResourceNotFoundException.class, () -> bedrock.getGuardrail(request -> request
                        .guardrailIdentifier(guardrailId).guardrailVersion("1")));
            } finally {
                CfnStackWaits.deleteStack(cfn, STACK);
            }
            String deletedId = id;
            assertTrue(deletedId != null, "the stack must have been created");
            assertThrows(ResourceNotFoundException.class,
                    () -> bedrock.getGuardrail(request -> request.guardrailIdentifier(deletedId)));
        }
    }

    @Test
    void missingBlockedMessagingRollsBackWithoutCreatingAGuardrail() {
        String stackName = STACK + "-invalid";
        String name = NAME + "-invalid";
        String template = """
                {"Resources":{"Guard":{"Type":"AWS::Bedrock::Guardrail",
                "Properties":{"Name":"%s","BlockedInputMessaging":"in"}}}}
                """.formatted(name);
        try (CloudFormationClient cfn = AwsTestClients.create(CloudFormationClient.builder(), ACCOUNT, REGION);
             BedrockClient bedrock = AwsTestClients.create(BedrockClient.builder(), ACCOUNT, REGION)) {
            try {
                CfnStackWaits.createStack(cfn, stackName, template, "ROLLBACK_COMPLETE");
                assertTrue(bedrock.listGuardrails(request -> { }).guardrails().stream()
                        .noneMatch(guardrail -> name.equals(guardrail.name())));
            } finally {
                CfnStackWaits.deleteStack(cfn, stackName);
            }
        }
    }
}
