package uk.gegc.quizmaker.features.attempt.application.impl;

import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.*;
import uk.gegc.quizmaker.features.attempt.infra.policy.SectionPolicyHash;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Objects;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AnswerChangeMode.EDIT_UNTIL_FINALIZATION;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException.require;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.Source.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.TimeoutScope.CLOSE_SECTION;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.VERSION;
import static uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming.isRepresentableDuration;

final class SectionPolicyResolver {
    private SectionPolicyResolver() {}

    static SectionPolicyResolution resolve(Request request) {
        require(request != null, INVALID_INPUT);
        require(request.version() == VERSION, UNSUPPORTED_SECTION_POLICY_VERSION);
        var revision = request.revision();
        var global = request.global();
        require(revision != null && request.configuredRevisionId() != null && global != null
                && global.base() != null && global.timeoutScope() != null, INVALID_INPUT);
        require(revision.id().equals(request.configuredRevisionId()), SECTION_REVISION_MISMATCH);
        require(revision.flat() || revision.structured(), UNSUPPORTED_SECTION_STRUCTURE);
        var baseContent = global.base().content();
        require(revision.id().equals(baseContent.quizRevisionId())
                && revision.schemaVersion() == baseContent.revisionSchemaVersion(), SECTION_REVISION_MISMATCH);
        validateGlobal(global);

        var overrides = new HashMap<UUID, SectionOverride>();
        for (var override : request.overrides()) {
            require(override.sectionId() != null && (override.duration() != null
                    || override.breakBeforeSection() != null || override.requireAllAnswers() != null), INVALID_INPUT);
            require(overrides.putIfAbsent(override.sectionId(), override) == null, DUPLICATE_SECTION_OVERRIDE);
        }
        require(!revision.flat() || overrides.isEmpty(), FORBIDDEN_OVERRIDE);

        // QuizRevision has already validated the authored order and exact section/case partition.
        // Only section IDs can be targeted. No rule can change item or case membership.
        var sections = new ArrayList<ResolvedSection>(revision.sections().size());
        for (var section : revision.sections()) {
            sections.add(resolveSection(section.id(), global, overrides.remove(section.id()), !sections.isEmpty()));
        }
        require(overrides.isEmpty(), UNKNOWN_SECTION);

        if (global.base().answerChange().mode() == EDIT_UNTIL_FINALIZATION
                && global.timeoutScope() == CLOSE_SECTION && sections.size() > 1) {
            // A section starts no earlier than the attempt. At equal deadlines, attempt expiry wins.
            // An absolute deadline alone gives no duration bound without the actual start.
            var attemptDuration = global.overallTiming().duration();
            require(sections.stream().map(ResolvedSection::duration).filter(Objects::nonNull)
                    .noneMatch(duration -> attemptDuration == null || duration.compareTo(attemptDuration) < 0),
                    INCOMPATIBLE_SECTION_FINALIZATION);
        }

        return new SectionPolicyResolution(VERSION, revision.id(), revision.schemaVersion(), global, sections,
                SectionPolicyHash.hash(revision.id(), revision.schemaVersion(), global, sections));
    }

    private static void validateGlobal(GlobalPolicy global) {
        require(global.sectionTimersAllowed()
                || global.sectionDuration() == null && global.maximumBreak() == null, INVALID_INPUT);
        if (global.sectionDuration() != null) {
            require(isRepresentableDuration(global.sectionDuration()), INVALID_SECTION_DURATION);
        }
        if (global.maximumBreak() != null) {
            require(isRepresentableDuration(global.maximumBreak()), INVALID_BREAK_DURATION);
        }
    }

    private static ResolvedSection resolveSection(UUID sectionId, GlobalPolicy global, SectionOverride override,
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
}
