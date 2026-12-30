package uk.gegc.quizmaker.features.attempt.infra.policy;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.PolicyValidationException;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.BuiltInPracticePreset;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.FormalAssignmentPreset;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.AssignedScenarioPreset;
import uk.gegc.quizmaker.features.assignment.domain.model.ScenarioAssignmentPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.PresetReference;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.PresetResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolution.ValueSource;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.model.snapshot.PolicySnapshotException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolution.Source.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException.Reason.CANONICALIZATION_FAILED;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.snapshot.PolicySnapshotException.Reason.*;

/**
 * Project format v1, not RFC 8785: compact UTF-8 JSON, alphabetically sorted properties/map keys,
 * symbolic enums, integer/boolean scalars, lowercase UUIDs and schema-normalized array order.
 * An isolated mapper prevents application ObjectMapper settings from changing historical bytes.
 * A material representation change requires a new supported canonical version and golden vector.
 */
public final class CanonicalPolicyFormat {
    private static final int ACCOMMODATED_FORMAL_VERSION = 2;

    public static boolean supportsVersion(int version) {
        return version == CANONICAL_VERSION || version == ACCOMMODATED_FORMAL_VERSION;
    }
    private final JsonMapper mapper = JsonMapper.builder()
            .addModule(NavigationPolicyJson.module())
            .addModule(SelectionPolicyJson.module())
            .addModule(AttemptLimitPolicyJson.module())
            .addModule(TimingPolicyJson.module())
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();
    private final JsonMapper reader = JsonMapper.builder()
            .addModule(NavigationPolicyJson.module())
            .addModule(SelectionPolicyJson.module())
            .addModule(AttemptLimitPolicyJson.module())
            .addModule(TimingPolicyJson.module())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    /** Verify captured evidence without resolving presets or reading any mutable input. */
    public PolicyResolution verify(PolicyResolution value) {
        return verify(value, ResolvedAttemptPolicy.SectionMode.IMPLICIT_FLAT);
    }

    public PolicyResolution verifySection(PolicyResolution value) {
        return verify(value, ResolvedAttemptPolicy.SectionMode.EXPLICIT);
    }

    private PolicyResolution verify(PolicyResolution value, ResolvedAttemptPolicy.SectionMode sections) {
        if (value == null) throw new PolicySnapshotException(INVALID_INPUT);
        PolicyResolution decoded = decode(value.canonicalJson(), value.hash(), sections);
        if (!decoded.equals(value)) throw new PolicySnapshotException(CORRUPT_SNAPSHOT);
        return decoded;
    }

    public PolicyResolution decode(String json, String hash) {
        return decode(json, hash, ResolvedAttemptPolicy.SectionMode.IMPLICIT_FLAT);
    }

    public PolicyResolution decodeSection(String json, String hash) {
        return decode(json, hash, ResolvedAttemptPolicy.SectionMode.EXPLICIT);
    }

    private PolicyResolution decode(String json, String hash, ResolvedAttemptPolicy.SectionMode sections) {
        if (json == null || hash == null || !hash.matches("[0-9a-f]{64}")) {
            throw new PolicySnapshotException(CORRUPT_SNAPSHOT);
        }
        try {
            JsonNode root = reader.readTree(json);
            if (root == null || !root.isObject()) throw new PolicySnapshotException(CORRUPT_SNAPSHOT);
            version(root.get("resolverVersion"));
            int canonicalVersion = readVersion(root.get("canonicalVersion"));
            if (!supportsVersion(canonicalVersion)) {
                throw new PolicySnapshotException(UNSUPPORTED_VERSION);
            }
            version(root.at("/policy/schemaVersion"));
            version(root.at("/preset/version"));
            if (root.at("/policy/navigation").has("rules")) version(root.at("/policy/navigation/rules/version"));
            if (!HASH_ALGORITHM.equals(root.path("hashAlgorithm").textValue())) {
                throw new PolicySnapshotException(UNSUPPORTED_HASH_ALGORITHM);
            }
            Envelope envelope = reader.treeToValue(root, Envelope.class);
            if (envelope.policy().content().sections() != sections) {
                throw new PolicySnapshotException(UNSUPPORTED_VERSION);
            }
            PolicyResolution reconstructed;
            if (canonicalVersion == ACCOMMODATED_FORMAL_VERSION) {
                if (!FormalExamPolicy.REFERENCE.equals(envelope.preset())) {
                    throw new PolicySnapshotException(UNSUPPORTED_VERSION);
                }
                reconstructed = encodeAccommodatedFormalAssignment(envelope.policy());
            } else if (FormalExamPolicy.REFERENCE.equals(envelope.preset())) {
                reconstructed = encodeFormalAssignment(envelope.policy());
            } else if (ScenarioAssignmentPolicy.REFERENCE.equals(envelope.preset())) {
                reconstructed = encodeAssignedScenario(envelope.policy());
            } else {
                if (!BuiltInPracticePreset.REFERENCE.equals(envelope.preset())) {
                    throw new PolicySnapshotException(UNSUPPORTED_VERSION);
                }
                validatePracticeProvenance(envelope);
                reconstructed = encode(envelope.preset(), envelope.policy(), envelope.provenance(), sections);
            }
            // Exact canonical representation as well as semantic validity: no dropped fields,
            // coercion, duplicate keys, normalized array changes or whitespace substitutions.
            if (!json.equals(reconstructed.canonicalJson()) || !MessageDigest.isEqual(
                    hash.getBytes(StandardCharsets.US_ASCII), reconstructed.hash().getBytes(StandardCharsets.US_ASCII))) {
                throw new PolicySnapshotException(CORRUPT_SNAPSHOT);
            }
            return reconstructed;
        } catch (PolicySnapshotException failure) {
            throw failure;
        } catch (JsonProcessingException | IllegalArgumentException | PolicyResolutionException
                 | PolicyValidationException | PresetResolutionException
                 | uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException failure) {
            throw new PolicySnapshotException(CORRUPT_SNAPSHOT);
        }
    }

