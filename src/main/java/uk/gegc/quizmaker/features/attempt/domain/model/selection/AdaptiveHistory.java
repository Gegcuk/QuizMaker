package uk.gegc.quizmaker.features.attempt.domain.model.selection;

import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.stream.Collectors;

import static uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveDecisionException.Reason.CORRUPT;
import static uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveDecisionException.require;

/**
 * The input binds the preceding output and the exact accepted response and contracts.
 * Keep only the chained fingerprint on disk. The head also detects a missing final stop.
 */
public record AdaptiveHistory(List<UUID> exclusions, int count, String head, List<Step> steps) {
    public AdaptiveHistory {
        exclusions = List.copyOf(exclusions);
        steps = List.copyOf(steps);
        require(exclusions.equals(exclusions.stream().distinct().sorted().toList()) && steps.size() == count, CORRUPT);
    }

    public record Scope(UUID attempt, UUID participant, UUID policy, UUID form, UUID revision,
                        UUID configuration, int strategy, String fingerprint) {
        @Override public String toString() { return "AdaptiveScope[redacted]"; }
    }

    /** Recomputed from the accepted row, including on replay. Never expose the digest alone. */
    public record ResponseRef(UUID id, String fingerprint) {
        public ResponseRef {
            require(id != null && fingerprint != null && fingerprint.length() == 64, CORRUPT);
        }
        @Override public String toString() { return "AdaptiveResponseRef[redacted]"; }
    }

    public record Step(UUID decision, long state, int position, ResponseRef response, String input, UUID item,
                       UUID source, String reason, Integer requestedGrade, Integer selectedGrade, UUID trace) {
        public UUID responseId() { return response == null ? null : response.id(); }

        public String digest() {
            return hash("adaptive-output/v1|" + input + "|" + item + "|" + source + "|" + reason
                    + "|" + requestedGrade + "|" + selectedGrade + "|" + trace);
        }
        @Override public String toString() { return "AdaptiveStep[redacted]"; }
    }

    public static String encode(List<UUID> sorted) {
        return sorted.stream().map(id -> "\"" + id + "\"").collect(Collectors.joining(",", "[", "]"));
    }

    public static String initial(UUID form, UUID revision, UUID configuration, List<UUID> sorted) {
        return hash("adaptive-admission/v1|" + form + "|" + revision + "|" + configuration + "|" + encode(sorted));
    }

    public static String input(String previous, Scope scope, UUID decision, long state, int position, ResponseRef response) {
        require((position == 0) == (response == null), CORRUPT);
        return hash("adaptive-input/v1|" + previous + "|" + scope.attempt + "|" + scope.participant + "|"
                + scope.policy + "|" + scope.strategy + "|" + scope.fingerprint + "|" + decision + "|"
                + state + "|" + position + "|" + (response == null ? "null" : response.id() + "|" + response.fingerprint()));
    }

    public void verify(Scope scope, FixedForm form) {
        String digest = initial(scope.form, scope.revision, scope.configuration, exclusions);
        require(form.id().equals(scope.form) && form.quizRevisionId().equals(scope.revision)
                && count == form.items().size() + (stopped() ? 1 : 0), CORRUPT);
        for (int i = 0; i < count; i++) {
            var step = steps.get(i);
            require(step.position == i && step.input.equals(input(digest, scope, step.decision, step.state, i, step.response)), CORRUPT);
            if (i < form.items().size()) {
                var item = form.items().get(i);
                require(item.position() == i && item.id().equals(step.item) && item.sourceItemId().equals(step.source), CORRUPT);
            }
            digest = step.digest();
        }
        require(digest.equals(head), CORRUPT);
    }

    public boolean stopped() { return !steps.isEmpty() && steps.get(steps.size() - 1).item == null; }

    private static String hash(String metadata) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(metadata.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    @Override public String toString() { return "AdaptiveHistory[redacted]"; }
}
