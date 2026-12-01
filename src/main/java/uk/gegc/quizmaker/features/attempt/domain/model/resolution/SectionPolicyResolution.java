package uk.gegc.quizmaker.features.attempt.domain.model.resolution;

import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.TimingPolicy;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AnswerChangeMode.EDIT_UNTIL_FINALIZATION;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException.require;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.Source.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.TimeoutScope.CLOSE_SECTION;
import static uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming.isRepresentableDuration;

/** Versioned section policy evidence for an immutable quiz revision. */
public final class SectionPolicyResolution {
    public static final int VERSION = 1;

    private final UUID revisionId;
    private final int revisionVersion;
    private final GlobalPolicy global;
    private final List<ResolvedSection> sections;
    private final String hash;

    private SectionPolicyResolution(UUID revisionId, int revisionVersion, GlobalPolicy global,
                                    List<ResolvedSection> sections) {
        require(revisionId != null && global != null && global.base() != null && global.timeoutScope() != null
                && sections != null, INVALID_INPUT);
        var captured = new ArrayList<>(sections);
        for (var section : captured) {
            require(section != null && section.sectionId() != null && section.provenance() != null, INVALID_INPUT);
            var sources = section.provenance();
            require(sources.duration() != null && sources.breakBeforeSection() != null
                    && sources.requireAllAnswers() != null, INVALID_INPUT);
        }
        this.revisionId = revisionId;
        this.revisionVersion = revisionVersion;
        this.global = global;
        this.sections = List.copyOf(captured);
        this.hash = SectionPolicyHash.hash(revisionId, revisionVersion, global, this.sections);
    }

    /** Capture freshly resolved metadata and derive its canonical hash. */
    public static SectionPolicyResolution capture(UUID revisionId, int revisionVersion, GlobalPolicy global,
                                                  List<ResolvedSection> sections) {
        return new SectionPolicyResolution(revisionId, revisionVersion, global, sections);
    }

    /** Restore recorded metadata only when its version and recorded hash agree with the values. */
    public static SectionPolicyResolution restore(int version, UUID revisionId, int revisionVersion, GlobalPolicy global,
                                                  List<ResolvedSection> sections, String recordedHash) {
        require(version == VERSION, UNSUPPORTED_SECTION_POLICY_VERSION);
        require(recordedHash != null, SECTION_POLICY_HASH_MISMATCH);
        var result = capture(revisionId, revisionVersion, global, sections);
        require(result.hash.equals(recordedHash), SECTION_POLICY_HASH_MISMATCH);
        return result;
    }

    public int version() { return VERSION; }
    public UUID revisionId() { return revisionId; }
    public int revisionVersion() { return revisionVersion; }
    public GlobalPolicy global() { return global; }
    public List<ResolvedSection> sections() { return sections; }
    public String hash() { return hash; }

    /** Check policy values and provenance after the caller has verified the revision and section binding. */
    public boolean hasConsistentPrecedence() {
        try {
            global.validateSectionDefaults();
            for (int index = 0; index < sections.size(); index++) {
                if (!sections.get(index).matchesPrecedence(global, index != 0)) return false;
            }
            global.validateSectionFinalization(sections);
            return true;
        } catch (PolicyResolutionException invalidPolicy) {
            return false;
        }
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof SectionPolicyResolution resolution && revisionId.equals(resolution.revisionId)
                && revisionVersion == resolution.revisionVersion && global.equals(resolution.global)
                && sections.equals(resolution.sections);
    }

    @Override
    public int hashCode() { return Objects.hash(revisionId, revisionVersion, global, sections); }

