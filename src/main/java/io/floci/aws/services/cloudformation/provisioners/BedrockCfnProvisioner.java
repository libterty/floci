package io.floci.aws.services.cloudformation.provisioners;

import io.floci.aws.core.common.AwsException;
import io.floci.aws.core.common.JacksonConfig;
import io.floci.aws.services.bedrock.BedrockService;
import io.floci.aws.services.bedrock.BedrockTagValidator;
import io.floci.aws.services.bedrock.model.ApplicationInferenceProfile;
import io.floci.aws.services.bedrock.model.Guardrail;
import io.floci.aws.services.cloudformation.model.StackResource;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Provisions application inference profiles, guardrails and guardrail versions through the Bedrock
 * control plane.
 *
 * <p>A guardrail's {@code Ref} is its ARN, the schema's primary identifier, and every property updates
 * in place: {@code UpdateGuardrail} replaces the whole configuration, and the tags are driven to the
 * template's set. A guardrail version's {@code Ref} is {@code <guardrail id>|<version>}, its schema's
 * primary identifier; both of its properties are create-only, so a change publishes a new version and
 * the replaced one is deleted once the update commits.
 */
@ApplicationScoped
public class BedrockCfnProvisioner implements CfnResourceProvisioner {

    private static final Logger LOG = Logger.getLogger(BedrockCfnProvisioner.class);
    private static final String TYPE = "AWS::Bedrock::ApplicationInferenceProfile";
    private static final String GUARDRAIL = "AWS::Bedrock::Guardrail";
    private static final String GUARDRAIL_VERSION = "AWS::Bedrock::GuardrailVersion";
    private static final String VERSION_ID_SEPARATOR = "|";
    private static final String EMPTY_LIST = "[]";
    /** The CloudFormation names that differ from the API's beyond the case of the first letter. */
    private static final CfnApiShapeConverter.Rules GUARDRAIL_API_SHAPE = new CfnApiShapeConverter.Rules(
            Map.of("KmsKeyArn", "kmsKeyId",
                    "ContentFiltersTierConfig", "tierConfig",
                    "TopicsTierConfig", "tierConfig",
                    "GuardrailProfileArn", "guardrailProfileIdentifier"),
            Set.of(), Set.of(), true);
    private static final String NOT_FOUND = "ResourceNotFoundException";
    private static final String PRIOR_TAGS = "__FlociBedrockProfilePriorTags";
    private static final String MANAGED_TAG_KEYS = "__FlociBedrockProfileManagedTagKeys";
    private static final ObjectMapper MAPPER = JacksonConfig.jsonMapper();

    private final BedrockService bedrockService;

    @Inject
    public BedrockCfnProvisioner(BedrockService bedrockService) {
        this.bedrockService = bedrockService;
    }

    @Override
    public Set<String> resourceTypes() {
        return Set.of(TYPE, GUARDRAIL, GUARDRAIL_VERSION);
    }

    @Override
    public Map<String, Set<String>> jsonAttributes() {
        return Map.of(TYPE, Set.of("Models"),
                GUARDRAIL, Set.of("FailureRecommendations", "StatusReasons"));
    }

    @Override
    public void provision(StackResource resource, JsonNode properties, ProvisionContext ctx) {
        switch (resource.getResourceType()) {
            case TYPE -> provisionProfile(resource, properties, ctx);
            case GUARDRAIL -> provisionGuardrail(resource, properties, ctx);
            case GUARDRAIL_VERSION -> provisionGuardrailVersion(resource, properties, ctx);
            default -> throw new AwsException("InternalFailure",
                    "Unsupported Bedrock resource type " + resource.getResourceType(), 500);
        }
    }

    /**
     * Creates the guardrail, or on update applies the template through {@code UpdateGuardrail}, which
     * clears every policy the template no longer declares, and drives the tags to the template's set.
     */
    private void provisionGuardrail(StackResource resource, JsonNode props, ProvisionContext ctx) {
        Map<String, String> attributesBefore = Map.copyOf(resource.getAttributes());
        Map<String, String> tags = tags(props, ctx, GUARDRAIL);
        // Typed as the schema declares, as CloudFormation hands the handler a threshold of "0.5" as 0.5.
        JsonNode converted = CfnApiShapeConverter.convert(CfnPropertyTypes.readValidated(GUARDRAIL, props,
                ctx.engine()), GUARDRAIL_API_SHAPE);
        if (!(converted instanceof ObjectNode request)) {
            throw new AwsException("ValidationError", GUARDRAIL + " Properties must be an object.", 400);
        }
        Guardrail guardrail;
        if (ctx.isUpdate() && !CfnResourceDispatcher.isStub(ctx.priorPhysicalId(), attributesBefore)) {
            request.remove("tags");
            guardrail = bedrockService.updateGuardrail(ctx.priorPhysicalId(), request, ctx.region());
            reconcileGuardrailTags(guardrail.getGuardrailArn(), tags, ctx.region());
        } else {
            guardrail = bedrockService.createGuardrail(request, ctx.region());
        }
        publishGuardrail(resource, guardrail);
        ReplacementCleanup.record(resource, ctx, attributesBefore);
    }