    private void validatePracticeProvenance(Envelope envelope) {
        if (envelope.policy().review().availability() != ResolvedAttemptPolicy.ReviewAvailability.AFTER_COMPLETION) {
            throw new PolicySnapshotException(CORRUPT_SNAPSHOT);
        }
        var defaults = defaultProvenance(envelope.policy());
        var provenance = envelope.provenance();
        if (!defaults.keySet().equals(provenance.keySet())) throw new PolicySnapshotException(CORRUPT_SNAPSHOT);
        if (envelope.policy().delivery().mode() == ResolvedAttemptPolicy.DeliveryMode.ONE_AT_A_TIME
                && !new ValueSource(AUTHOR, 1).equals(provenance.get("delivery.mode")))
            throw new PolicySnapshotException(CORRUPT_SNAPSHOT);
        if (envelope.policy().questionSelection().mode() != ResolvedAttemptPolicy.SelectionMode.ALL
                && provenance.entrySet().stream().filter(e -> e.getKey().startsWith("questionSelection.")
                        && !e.getKey().equals("questionSelection.algorithmVersion"))
                .anyMatch(e -> !new ValueSource(AUTHOR, 1).equals(e.getValue())))
            throw new PolicySnapshotException(CORRUPT_SNAPSHOT);
        if ((!envelope.policy().attempts().equals(new ResolvedAttemptPolicy.AttemptLimitPolicy(ResolvedAttemptPolicy.AttemptLimitMode.UNLIMITED)))
                && provenance.entrySet().stream().filter(e -> e.getKey().startsWith("attempts."))
                .anyMatch(e -> !new ValueSource(AUTHOR, 1).equals(e.getValue())))
            throw new PolicySnapshotException(CORRUPT_SNAPSHOT);
        if (envelope.policy().timing().mode() != ResolvedAttemptPolicy.TimingMode.NONE
                && provenance.entrySet().stream().filter(e -> e.getKey().startsWith("timing."))
                .anyMatch(e -> !new ValueSource(AUTHOR, 1).equals(e.getValue())))
            throw new PolicySnapshotException(CORRUPT_SNAPSHOT);
        if (envelope.policy().submission().draftsEnabled()
                && !new ValueSource(AUTHOR, 1).equals(provenance.get("submission.draftsEnabled")))
            throw new PolicySnapshotException(CORRUPT_SNAPSHOT);
        if (envelope.policy().navigation().rules() != null && provenance.entrySet().stream()
                .filter(e -> e.getKey().startsWith("navigation."))
                .anyMatch(e -> !new ValueSource(AUTHOR, 1).equals(e.getValue())))
            throw new PolicySnapshotException(CORRUPT_SNAPSHOT);
        var finalization = envelope.policy().answerChange().mode();
        boolean editable = finalization != ResolvedAttemptPolicy.AnswerChangeMode.LOCK_ON_ACCEPTANCE;
        var author = new ValueSource(AUTHOR, 1);
        if (editable && (!author.equals(provenance.get("answerChange.mode"))
                || !author.equals(provenance.get("submission.requireAllAnswers"))))
            throw new PolicySnapshotException(CORRUPT_SNAPSHOT);
        for (var entry : provenance.entrySet()) {
            var source = entry.getValue();
            boolean selectable = entry.getKey().equals("answerOrdering.mode") || entry.getKey().equals("hints.mode");
            String field = entry.getKey();
            boolean authorOnly = field.equals("delivery.mode") || field.equals("submission.draftsEnabled")
                    || field.startsWith("navigation.") || field.startsWith("attempts.") || field.startsWith("timing.")
                    || editable && (field.equals("answerChange.mode") || field.equals("submission.requireAllAnswers"))
                    || field.startsWith("questionSelection.") && !field.equals("questionSelection.algorithmVersion");
            var expected = defaults.get(field);
            // Earlier editable snapshots used PRESET for these four platform-derived leaves.
            // Preserve their canonical bytes, hash, and replay identity when reading them.
            boolean historicalDisclosure = finalization == ResolvedAttemptPolicy.AnswerChangeMode.EDIT_UNTIL_FINALIZATION
                    && field.startsWith("disclosure.rules[")
                    && expected.source() == PLATFORM_SAFETY && new ValueSource(PRESET, 1).equals(source);
            if (source == null || !(source.equals(expected) || historicalDisclosure || authorOnly && source.equals(author)
                    || selectable && (source.source() == AUTHOR || source.source() == PARTICIPANT))) {
                throw new PolicySnapshotException(CORRUPT_SNAPSHOT);
            }
        }
    }

