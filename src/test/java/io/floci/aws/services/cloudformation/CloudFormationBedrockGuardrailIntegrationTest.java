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
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
    private static final String PROFILE_ID = "us.guardrail.v1:0";
    /** The schema's pattern requires an ARN here; the partition in it is input, not asserted. */
    private static final String PROFILE_ARN =
            "arn:aws:bedrock:us-east-1:" + ACCOUNT + ":guardrail-profile/" + PROFILE_ID;

    @Inject
    CloudFormationService cloudFormationService;

    @Inject
    CfnResourceDispatcher dispatcher;

    @Inject
    BedrockService bedrockService;

    private static String template(String name, String description, String wordPolicy, String tagValue,
                                   String versionDescription, String extraResources) {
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
                    },
                    "CrossRegionConfig": {"GuardrailProfileArn": "%s"}%s,
                    "Tags": [{"Key": "team", "Value": "%s"}]
                  }
                },
                "Version": {
                  "Type": "AWS::Bedrock::GuardrailVersion",
                  "Properties": {
                    "GuardrailIdentifier": {"Ref": "Guard"},
                    "Description": "%s"
                  }
                }%s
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
            """.formatted(name, description, PROFILE_ARN, wordPolicy, tagValue, versionDescription, extraResources);
    }

    private static String template(String description, String wordPolicy, String tagValue,
                                   String versionDescription) {
        return template(NAME, description, wordPolicy, tagValue, versionDescription, "");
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
                GetGuardrailResponse draft = bedrock.getGuardrail(request -> request.guardrailIdentifier(guardrailId));
                String arn = draft.guardrailArn();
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

                assertEquals(NAME, draft.name());
                assertEquals("first", draft.description());
                assertEquals("input blocked", draft.blockedInputMessaging());
                assertEquals("output blocked", draft.blockedOutputsMessaging());
                assertEquals(GuardrailContentFilterType.HATE, draft.contentPolicy().filters().getFirst().type());
                assertEquals("forbidden", draft.wordPolicy().words().getFirst().text());
                assertEquals(Boolean.FALSE, draft.contentPolicy().filters().getFirst().inputEnabled());
                assertEquals(0.75, draft.contextualGroundingPolicy().filters().getFirst().threshold().doubleValue());
                assertEquals(Boolean.TRUE, draft.contextualGroundingPolicy().filters().getFirst().enabled());
                assertNotNull(draft.crossRegionDetails(), "CrossRegionConfig must reach the guardrail");
                assertEquals(PROFILE_ID, draft.crossRegionDetails().guardrailProfileId());
                String profileArn = draft.crossRegionDetails().guardrailProfileArn();
                assertTrue(profileArn.endsWith(":guardrail-profile/" + PROFILE_ID), profileArn);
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
                assertEquals(id + "|2", CfnStackWaits.output(replaced, "VersionRef"));
                assertEquals("2", CfnStackWaits.output(replaced, "VersionNumber"));
                assertEquals("v2", bedrock.getGuardrail(request -> request.guardrailIdentifier(guardrailId)
                        .guardrailVersion("2")).description());
                assertThrows(ResourceNotFoundException.class, () -> bedrock.getGuardrail(request -> request
                        .guardrailIdentifier(guardrailId).guardrailVersion("1")));
            } finally {
                CfnStackWaits.deleteStack(cfn, STACK);
            }
            String deletedId = id;
            assertNotNull(deletedId, "the stack must have been created");
            assertThrows(ResourceNotFoundException.class,
                    () -> bedrock.getGuardrail(request -> request.guardrailIdentifier(deletedId)));
        }
    }

    /**
     * The guardrail's rollback policy is {@code replay}: when a later resource fails the update, the guardrail is
     * provisioned again from the previous template, which puts back its description, its word policy and its tags.
     */
    @Test
    void aFailedUpdateRollsTheGuardrailBackToThePreviousTemplate() {
        String stackName = STACK + "-rollback";
        String name = NAME + "-rollback";
        try (CloudFormationClient cfn = AwsTestClients.create(CloudFormationClient.builder(), ACCOUNT, REGION);
             BedrockClient bedrock = AwsTestClients.create(BedrockClient.builder(), ACCOUNT, REGION)) {
            try {
                Stack created = CfnStackWaits.createStack(cfn, stackName,
                        template(name, "first", WORD_POLICY, "infra", "v1", ""), "CREATE_COMPLETE");
                String id = CfnStackWaits.output(created, "GuardId");

                Stack rolledBack = CfnStackWaits.updateStack(cfn, stackName,
                        template(name, "second", "", "platform", "v1", CfnStackWaits.failingResourceAfter("Guard")),
                        "UPDATE_ROLLBACK_COMPLETE");

                GetGuardrailResponse draft = bedrock.getGuardrail(request -> request.guardrailIdentifier(id));
                assertEquals(draft.guardrailArn(), CfnStackWaits.output(rolledBack, "GuardRef"));
                assertEquals("first", draft.description());
                assertNotNull(draft.wordPolicy(), "the rollback must put the word policy back");
                assertEquals("forbidden", draft.wordPolicy().words().getFirst().text());
                assertEquals(List.of(Tag.builder().key("team").value("infra").build()),
                        tags(bedrock, draft.guardrailArn()));
                assertEquals(id + "|1", CfnStackWaits.output(rolledBack, "VersionRef"));
            } finally {
                CfnStackWaits.deleteStack(cfn, stackName);
            }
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