    private void reconcileGuardrailTags(String arn, Map<String, String> desired, String region) {
        List<String> stale = ProvisionContext.staleTagKeys(bedrockService.listTags(arn, region), desired);
        if (!stale.isEmpty()) {
            bedrockService.untagResource(arn, stale, region);
        }
        if (!desired.isEmpty()) {
            bedrockService.tagResource(arn, desired, region);
        }
    }

    private static void publishGuardrail(StackResource resource, Guardrail guardrail) {
        resource.setPhysicalId(guardrail.getGuardrailArn());
        resource.getAttributes().put("GuardrailArn", guardrail.getGuardrailArn());
        resource.getAttributes().put("GuardrailId", guardrail.getGuardrailId());
        resource.getAttributes().put("Version", guardrail.getVersion());
        resource.getAttributes().put("Status", BedrockService.READY);
        resource.getAttributes().put("StatusReasons", EMPTY_LIST);
        resource.getAttributes().put("FailureRecommendations", EMPTY_LIST);
        resource.getAttributes().put("CreatedAt", timestamp(guardrail.getCreatedAt()));
        resource.getAttributes().put("UpdatedAt", timestamp(guardrail.getUpdatedAt()));
    }

    /**
     * Publishes a numbered version of the guardrail. Both properties are create-only, so an update that
     * changes either publishes a new version, and the replaced one is deleted once the update commits.
     */
    private void provisionGuardrailVersion(StackResource resource, JsonNode props, ProvisionContext ctx) {
        Map<String, String> attributesBefore = Map.copyOf(resource.getAttributes());
        String identifier = required(ctx.resolveOptional(props, "GuardrailIdentifier"),
                GUARDRAIL_VERSION, "GuardrailIdentifier");
        String description = ctx.resolveOptional(props, "Description");
        GuardrailVersionId prior = ctx.isUpdate() ? GuardrailVersionId.parse(ctx.priorPhysicalId()) : null;
        Guardrail version;
        if (prior != null && !ctx.changes(GUARDRAIL_VERSION, props).requiresReplacement()) {
            version = bedrockService.getGuardrail(prior.guardrailId(), prior.version(), ctx.region());
        } else {
            version = bedrockService.createGuardrailVersion(identifier, description, ctx.region());
        }
        resource.setPhysicalId(version.getGuardrailId() + VERSION_ID_SEPARATOR + version.getVersion());
        resource.getAttributes().put("GuardrailArn", version.getGuardrailArn());
        resource.getAttributes().put("GuardrailId", version.getGuardrailId());
        resource.getAttributes().put("Version", version.getVersion());
        ReplacementCleanup.record(resource, ctx, attributesBefore);
    }

    private static String timestamp(Instant instant) {
        return instant == null ? "" : instant.toString();
    }

    private void provisionProfile(StackResource resource, JsonNode properties, ProvisionContext ctx) {
        Map<String, String> attributesBefore = Map.copyOf(resource.getAttributes());
        String name = required(ctx.resolveOptional(properties, "InferenceProfileName"), TYPE,
                "InferenceProfileName");
        String description = ctx.resolveOptional(properties, "Description");
        String source = modelSource(properties, ctx);
        Map<String, String> tags = tags(properties, ctx, TYPE);
        Set<String> previouslyManagedTagKeys = managedTagKeys(attributesBefore);

        ApplicationInferenceProfile existing = ctx.isUpdate()
                && !CfnResourceDispatcher.isStub(ctx.priorPhysicalId(), attributesBefore)
                ? bedrockService.getApplicationInferenceProfile(ctx.priorPhysicalId(), ctx.region()) : null;
        if (existing != null && !ctx.changes(TYPE, properties).requiresReplacement()) {
            resource.getAttributes().remove(PRIOR_TAGS);
            Map<String, String> existingTags = existing.getTags() == null ? Map.of() : existing.getTags();
            if (tagStateChanged(existingTags, previouslyManagedTagKeys, tags)) {
                ObjectNode snapshot = MAPPER.createObjectNode();
                snapshot.put("region", ctx.region());
                snapshot.put("managedTagKeys", attributesBefore.get(MANAGED_TAG_KEYS));
                Set<String> touchedKeys = new HashSet<>(previouslyManagedTagKeys);
                touchedKeys.addAll(tags.keySet());
                CfnRollback.putTagSnapshot(snapshot, touchedKeys, existingTags);
                resource.getAttributes().put(PRIOR_TAGS, snapshot.toString());
                CfnRollback.guarded(resource, ctx, false, () -> { }, () -> restoreTags(resource), () -> {
                    reconcileTags(existing.getInferenceProfileArn(), previouslyManagedTagKeys, tags, ctx.region());
                    publish(resource, bedrockService.getApplicationInferenceProfile(
                            existing.getInferenceProfileId(), ctx.region()));
                });
            } else {
                publish(resource, bedrockService.getApplicationInferenceProfile(existing.getInferenceProfileId(),
                        ctx.region()));
            }
        } else {
            ApplicationInferenceProfile created = bedrockService.createApplicationInferenceProfile(name,
                    description, source, tags, ctx.region());
            publish(resource, created);
        }
        recordManagedTagKeys(resource, tags.keySet());
        ReplacementCleanup.record(resource, ctx, attributesBefore);
    }