    public PolicyResolution encodeFormalAssignment(ResolvedAttemptPolicy policy) {
        var canonical = FormalAssignmentPreset.bind(policy.content(), policy.attempts(), policy.timing().overallDeadline());
        return encodeFormal(policy, canonical, CANONICAL_VERSION);
    }

    public PolicyResolution encodeAccommodatedFormalAssignment(ResolvedAttemptPolicy policy) {
        var timing = policy.timing();
        var canonical = FormalAssignmentPreset.bindAccommodation(policy.content(), policy.attempts(),
                timing.overallDeadline(), timing.duration());
        return encodeFormal(policy, canonical, ACCOMMODATED_FORMAL_VERSION);
    }

    private PolicyResolution encodeFormal(ResolvedAttemptPolicy policy, ResolvedAttemptPolicy canonical, int version) {
        if (!canonical.equals(policy)) throw new PolicyResolutionException(CANONICALIZATION_FAILED);
        var assignment = new ValueSource(AUTHOR, 1);
        var origins = new TreeMap<String, ValueSource>();
        defaultProvenance(policy).keySet().stream().filter(key -> key.equals("attempts.maximumAttempts")
                || key.startsWith("attempts.cooldown") || key.startsWith("timing.overallDeadline"))
                .forEach(key -> origins.put(key, assignment));
        if (version == ACCOMMODATED_FORMAL_VERSION) {
            origins.put("timing.durationSeconds", new ValueSource(ACCOMMODATION, 1));
        }
        return encode(FormalExamPolicy.REFERENCE, policy, origins, ResolvedAttemptPolicy.SectionMode.IMPLICIT_FLAT, version);
    }

    public PolicyResolution encodeAssignedScenario(ResolvedAttemptPolicy policy) {
        var canonical = AssignedScenarioPreset.bind(policy.content(), policy.attempts(),
                policy.timing().overallDeadline(), policy.submission().requireAllAnswers());
        if (!canonical.equals(policy)) throw new PolicyResolutionException(CANONICALIZATION_FAILED);
        var origins = new TreeMap<String, ValueSource>();
        var assignment = new ValueSource(AUTHOR, 1);
        defaultProvenance(policy).keySet().stream().filter(key -> key.startsWith("attempts.")
                || key.startsWith("timing.") || key.equals("submission.requireAllAnswers"))
                .forEach(key -> origins.put(key, assignment));
        return encode(ScenarioAssignmentPolicy.REFERENCE, policy, origins);
    }

    private static void version(JsonNode value) {
        if (readVersion(value) != 1) throw new PolicySnapshotException(UNSUPPORTED_VERSION);
    }

