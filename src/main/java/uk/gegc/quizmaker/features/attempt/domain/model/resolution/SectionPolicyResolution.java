package uk.gegc.quizmaker.features.attempt.domain.model.resolution;

import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.TimingPolicy;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException.Reason.INVALID_INPUT;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException.require;

/** Versioned section policy evidence for an immutable quiz revision. */
public record SectionPolicyResolution(int version, UUID revisionId, int revisionVersion, GlobalPolicy global,
                                      List<ResolvedSection> sections, String hash) {
    public static final int VERSION = 1;

    public SectionPolicyResolution {
        sections = List.copyOf(sections);
    }

    @Override
    public String toString() {
        return "SectionPolicyResolution[version=" + version + ",sectionCount=" + sections.size() + "]";
    }

    /**
     * Trusted, already authorized inputs. The configuration's revision identity is checked against
     * the actual loaded revision even when the same section ID occurs in several revisions.
     */
    public record Request(int version, QuizRevision revision, UUID configuredRevisionId, GlobalPolicy global,
                          List<SectionOverride> overrides) {
        public Request {
            require(overrides != null, INVALID_INPUT);
            var captured = new ArrayList<>(overrides);
            require(captured.stream().noneMatch(value -> value == null), INVALID_INPUT);
            overrides = List.copyOf(captured);
        }

        @Override
        public String toString() {
            return "SectionPolicyRequest[overrideCount=" + overrides.size() + "]";
        }
    }

    /**
     * The resolved base carries the revision identity together with timing and completeness.
     * Section timer permission is independent of an overall timer.
     * A null default duration means no inherited section clock. A null break maximum prohibits breaks.
     */
    public record GlobalPolicy(ResolvedAttemptPolicy base, boolean sectionTimersAllowed, Duration sectionDuration,
                               Duration maximumBreak, TimeoutScope timeoutScope) {
        public TimingPolicy overallTiming() { return base.timing(); }
        public boolean requireAllAnswers() { return base.submission().requireAllAnswers(); }
    }

    public enum TimeoutScope { CLOSE_SECTION, END_ATTEMPT }

    /** Null fields inherit. In particular, explicit false is a local completeness setting. */
    public record SectionOverride(UUID sectionId, Duration duration, BreakOverride breakBeforeSection,
                                  Boolean requireAllAnswers) {}

    public sealed interface BreakOverride permits LimitBreak, DisableBreak {}
    public record LimitBreak(Duration maximum) implements BreakOverride {}
    public record DisableBreak() implements BreakOverride {}

    /** The completeness flag applies to voluntary section submission. */
    public record ResolvedSection(UUID sectionId, Duration duration, Duration maximumBreakBeforeSection,
                                  boolean requireAllAnswersForSectionSubmission, Provenance provenance) {}

    public record Provenance(Source duration, Source breakBeforeSection, Source requireAllAnswers) {}
    public enum Source { GLOBAL_POLICY, SECTION_OVERRIDE, NOT_APPLICABLE }
}