    private static String modelSource(JsonNode properties, ProvisionContext ctx) {
        JsonNode source = properties == null ? null : properties.get("ModelSource");
        String copyFrom = source == null ? null : ctx.engine().resolve(source.path("CopyFrom"));
        return required(copyFrom, TYPE, "ModelSource.CopyFrom");
    }

    private static Map<String, String> tags(JsonNode properties, ProvisionContext ctx, String type) {
        if (properties == null || !properties.has("Tags")) {
            return Map.of();
        }
        JsonNode resolved = ctx.engine().resolveNode(properties.get("Tags"));
        if (resolved == null || !resolved.isArray()) {
            throw new AwsException("ValidationError", type + " Tags must be an array.", 400);
        }
        BedrockService.validateTagListSize(resolved, "ValidationError", type + " Tags");
        BedrockTagValidator.validate(resolved, "Key", "Value", "ValidationError",
                type + " Tags");
        Map<String, String> tags = new LinkedHashMap<>();
        for (JsonNode tag : resolved) {
            tags.put(tag.path("Key").stringValue(null), tag.path("Value").stringValue(null));
        }
        return tags;
    }

    private static String required(String value, String type, String property) {
        if (value == null || value.isBlank()) {
            throw new AwsException("ValidationError", type + " requires " + property, 400);
        }
        return value;
    }

    private static void publish(StackResource resource, ApplicationInferenceProfile profile) {
        String id = profile.getInferenceProfileId();
        resource.setPhysicalId(id);
        resource.getAttributes().put("InferenceProfileId", id);
        resource.getAttributes().put("InferenceProfileArn", profile.getInferenceProfileArn());
        resource.getAttributes().put("InferenceProfileIdentifier", id);
        resource.getAttributes().put("Status", "ACTIVE");
        resource.getAttributes().put("Type", "APPLICATION");
        resource.getAttributes().put("CreatedAt", profile.getCreatedAt().toString());
        resource.getAttributes().put("UpdatedAt", profile.getUpdatedAt().toString());
        ArrayNode models = MAPPER.createArrayNode();
        for (String modelArn : profile.getModels()) {
            models.addObject().put("ModelArn", modelArn);
        }
        resource.getAttributes().put("Models", models.toString());
    }

    private static boolean tagStateChanged(Map<String, String> current, Set<String> previouslyManaged,
                                           Map<String, String> desired) {
        return !previouslyManaged.equals(desired.keySet()) || previouslyManaged.stream()
                .anyMatch(key -> !Objects.equals(current.get(key), desired.get(key)));
    }

    private void reconcileTags(String arn, Set<String> managedKeys, Map<String, String> desired, String region) {
        CfnRollback.reconcileTags(managedKeys, desired,
                keys -> bedrockService.untagResource(arn, keys, region),
                tags -> bedrockService.tagResource(arn, tags, region));
    }

    private void restoreTags(StackResource resource) {
        JsonNode snapshot = CfnRollback.updateSnapshot(resource, PRIOR_TAGS);
        if (snapshot == null) {
            return;
        }
        String region = CfnRollback.snapshotText(snapshot, "region");
        List<String> managedKeys = CfnRollback.snapshotTagKeys(snapshot);
        Map<String, String> tags = CfnRollback.snapshotTags(snapshot);
        ApplicationInferenceProfile profile = bedrockService.getApplicationInferenceProfile(
                resource.getPhysicalId(), region);
        CfnRollback.reconcileTags(managedKeys, tags,
                keys -> bedrockService.untagResource(profile.getInferenceProfileArn(), keys, region),
                desired -> bedrockService.tagResource(profile.getInferenceProfileArn(), desired, region));
        restoreManagedTagKeys(resource, CfnRollback.snapshotText(snapshot, "managedTagKeys"));
        resource.getAttributes().remove(PRIOR_TAGS);
    }