    private static int readVersion(JsonNode value) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new PolicySnapshotException(CORRUPT_SNAPSHOT);
        }
        return value.intValue();
    }

    public PolicyResolution encode(PresetReference preset, ResolvedAttemptPolicy policy,
                                   Map<String, ValueSource> overriddenSources) {
        return encode(preset, policy, overriddenSources, ResolvedAttemptPolicy.SectionMode.IMPLICIT_FLAT);
    }

    public PolicyResolution encodeSection(PresetReference preset, ResolvedAttemptPolicy policy,
                                          Map<String, ValueSource> overriddenSources) {
        return encode(preset, policy, overriddenSources, ResolvedAttemptPolicy.SectionMode.EXPLICIT);
    }

    /** Capture the global rules from an already verified author-published section policy. */
    public PolicyResolution encodePublishedSection(ResolvedAttemptPolicy policy) {
        var baseline = BuiltInPracticePreset.V1.bindContent(policy.content());
        var author = new ValueSource(AUTHOR, 1);
        var origins = new TreeMap<String, ValueSource>();
        boolean editable = !policy.answerChange().equals(baseline.answerChange());
        for (String field : defaultProvenance(policy).keySet()) {
            if ((field.startsWith("timing.") && !policy.timing().equals(baseline.timing()))
                    || (field.startsWith("attempts.") && !policy.attempts().equals(baseline.attempts()))
                    || (field.startsWith("navigation.") && !policy.navigation().equals(baseline.navigation()))
                    || (field.equals("delivery.mode") && !policy.delivery().equals(baseline.delivery()))
                    || (field.equals("answerOrdering.mode") && !policy.answerOrdering().equals(baseline.answerOrdering()))
                    || (field.equals("hints.mode") && !policy.hints().equals(baseline.hints()))
                    || (field.equals("submission.draftsEnabled") && policy.submission().draftsEnabled())
                    || (editable && (field.equals("answerChange.mode") || field.equals("submission.requireAllAnswers")))) {
                origins.put(field, author);
            }
        }
        if (!policy.questionSelection().equals(baseline.questionSelection()))
            authorSelectionFields(policy.questionSelection()).forEach(field -> origins.put(field, author));
        return encodeSection(BuiltInPracticePreset.REFERENCE, policy, origins);
    }

    private PolicyResolution encode(PresetReference preset, ResolvedAttemptPolicy policy,
                                    Map<String, ValueSource> overriddenSources, ResolvedAttemptPolicy.SectionMode sections) {
        return encode(preset, policy, overriddenSources, sections, CANONICAL_VERSION);
    }

    private PolicyResolution encode(PresetReference preset, ResolvedAttemptPolicy policy,
                                    Map<String, ValueSource> overriddenSources, ResolvedAttemptPolicy.SectionMode sections,
                                    int canonicalVersion) {
        if (preset == null || policy == null || overriddenSources == null
                || policy.content().sections() != sections
                || overriddenSources.entrySet().stream().anyMatch(e -> e.getKey() == null || e.getValue() == null)) {
            throw new PolicyResolutionException(CANONICALIZATION_FAILED);
        }
        try {
            var provenance = defaultProvenance(policy);
            if (!provenance.keySet().containsAll(overriddenSources.keySet())) {
                throw new PolicyResolutionException(CANONICALIZATION_FAILED);
            }
            provenance.putAll(overriddenSources);
            var envelope = new Envelope(RESOLVER_VERSION, canonicalVersion, HASH_ALGORITHM, preset, policy, provenance);
            String json = mapper.writeValueAsString(envelope);
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance(HASH_ALGORITHM)
                    .digest(json.getBytes(StandardCharsets.UTF_8)));
            return new PolicyResolution(RESOLVER_VERSION, canonicalVersion, HASH_ALGORITHM,
                    preset, policy, provenance, json, hash);
        } catch (JsonProcessingException | IllegalArgumentException | NoSuchAlgorithmException ex) {
            // Do not attach the exception: serializer diagnostics can include policy values.
            throw new PolicyResolutionException(CANONICALIZATION_FAILED);
        }
    }

    /** Only the algorithm version is defined by the platform for an explicit author selection. */
    public Set<String> authorSelectionFields(ResolvedAttemptPolicy.SelectionPolicy selection) {
        var fields = new TreeMap<String, ValueSource>();
        collect(mapper.valueToTree(selection), "questionSelection", fields);
        fields.remove("questionSelection.algorithmVersion");
        return fields.keySet();
    }

    private Map<String, ValueSource> defaultProvenance(ResolvedAttemptPolicy policy) {
        var provenance = new TreeMap<String, ValueSource>();
        collect(mapper.valueToTree(policy), "", provenance);
        if (policy.answerChange().mode() != ResolvedAttemptPolicy.AnswerChangeMode.LOCK_ON_ACCEPTANCE) {
            var rules = policy.disclosure().rules();
            for (int i = 0; i < rules.size(); i++) {
                switch (rules.get(i).category()) {
                    case CORRECTNESS, QUESTION_SCORE, CORRECT_ANSWER, EXPLANATION ->
                            provenance.put("disclosure.rules[" + i + "].when", new ValueSource(PLATFORM_SAFETY, 1));
                    default -> { }
                }
            }
        }
        return provenance;
    }

    private void collect(JsonNode node, String path, Map<String, ValueSource> provenance) {
        if (node.isObject()) {
            node.fields().forEachRemaining(e -> collect(e.getValue(), path.isEmpty() ? e.getKey() : path + "." + e.getKey(), provenance));
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) collect(node.get(i), path + "[" + i + "]", provenance);
        } else {
            var source = path.startsWith("content.") ? REVISION
                    : path.equals("schemaVersion") || path.startsWith("integrity.") ? PLATFORM_SAFETY : PRESET;
            provenance.put(path, new ValueSource(source, 1));
        }
    }

    private record Envelope(int resolverVersion, int canonicalVersion, String hashAlgorithm,
                            PresetReference preset, ResolvedAttemptPolicy policy, Map<String, ValueSource> provenance) {}
}
