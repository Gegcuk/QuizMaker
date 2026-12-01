package uk.gegc.quizmaker.features.attempt.application.impl;

import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.*;
import uk.gegc.quizmaker.features.attempt.infra.policy.SectionPolicyHash;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException.require;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.VERSION;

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
        global.validateSectionDefaults();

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
            sections.add(ResolvedSection.resolve(section.id(), global, overrides.remove(section.id()), !sections.isEmpty()));
        }
        require(overrides.isEmpty(), UNKNOWN_SECTION);

        global.validateSectionFinalization(sections);

        return new SectionPolicyResolution(VERSION, revision.id(), revision.schemaVersion(), global, sections,
                SectionPolicyHash.hash(revision.id(), revision.schemaVersion(), global, sections));
    }
}
