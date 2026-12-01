package uk.gegc.quizmaker.features.attempt.domain.model.selection;

import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection.Violation.*;

/** Checks a proposed selection for an already authorized revision. Does not select or replace items. */
public final class StructuredQuestionSelection {
    public static final int VERSION = 1;

    private StructuredQuestionSelection() {}

    public record Request(int version, QuizRevision revision, SectionPolicyResolution policy,
                          List<QuestionSelection.Item> eligibleItems, List<UUID> selectedItemIds,
                          List<SectionQuota> sectionQuotas, List<UUID> excludedItemIds) {
        public Request {
            eligibleItems = snapshot(eligibleItems);
            selectedItemIds = snapshot(selectedItemIds);
            sectionQuotas = snapshot(sectionQuotas);
            excludedItemIds = snapshot(excludedItemIds);
        }

        @Override
        public String toString() {
            return "StructuredQuestionSelection.Request[version=" + version + "]";
        }
    }

    /** Inclusive counts of revision item occurrences. Omit the rule for a section without a quota. */
    public record SectionQuota(UUID sectionId, int minimum, int maximum) {}

    public enum Violation {
        INVALID_INPUT,
        UNSUPPORTED_VALIDATION_VERSION,
        UNSUPPORTED_REVISION_FORMAT,
        UNSUPPORTED_POLICY_VERSION,
        POLICY_BINDING_MISMATCH,
        POLICY_PRECEDENCE_CONFLICT,
        INVALID_CANDIDATE,
        DUPLICATE_CANDIDATE,
        INELIGIBLE_ITEM,
        DUPLICATE_SELECTED_ITEM,
        INVALID_EXCLUSION,
        EXCLUDED_ITEM,
        INVALID_SECTION_QUOTA,
        SECTION_QUOTA_UNDERFLOW,
        SECTION_QUOTA_OVERFLOW,
        SPLIT_ATOMIC_CASE
    }

    /** One entry per violation category, in a fixed order, without bank or case membership. */
    public record Result(List<Violation> violations) {
        public Result { violations = List.copyOf(violations); }

        public boolean valid() { return violations.isEmpty(); }
    }

    public static Result validate(Request request) {
        if (request == null || request.revision() == null || request.policy() == null
                || request.eligibleItems() == null || request.selectedItemIds() == null
                || request.sectionQuotas() == null || request.excludedItemIds() == null) {
            return new Result(List.of(INVALID_INPUT));
        }
        if (request.version() != VERSION) {
            return new Result(List.of(UNSUPPORTED_VALIDATION_VERSION));
        }
        var revision = request.revision();
        if (!revision.flat() && !revision.structured()) {
            return new Result(List.of(UNSUPPORTED_REVISION_FORMAT));
        }
        var policy = request.policy();
        if (policy.version() != SectionPolicyResolution.VERSION) {
            return new Result(List.of(UNSUPPORTED_POLICY_VERSION));
        }
        var bindingFailure = policyBindingFailure(revision, policy);
        if (bindingFailure != null) {
            return new Result(List.of(bindingFailure));
        }

        var violations = EnumSet.noneOf(Violation.class);
        var positions = new HashMap<UUID, Integer>();
        revision.items().forEach(item -> positions.put(item.id(), item.authoredPosition()));
        var eligible = new HashSet<UUID>();
        for (var item : request.eligibleItems()) {
            if (item == null || !Objects.equals(positions.get(item.id()), item.authoredPosition())) {
                violations.add(INVALID_CANDIDATE);
            } else if (!eligible.add(item.id())) {
                violations.add(DUPLICATE_CANDIDATE);
            }
        }

        var excluded = new HashSet<>(request.excludedItemIds());
        if (!positions.keySet().containsAll(excluded)) {
            violations.add(INVALID_EXCLUSION);
        }
        var selected = new HashSet<UUID>();
        for (var id : request.selectedItemIds()) {
            if (!selected.add(id)) {
                violations.add(DUPLICATE_SELECTED_ITEM);
            }
            if (!eligible.contains(id)) {
                violations.add(INELIGIBLE_ITEM);
            }
            if (excluded.contains(id)) {
                violations.add(EXCLUDED_ITEM);
            }
        }

        var quotas = new HashMap<UUID, SectionQuota>();
        var duplicateQuotas = new HashSet<UUID>();
        for (var quota : request.sectionQuotas()) {
            if (quota == null || quota.sectionId() == null || quota.minimum() < 0 || quota.maximum() < quota.minimum()) {
                violations.add(INVALID_SECTION_QUOTA);
            } else if (quotas.putIfAbsent(quota.sectionId(), quota) != null) {
                duplicateQuotas.add(quota.sectionId());
                violations.add(INVALID_SECTION_QUOTA);
            }
        }
        duplicateQuotas.forEach(quotas::remove);
        for (var section : revision.sections()) {
            var quota = quotas.remove(section.id());
            if (quota != null) {
                long count = section.itemIds().stream().filter(selected::contains).count();
                if (count < quota.minimum()) violations.add(SECTION_QUOTA_UNDERFLOW);
                if (count > quota.maximum()) violations.add(SECTION_QUOTA_OVERFLOW);
            }
        }
        if (!quotas.isEmpty()) {
            violations.add(INVALID_SECTION_QUOTA);
        }
        for (var block : revision.caseBlocks()) {
            if (block.atomic()) {
                long count = block.itemIds().stream().filter(selected::contains).count();
                if (count != 0 && count != block.itemIds().size()) violations.add(SPLIT_ATOMIC_CASE);
            }
        }
        return new Result(new ArrayList<>(violations));
    }

    private static Violation policyBindingFailure(QuizRevision revision, SectionPolicyResolution policy) {
        var global = policy.global();
        if (!revision.id().equals(policy.revisionId()) || revision.schemaVersion() != policy.revisionVersion()
                || global == null || global.base() == null
                || !revision.id().equals(global.base().content().quizRevisionId())
                || revision.schemaVersion() != global.base().content().revisionSchemaVersion()
                || policy.sections().size() != revision.sections().size()) {
            return POLICY_BINDING_MISMATCH;
        }
        for (int index = 0; index < revision.sections().size(); index++) {
            var section = policy.sections().get(index);
            if (!revision.sections().get(index).id().equals(section.sectionId())) {
                return POLICY_BINDING_MISMATCH;
            }
        }
        return policy.hasConsistentPrecedence() ? null : POLICY_PRECEDENCE_CONFLICT;
    }

    // Keep malformed entries available for a typed rejection without depending on input iteration order.
    private static <T> List<T> snapshot(List<T> values) {
        return values == null ? null : Collections.unmodifiableList(new ArrayList<>(values));
    }
}