    private static Set<String> managedTagKeys(Map<String, String> attributes) {
        String raw = attributes.get(MANAGED_TAG_KEYS);
        if (raw == null) {
            return Set.of();
        }
        try {
            JsonNode keys = MAPPER.readTree(raw);
            if (keys == null || !keys.isArray()) {
                throw new IllegalArgumentException("managed tag keys are not an array");
            }
            Set<String> result = new HashSet<>();
            for (JsonNode key : keys) {
                if (!key.isString()) {
                    throw new IllegalArgumentException("managed tag key is not a string");
                }
                result.add(key.stringValue(null));
            }
            return result;
        } catch (JacksonException | IllegalArgumentException e) {
            throw new AwsException("InternalFailure", "Invalid Bedrock profile managed-tag metadata: "
                    + e.getMessage(), 500);
        }
    }

    private static void recordManagedTagKeys(StackResource resource, Set<String> keys) {
        if (keys.isEmpty()) {
            resource.getAttributes().remove(MANAGED_TAG_KEYS);
            return;
        }
        try {
            resource.getAttributes().put(MANAGED_TAG_KEYS, MAPPER.writeValueAsString(new TreeSet<>(keys)));
        } catch (JacksonException e) {
            throw new AwsException("InternalFailure", "Failed to store Bedrock profile managed-tag metadata: "
                    + e.getMessage(), 500);
        }
    }

    private static void restoreManagedTagKeys(StackResource resource, String keys) {
        if (keys == null) {
            resource.getAttributes().remove(MANAGED_TAG_KEYS);
        } else {
            resource.getAttributes().put(MANAGED_TAG_KEYS, keys);
        }
    }

    @Override
    public boolean rollbackUpdate(StackResource resource) {
        if (ReplacementCleanup.rollback(resource, this::delete)) {
            resource.getAttributes().remove(PRIOR_TAGS);
            return true;
        }
        if (GUARDRAIL.equals(resource.getResourceType())) {
            // Its rollback policy is replay: the stack provisions it again from the previous template.
            return false;
        }
        restoreTags(resource);
        return true;
    }

    @Override
    public boolean hasReplacementUpdate(StackResource resource) {
        return ReplacementCleanup.hasReplacement(resource);
    }

    @Override
    public void mergeFailedUpdateResourceTracking(StackResource previous, StackResource attempted) {
        String priorTags = attempted.getAttributes().get(PRIOR_TAGS);
        if (priorTags != null) {
            previous.getAttributes().put(PRIOR_TAGS, priorTags);
        }
    }

    @Override
    public String updateCleanupPhysicalId(StackResource resource) {
        return ReplacementCleanup.cleanupPhysicalId(resource);
    }

    @Override
    public UpdateCleanupResult completeUpdate(StackResource resource) {
        resource.getAttributes().remove(PRIOR_TAGS);
        return ReplacementCleanup.complete(resource, this::delete);
    }

    @Override
    public void clearUpdate(StackResource resource) {
        resource.getAttributes().remove(PRIOR_TAGS);
        ReplacementCleanup.clear(resource);
    }

    @Override
    public void delete(String resourceType, String physicalId, String region) {
        if (physicalId == null || physicalId.isBlank()) {
            return;
        }
        switch (resourceType) {
            case GUARDRAIL -> CfnDeletes.safeDelete("Bedrock guardrail", physicalId,
                    () -> bedrockService.deleteGuardrail(physicalId, null, region), NOT_FOUND);
            case GUARDRAIL_VERSION -> {
                GuardrailVersionId id = GuardrailVersionId.parse(physicalId);
                if (id == null) {
                    // A dispatcher stub from before this type was provisioned names no version.
                    LOG.infov("Bedrock guardrail version {0} names no version; nothing to delete", physicalId);
                    return;
                }
                CfnDeletes.safeDelete("Bedrock guardrail version", physicalId,
                        () -> bedrockService.deleteGuardrail(id.guardrailId(), id.version(), region), NOT_FOUND);
            }
            default -> CfnDeletes.safeDelete("Bedrock application inference profile", physicalId,
                    () -> bedrockService.deleteApplicationInferenceProfile(physicalId, region), NOT_FOUND);
        }
    }

    /** A guardrail version's physical id, {@code <guardrail id>|<version>}. */
    private record GuardrailVersionId(String guardrailId, String version) {

        /** The parts of {@code physicalId}, or null when it is not a guardrail version's id. */
        static GuardrailVersionId parse(String physicalId) {
            int separator = physicalId.indexOf(VERSION_ID_SEPARATOR);
            if (separator <= 0 || separator == physicalId.length() - 1) {
                return null;
            }
            return new GuardrailVersionId(physicalId.substring(0, separator), physicalId.substring(separator + 1));
        }
    }
}
