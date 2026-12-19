package io.floci.aws.services.bedrockruntime;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Finds a guardrail's custom words and regexes in one text block, for one source (INPUT or OUTPUT). */
final class GuardrailTextMatcher {

    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final String WORD_EDGE = "[\\p{L}\\p{N}_]";

    private final String prefix;
    private final boolean full;
    private final ArrayNode customWords = JSON.arrayNode();
    private final ArrayNode regexes = JSON.arrayNode();
    private final List<Mask> masks = new ArrayList<>();
    private boolean blocked;

    private record Mask(int start, int end, String name) {
    }

    /** {@code source} is INPUT or OUTPUT; {@code full} also reports what was not found. */
    GuardrailTextMatcher(String source, boolean full) {
        this.prefix = "INPUT".equals(source) ? "input" : "output";
        this.full = full;
    }

    /** Matches {@code text} against {@code words}, a stored word policy's {@code words}. */
    void matchWords(JsonNode words, String text) {
        for (JsonNode word : words) {
            String configured = word.path("text").stringValue(null);
            if (configured == null || !word.path(prefix + "Enabled").asBoolean(true)) {
                continue;
            }
            String action = "NONE".equals(word.path(prefix + "Action").stringValue("BLOCK")) ? "NONE" : "BLOCKED";
            Pattern pattern = Pattern.compile("(?<!" + WORD_EDGE + ")" + Pattern.quote(configured)
                    + "(?!" + WORD_EDGE + ")", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            Matcher matcher = pattern.matcher(text);
            boolean found = false;
            while (matcher.find()) {
                found = true;
                blocked |= "BLOCKED".equals(action);
                customWords.addObject().put("match", matcher.group()).put("action", action).put("detected", true);
            }
            if (!found && full) {
                customWords.addObject().put("match", configured).put("action", "NONE").put("detected", false);
            }
        }
    }

    /** Matches {@code text} against {@code regexes}, a stored sensitive information policy's {@code regexes}. */
    void matchRegexes(JsonNode configured, String text) {
        for (JsonNode regex : configured) {
            String name = regex.path("name").stringValue(null);
            String source = regex.path("pattern").stringValue(null);
            if (name == null || source == null || !regex.path(prefix + "Enabled").asBoolean(true)) {
                continue;
            }
            Pattern pattern;
            try {
                pattern = Pattern.compile(source);
            } catch (PatternSyntaxException expected) {
                // CreateGuardrail refuses a malformed pattern, so a stored one never fails here.
                continue;
            }
            String action = switch (regex.path(prefix + "Action").stringValue(regex.path("action").stringValue("BLOCK"))) {
                case "ANONYMIZE" -> "ANONYMIZED";
                case "NONE" -> "NONE";
                default -> "BLOCKED";
            };
            Matcher matcher = pattern.matcher(text);
            boolean found = false;
            while (matcher.find()) {
                if (matcher.end() == matcher.start()) {
                    continue;
                }
                found = true;
                blocked |= "BLOCKED".equals(action);
                if ("ANONYMIZED".equals(action)) {
                    masks.add(new Mask(matcher.start(), matcher.end(), name));
                }
                regexes.addObject().put("name", name).put("match", matcher.group()).put("regex", source)
                        .put("action", action).put("detected", true);
            }
            if (!found && full) {
                regexes.addObject().put("name", name).put("regex", source).put("action", "NONE").put("detected", false);
            }
        }
    }

    boolean blocked() {
        return blocked;
    }

    boolean anonymized() {
        return !masks.isEmpty();
    }

    /** {@code text} with each anonymized match replaced by its regex's name; overlapping ones by the earliest. */
    String masked(String text) {
        List<Mask> ordered = new ArrayList<>(masks);
        ordered.sort(Comparator.comparingInt(Mask::start));
        StringBuilder out = new StringBuilder();
        int at = 0;
        for (Mask mask : ordered) {
            if (mask.start() < at) {
                at = Math.max(at, mask.end());
                continue;
            }
            out.append(text, at, mask.start()).append('{').append(mask.name()).append('}');
            at = mask.end();
        }
        return out.append(text.substring(at)).toString();
    }

    /** Adds what was found to {@code assessment}, leaving out a policy with nothing to report. */
    void report(ObjectNode assessment) {
        if (!customWords.isEmpty()) {
            ObjectNode wordPolicy = assessment.has("wordPolicy") ? (ObjectNode) assessment.get("wordPolicy")
                    : newPolicy(assessment, "wordPolicy", "customWords", "managedWordLists");
            ((ArrayNode) wordPolicy.get("customWords")).addAll(customWords);
        }
        if (!regexes.isEmpty()) {
            ObjectNode sensitive = assessment.has("sensitiveInformationPolicy")
                    ? (ObjectNode) assessment.get("sensitiveInformationPolicy")
                    : newPolicy(assessment, "sensitiveInformationPolicy", "piiEntities", "regexes");
            ((ArrayNode) sensitive.get("regexes")).addAll(regexes);
        }
    }

    private static ObjectNode newPolicy(ObjectNode assessment, String policy, String first, String second) {
        ObjectNode node = assessment.putObject(policy);
        node.putArray(first);
        node.putArray(second);
        return node;
    }
}
