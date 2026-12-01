package uk.gegc.quizmaker.features.attempt.application.impl;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.TimingPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.ReceiptException;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.*;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException.require;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.Source.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.VERSION;

final class SectionPolicyResolver {
    private SectionPolicyResolver() {}

    static SectionPolicyResolution resolve(Request request) {
        require(request != null, INVALID_INPUT);
        require(request.version() == VERSION, UNSUPPORTED_SECTION_POLICY_VERSION);
        var revision = request.revision();
        var global = request.global();
        require(revision != null && request.configuredRevisionId() != null && global != null
                && global.overallTiming() != null && global.timeoutScope() != null, INVALID_INPUT);
        require(revision.id().equals(request.configuredRevisionId()), SECTION_REVISION_MISMATCH);
        require(revision.flat() || revision.structured(), UNSUPPORTED_SECTION_STRUCTURE);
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

        return new SectionPolicyResolution(VERSION, revision.id(), revision.schemaVersion(), global, sections,
                hash(revision.id(), revision.schemaVersion(), global, sections));
    }

    private static void validateGlobal(GlobalPolicy global) {
        require(global.sectionTimersAllowed()
                || global.sectionDuration() == null && global.maximumBreak() == null, INVALID_INPUT);
        if (global.sectionDuration() != null) {
            require(positiveMicros(global.sectionDuration()), INVALID_SECTION_DURATION);
        }
        if (global.maximumBreak() != null) {
            require(positiveMicros(global.maximumBreak()), INVALID_BREAK_DURATION);
        }
    }

    private static ResolvedSection resolveSection(UUID sectionId, GlobalPolicy global, SectionOverride override,
                                                  boolean hasPredecessor) {
        var localDuration = override == null ? null : override.duration();
        if (localDuration != null) {
            require(global.sectionTimersAllowed(), FORBIDDEN_OVERRIDE);
            require(positiveMicros(localDuration), INVALID_SECTION_DURATION);
        }
        var duration = localDuration == null ? global.sectionDuration() : localDuration;
        boolean canHaveBreak = hasPredecessor && duration != null;
        var maximumBreak = canHaveBreak ? global.maximumBreak() : null;
        var breakSource = canHaveBreak ? GLOBAL_POLICY : NOT_APPLICABLE;
        var localBreak = override == null ? null : override.breakBeforeSection();
        if (localBreak != null) {
            require(canHaveBreak, FORBIDDEN_OVERRIDE);
            if (localBreak instanceof LimitBreak limit) {
                require(positiveMicros(limit.maximum()), INVALID_BREAK_DURATION);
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

    private static boolean positiveMicros(Duration duration) {
        return duration != null && !duration.isNegative() && !duration.isZero() && duration.getNano() % 1_000 == 0;
    }

    /** Versioned reference-only evidence. Never serialize or hash revision content. */
    private static String hash(UUID revisionId, int revisionVersion, GlobalPolicy global, List<ResolvedSection> sections) {
        var evidence = JsonNodeFactory.instance.objectNode()
                .put("kind", "section-policy-resolution")
                .put("version", VERSION)
                .put("revisionId", revisionId.toString())
                .put("revisionVersion", revisionVersion);
        var base = evidence.putObject("global")
                .put("sectionTimersAllowed", global.sectionTimersAllowed())
                .put("timeoutScope", global.timeoutScope().name())
                .put("requireAllAnswers", global.requireAllAnswers());
        addDuration(base, "sectionDuration", global.sectionDuration());
        addDuration(base, "maximumBreak", global.maximumBreak());
        addOverallTiming(base.putObject("overallTiming"), global.overallTiming());
        var effective = evidence.putArray("sections");
        for (var section : sections) {
            var value = effective.addObject()
                    .put("sectionId", section.sectionId().toString())
                    .put("requireAllAnswers", section.requireAllAnswersForSectionSubmission());
            addDuration(value, "duration", section.duration());
            addDuration(value, "maximumBreakBeforeSection", section.maximumBreakBeforeSection());
            value.putObject("provenance")
                    .put("duration", section.provenance().duration().name())
                    .put("breakBeforeSection", section.provenance().breakBeforeSection().name())
                    .put("requireAllAnswers", section.provenance().requireAllAnswers().name());
        }
        try {
            return CanonicalCommandInput.fingerprint(VERSION, evidence).digest();
        } catch (ReceiptException failure) {
            throw new PolicyResolutionException(CANONICALIZATION_FAILED);
        }
    }

    private static void addOverallTiming(ObjectNode node, TimingPolicy timing) {
        node.put("mode", timing.mode().name());
        addDuration(node, "duration", timing.duration());
        if (timing.overallDeadline() == null) {
            node.putNull("deadline");
        } else {
            node.put("deadline", timing.overallDeadline().toString());
        }
    }

    private static void addDuration(ObjectNode node, String field, Duration duration) {
        if (duration == null) {
            node.putNull(field);
        } else {
            node.putObject(field).put("seconds", duration.getSeconds()).put("nanos", duration.getNano());
        }
    }
}
