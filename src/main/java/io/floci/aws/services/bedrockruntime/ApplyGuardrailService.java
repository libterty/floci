package io.floci.aws.services.bedrockruntime;

import io.floci.aws.core.common.AwsArnUtils;
import io.floci.aws.core.common.AwsException;
import io.floci.aws.core.common.SmithyValidationErrors;
import io.floci.aws.services.bedrock.BedrockService;
import io.floci.aws.services.bedrock.model.Guardrail;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Answers {@code ApplyGuardrail} against the guardrails the Bedrock control plane stores. Only custom words and
 * regexes are evaluated; see {@code docs/services/bedrock-runtime.md}.
 */
@ApplicationScoped
public class ApplyGuardrailService {

    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final String VALIDATION = "ValidationException";
    private static final String MISSING = "The guardrail identifier or version provided in the request does not exist.";
    private static final String OTHER_REGION = "Guardrail was enabled but input is in incorrect format.";
    private static final Pattern VERSION = Pattern.compile("[1-9][0-9]*|DRAFT|ENFORCED");
    private static final String VERSION_PATTERN = "(([1-9][0-9]{0,7})|(DRAFT)|(ENFORCED))";
    private static final Set<String> SOURCES = Set.of("INPUT", "OUTPUT");
    private static final Set<String> SCOPES = Set.of("INTERVENTIONS", "FULL");
    private static final Set<String> NOT_GUARDED = Set.of("grounding_source", "query");
    private static final int CHARACTERS_PER_UNIT = 1000;

    private final BedrockService bedrockService;

    @Inject
    public ApplyGuardrailService(BedrockService bedrockService) {
        this.bedrockService = bedrockService;
    }

    /** Answers {@code request}, an {@code ApplyGuardrail} body, with the {@code ApplyGuardrail} response body. */
    public ObjectNode apply(String region, String identifier, String version, JsonNode request) {
        long started = System.nanoTime();
        validate(version, request);
        Guardrail guardrail = guardrail(region, identifier, version);
        String source = request.path("source").stringValue();
        boolean full = "FULL".equals(request.path("outputScope").stringValue(null));

        ObjectNode assessment = JSON.objectNode();
        List<String> guarded = new ArrayList<>();
        int total = 0;
        boolean blocked = false;
        List<String> masked = new ArrayList<>();
        boolean anonymized = false;
        for (JsonNode block : request.path("content")) {
            String text = block.path("text").path("text").stringValue(null);
            if (text == null) {
                continue;
            }
            total += text.length();
            if (!guardedBlock(block.path("text").path("qualifiers"))) {
                continue;
            }
            guarded.add(text);
            GuardrailTextMatcher matcher = new GuardrailTextMatcher(source, full);
            matcher.matchWords(policy(guardrail.getWordPolicy(), "words"), text);
            matcher.matchRegexes(policy(guardrail.getSensitiveInformationPolicy(), "regexes"), text);
            matcher.report(assessment);
            blocked |= matcher.blocked();
            anonymized |= matcher.anonymized();
            masked.add(matcher.masked(text));
        }

        ObjectNode usage = usage(guardrail, guarded);
        ObjectNode coverage = JSON.objectNode();
        int guardedCharacters = guarded.stream().mapToInt(String::length).sum();
        coverage.putObject("textCharacters").put("guarded", guardedCharacters).put("total", total);

        ObjectNode response = JSON.objectNode();
        response.set("usage", usage);
        response.put("action", blocked || anonymized ? "GUARDRAIL_INTERVENED" : "NONE");
        ArrayNode outputs = JSON.arrayNode();
        if (blocked) {
            response.put("actionReason", "Guardrail blocked.");
            outputs.addObject().put("text", "INPUT".equals(source)
                    ? guardrail.getBlockedInputMessaging() : guardrail.getBlockedOutputsMessaging());
        } else if (anonymized) {
            response.put("actionReason", "Guardrail masked.");
            masked.forEach(text -> outputs.addObject().put("text", text));
        }
        response.set("outputs", outputs);
        ObjectNode metrics = assessment.putObject("invocationMetrics")
                .put("guardrailProcessingLatency", (System.nanoTime() - started) / 1_000_000);
        metrics.set("usage", usage.deepCopy());
        metrics.set("guardrailCoverage", coverage.deepCopy());
        ObjectNode details = assessment.putObject("appliedGuardrailDetails")
                .put("guardrailId", guardrail.getGuardrailId()).put("guardrailVersion", version)
                .put("guardrailArn", guardrail.getGuardrailArn());
        details.putArray("guardrailOrigin").add("REQUEST");
        details.put("guardrailOwnership", "SELF");
        response.putArray("assessments").add(assessment);
        response.set("guardrailCoverage", coverage);
        return response;
    }