    @Override
    public String toString() {
        return "SectionPolicyResolution[version=" + VERSION + ",sectionCount=" + sections.size() + "]";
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

        public void validateSectionDefaults() {
            require(sectionTimersAllowed || sectionDuration == null && maximumBreak == null, INVALID_INPUT);
            if (sectionDuration != null) require(isRepresentableDuration(sectionDuration), INVALID_SECTION_DURATION);
            if (maximumBreak != null) require(isRepresentableDuration(maximumBreak), INVALID_BREAK_DURATION);
        }

        public void validateSectionFinalization(List<ResolvedSection> sections) {
            if (base.answerChange().mode() == EDIT_UNTIL_FINALIZATION && timeoutScope == CLOSE_SECTION
                    && sections.size() > 1) {
                // A section starts no earlier than the attempt. At equal deadlines, attempt expiry wins.
                // An absolute deadline alone gives no duration bound without the actual start.
                var attemptDuration = overallTiming().duration();
                require(sections.stream().map(ResolvedSection::duration).filter(Objects::nonNull)
                        .noneMatch(duration -> attemptDuration == null || duration.compareTo(attemptDuration) < 0),
                        INCOMPATIBLE_SECTION_FINALIZATION);
            }
        }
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
                                  boolean requireAllAnswersForSectionSubmission, Provenance provenance) {
        /** Resolve one authored section after the revision binding and global defaults have been validated. */
        public static ResolvedSection resolve(UUID sectionId, GlobalPolicy global, SectionOverride override,
                                              boolean hasPredecessor) {
            var localDuration = override == null ? null : override.duration();
            if (localDuration != null) {
                require(global.sectionTimersAllowed(), FORBIDDEN_OVERRIDE);
                require(isRepresentableDuration(localDuration), INVALID_SECTION_DURATION);
            }
            var duration = localDuration == null ? global.sectionDuration() : localDuration;
            boolean canHaveBreak = hasPredecessor && duration != null;
            var maximumBreak = canHaveBreak ? global.maximumBreak() : null;
            var breakSource = canHaveBreak ? GLOBAL_POLICY : NOT_APPLICABLE;
            var localBreak = override == null ? null : override.breakBeforeSection();
            if (localBreak != null) {
                require(canHaveBreak, FORBIDDEN_OVERRIDE);
                if (localBreak instanceof LimitBreak limit) {
                    require(isRepresentableDuration(limit.maximum()), INVALID_BREAK_DURATION);
                    require(maximumBreak != null && limit.maximum().compareTo(maximumBreak) <= 0, FORBIDDEN_OVERRIDE);
                    maximumBreak = limit.maximum();
                } else {
                    maximumBreak = null;
                }
                breakSource = SECTION_OVERRIDE;
            }

            var localCompleteness = override == null ? null : override.requireAllAnswers();
            var provenance = new Provenance(localDuration == null ? GLOBAL_POLICY : SECTION_OVERRIDE, breakSource,
                    localCompleteness == null ? GLOBAL_POLICY : SECTION_OVERRIDE);
            return new ResolvedSection(sectionId, duration, maximumBreak,
                    localCompleteness == null ? global.requireAllAnswers() : localCompleteness, provenance);
        }

        /** Replay only the local values named by provenance through the original precedence rules. */
        private boolean matchesPrecedence(GlobalPolicy global, boolean hasPredecessor) {
            var localDuration = provenance.duration() == SECTION_OVERRIDE ? duration : null;
            BreakOverride localBreak = null;
            if (provenance.breakBeforeSection() == SECTION_OVERRIDE) {
                localBreak = maximumBreakBeforeSection == null ? new DisableBreak() : new LimitBreak(maximumBreakBeforeSection);
            }
            Boolean localCompleteness = provenance.requireAllAnswers() == SECTION_OVERRIDE
                    ? requireAllAnswersForSectionSubmission : null;
            var override = new SectionOverride(sectionId, localDuration, localBreak, localCompleteness);
            return equals(resolve(sectionId, global, override, hasPredecessor));
        }
    }

    public record Provenance(Source duration, Source breakBeforeSection, Source requireAllAnswers) {}
    public enum Source { GLOBAL_POLICY, SECTION_OVERRIDE, NOT_APPLICABLE }
}
