package uk.gegc.quizmaker.features.attempt.domain.model.section;

import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.SectionMode;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.ResolvedSection;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.TimeoutScope;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException.require;

/**
 * Captured policy, independent of attempt state. V1 separates clock activation from delivery
 * and permanently locks a submitted section. State, clocks and release checks belong to consumers.
 */
public record SectionExecutionPolicy(SectionPolicyResolution resolution) {
    public static final int VERSION = 1;

    public SectionExecutionPolicy {
        require(resolution != null && resolution.hasConsistentPrecedence(), INVALID_POLICY);
        var content = resolution.global().base().content();
        require(content.quizRevisionId().equals(resolution.revisionId())
                && content.revisionSchemaVersion() == resolution.revisionVersion(), INVALID_POLICY);
        boolean explicit = content.sections() == SectionMode.EXPLICIT;
        require(explicit ? !resolution.sections().isEmpty() : resolution.sections().isEmpty(), INVALID_POLICY);
        require(new HashSet<>(sectionIds(resolution)).size() == resolution.sections().size(), INVALID_POLICY);
    }

    public boolean implicitFlat() {
        return resolution.global().base().content().sections() == SectionMode.IMPLICIT_FLAT;
    }

    public List<UUID> orderedSectionIds() {
        return sectionIds(resolution);
    }

    private static List<UUID> sectionIds(SectionPolicyResolution resolution) {
        return resolution.sections().stream().map(ResolvedSection::sectionId).toList();
    }

    /** Evaluate against the caller's authoritative lifecycle facts after a section clock becomes due. */
    public TimeoutScope expiryOutcome(int unclosedSectionsBeforeExpiry, boolean outerDeadlineReached) {
        require(!implicitFlat() && unclosedSectionsBeforeExpiry > 0, INVALID_INPUT);
        return outerDeadlineReached || unclosedSectionsBeforeExpiry == 1
                ? TimeoutScope.END_ATTEMPT : resolution.global().timeoutScope();
    }

    /** Closed sections retain their unanswered items but do not block voluntary attempt submission. */
    public boolean requiresAnswersForAttemptSubmission(boolean permanentlyClosed) {
        return resolution.global().requireAllAnswers() && !permanentlyClosed;
    }

    /** Caller must already have established that this section's metadata is visible to the participant. */
    public VisibleSection visibleSection(UUID authorizedSectionId) {
        require(authorizedSectionId != null, INVALID_INPUT);
        return resolution.sections().stream().filter(section -> authorizedSectionId.equals(section.sectionId()))
                .map(section -> new VisibleSection(section.sectionId(), section.duration(),
                        section.maximumBreakBeforeSection(), section.requireAllAnswersForSectionSubmission()))
                .findFirst().orElseThrow(() -> new SectionExecutionPolicyException(NOT_FOUND));
    }

    public record VisibleSection(UUID sectionId, Duration duration, Duration maximumIncomingBreak,
                                 boolean requireAllAnswersForVoluntarySubmission) {
        /** Applies on entry after a previous section has closed. Delivery is always a separate request. */
        public ClockActivation clockActivationAfterClosure() {
            if (duration == null) return ClockActivation.PARTICIPANT_DRIVEN_UNTIMED;
            return maximumIncomingBreak == null ? ClockActivation.AT_PREVIOUS_CLOSURE : ClockActivation.BOUNDED_BREAK;
        }
    }

    public enum ClockActivation { PARTICIPANT_DRIVEN_UNTIMED, AT_PREVIOUS_CLOSURE, BOUNDED_BREAK }
}
