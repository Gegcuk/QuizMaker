package uk.gegc.quizmaker.features.assignment.domain.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.PresetReference;
import uk.gegc.quizmaker.features.result.domain.model.disclosure.ResultDisclosure;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration;

import java.time.ZoneId;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContractException.Reason.INVALID_SNAPSHOT;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContractException.require;

/** Version-one formal exam. Editing the base terms creates a new assignment snapshot. */
public record FormalExamPolicy(long attemptLimit, long cooldownSeconds, String examTimeZone,
        UUID policyReleaseConfigurationId, UUID assignmentReleaseConfigurationId, ReleaseBinding release,
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean earlyScore,
        @JsonInclude(JsonInclude.Include.NON_NULL) CertificateTerms certificate) {
    public static final PresetReference REFERENCE = new PresetReference("FORMAL_EXAM", 1);
    public static final Rules RULES = new Rules(ParticipantMode.AUTHENTICATED, FormMode.PRECOMPUTED,
            SelectionMode.RANDOM_COUNT, "selection-seed-v1", 20, DeliveryMode.ONE_AT_A_TIME,
            NavigationMode.SEQUENTIAL, true, false, false, TimingMode.TOTAL_ATTEMPT,
            1_800, PauseMode.DISABLED, 0, GradingMode.BINARY, 7_000, false);

    public record Rules(ParticipantMode participant, FormMode form, SelectionMode selection, String selectionVersion,
            int questionCount, DeliveryMode delivery, NavigationMode navigation, boolean requireAnswerBeforeNext,
            boolean allowSkip, boolean allowBacktrack, TimingMode timing, int durationSeconds, PauseMode pause,
            int graceSeconds, GradingMode grading, int passBasisPoints, boolean detailedReviewEnabled) { }

    public FormalExamPolicy {
        require(attemptLimit > 0 && cooldownSeconds >= 0 && examTimeZone != null
                && examTimeZone.length() <= 100 && !examTimeZone.isBlank(), INVALID_SNAPSHOT);
        earlyScore = Boolean.TRUE.equals(earlyScore) ? Boolean.TRUE : null;
        if (certificate != null) {
            require(!certificate.riskRetake() || earlyScore != null, INVALID_SNAPSHOT);
        }
        if (release != null) {
            UUID reference = release.source() == Source.POLICY
                    ? policyReleaseConfigurationId : assignmentReleaseConfigurationId;
            require(release.configurationId().equals(reference)
                    && (policyReleaseConfigurationId == null || policyReleaseConfigurationId.equals(reference))
                    && (assignmentReleaseConfigurationId == null || assignmentReleaseConfigurationId.equals(reference)),
                    INVALID_SNAPSHOT);
        }
    }

    public FormalExamPolicy(long limit, long cooldown, String zone, UUID policy, UUID assignment, ReleaseBinding release) {
        this(limit, cooldown, zone, policy, assignment, release, null, null);
    }

    public static FormalExamPolicy draft(long limit, long cooldown, String zone, UUID policy, UUID assignment) {
        return draft(limit, cooldown, zone, policy, assignment, null, null);
    }

    public static FormalExamPolicy draft(long limit, long cooldown, String zone, UUID policy, UUID assignment,
            Boolean earlyScore, CertificateTerms certificate) {
        require(zone != null && ZoneId.getAvailableZoneIds().contains(zone), INVALID_SNAPSHOT);
        return new FormalExamPolicy(limit, cooldown, zone, policy, assignment, null, earlyScore, certificate);
    }

    public FormalExamPolicy bind(ReleaseBinding binding) {
        return new FormalExamPolicy(attemptLimit, cooldownSeconds, examTimeZone, policyReleaseConfigurationId,
                assignmentReleaseConfigurationId, binding, earlyScore, certificate);
    }

    public FormalExamPolicy draftSettings() {
        return bind(null);
    }

    public boolean hasSameAttemptTerms(FormalExamPolicy other) {
        return other != null && attemptLimit == other.attemptLimit && cooldownSeconds == other.cooldownSeconds
                && java.util.Objects.equals(earlyScore, other.earlyScore)
                && java.util.Objects.equals(certificate, other.certificate);
    }

    public boolean supportsD38() {
        return attemptLimit == 1 && cooldownSeconds == 0 && release != null
                && release.rule().triggers().equals(Set.of(ReleaseConfiguration.Trigger.SCHEDULED))
                && release.rule().categories().equals(Set.of(ResultDisclosure.Category.TOTAL_SCORE,
                        ResultDisclosure.Category.PASS_FAIL));
    }

    public boolean supportsParticipantStart() {
        return supportsD38() || (certificate != null || earlyScore != null) && release != null;
    }

    public boolean requiresCertificateApproval() {
        return certificate != null && certificate.approvalRequired();
    }

    public enum CompletionMode { AUTOMATIC_SUCCESS, LEARNER_CHOICE }

    public record CertificateTerms(CompletionMode completionMode, long windowSeconds, boolean riskRetake,
                                   Instant notBefore, boolean approvalRequired) {
        public CertificateTerms {
            require(completionMode != null && windowSeconds > 0, INVALID_SNAPSHOT);
            require(notBefore == null || notBefore.getNano() % 1_000 == 0, INVALID_SNAPSHOT);
        }
    }

    public enum Source { POLICY, ASSIGNMENT }

    public record ReleaseBinding(UUID configurationId, long publicationVersion, Source source, ReleaseConfiguration rule) {
        public ReleaseBinding {
            require(configurationId != null && publicationVersion > 0 && source != null && supports(rule), INVALID_SNAPSHOT);
        }

        public static boolean supports(ReleaseConfiguration rule) {
            return rule != null && rule.family() == ResultDisclosure.Family.FORMAL_ASSESSMENT
                    && (rule.triggers().equals(Set.of(ReleaseConfiguration.Trigger.SCHEDULED))
                        || rule.triggers().equals(Set.of(ReleaseConfiguration.Trigger.MANUAL)));
        }
    }

    @Override public String toString() { return "FormalExamPolicy[redacted]"; }
}