    private static void validate(String version, JsonNode request) {
        List<String> violations = new ArrayList<>();
        if (!VERSION.matcher(version).matches()) {
            violations.add("Value '" + version + "' at 'guardrailVersion' failed to satisfy constraint: "
                    + "Member must satisfy regular expression pattern: " + VERSION_PATTERN);
        }
        enumMember(request, "source", SOURCES, true, violations);
        if (!request.path("content").isArray()) {
            violations.add(SmithyValidationErrors.notNull("content"));
        }
        enumMember(request, "outputScope", SCOPES, false, violations);
        if (!violations.isEmpty()) {
            throw SmithyValidationErrors.exception(VALIDATION, violations);
        }
    }

    private static void enumMember(JsonNode request, String member, Set<String> values, boolean required,
            List<String> violations) {
        String value = request.path(member).stringValue(null);
        if (value == null) {
            if (required) {
                violations.add(SmithyValidationErrors.notNull(member));
            }
        } else if (!values.contains(value)) {
            violations.add("Value '" + value + "' at '" + member + "' failed to satisfy constraint: "
                    + "Member must satisfy enum value set: " + values.stream().sorted().toList());
        }
    }

    private Guardrail guardrail(String region, String identifier, String version) {
        if (AwsArnUtils.looksLikeArn(identifier)) {
            AwsArnUtils.Arn arn = AwsArnUtils.parseOrThrow(identifier, () -> new AwsException(VALIDATION, MISSING, 400));
            if (!region.equals(arn.region())) {
                throw new AwsException(VALIDATION, OTHER_REGION, 400);
            }
        }
        if ("ENFORCED".equals(version)) {
            throw new AwsException(VALIDATION, MISSING, 400);
        }
        try {
            return bedrockService.getGuardrail(identifier, version, region);
        } catch (AwsException e) {
            if ("ResourceNotFoundException".equals(e.getErrorCode())) {
                throw new AwsException(VALIDATION, MISSING, 400);
            }
            throw e;
        }
    }

    /** A block with no qualifier, or qualified {@code guard_content}, is guarded; grounding sources and queries are not. */
    private static boolean guardedBlock(JsonNode qualifiers) {
        if (!qualifiers.isArray() || qualifiers.isEmpty()) {
            return true;
        }
        for (JsonNode qualifier : qualifiers) {
            if (!NOT_GUARDED.contains(qualifier.stringValue(""))) {
                return true;
            }
        }
        return false;
    }

    private static JsonNode policy(JsonNode policy, String member) {
        return policy == null ? JSON.arrayNode() : policy.path(member);
    }

    /** One unit per started 1,000 guarded characters, for each policy the guardrail configures. */
    private static ObjectNode usage(Guardrail guardrail, List<String> guarded) {
        int units = guarded.stream().mapToInt(text -> (text.length() + CHARACTERS_PER_UNIT - 1) / CHARACTERS_PER_UNIT)
                .sum();
        JsonNode words = guardrail.getWordPolicy();
        JsonNode sensitive = guardrail.getSensitiveInformationPolicy();
        return JSON.objectNode()
                .put("topicPolicyUnits", configured(guardrail.getTopicPolicy(), "topics") ? units : 0)
                .put("contentPolicyUnits", configured(guardrail.getContentPolicy(), "filters") ? units : 0)
                .put("wordPolicyUnits",
                        configured(words, "words") || configured(words, "managedWordLists") ? units : 0)
                .put("sensitiveInformationPolicyUnits", configured(sensitive, "piiEntities") ? units : 0)
                .put("sensitiveInformationPolicyFreeUnits", configured(sensitive, "regexes") ? units : 0)
                .put("contextualGroundingPolicyUnits", 0);
    }

    private static boolean configured(JsonNode policy, String member) {
        return policy != null && policy.path(member).isArray() && !policy.path(member).isEmpty();
    }
}
