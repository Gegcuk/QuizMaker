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
                          CandidatePool candidates, SelectedItems selection, Constraints constraints) {
        @Override
        public String toString() {
            return "StructuredQuestionSelection.Request[version=" + version + "]";
        }
    }

    /** The revision that produced the data, captured before composing a validation request. */
    public record RevisionBinding(UUID revisionId, int schemaVersion) {
        public static RevisionBinding from(QuizRevision source) {
            return new RevisionBinding(source.id(), source.schemaVersion());
        }
    }

    public record CandidatePool(RevisionBinding source, List<QuestionSelection.Item> items) {
        public CandidatePool { items = snapshot(items); }

        public static CandidatePool from(QuestionSelection.Input input) {
            return new CandidatePool(new RevisionBinding(input.quizRevisionId(), input.revisionSchemaVersion()),
                    input.eligibleItems());
        }

        @Override
        public String toString() { return "StructuredQuestionSelection.CandidatePool"; }
    }

    public record SelectedItems(RevisionBinding source, List<UUID> itemIds) {
        public SelectedItems { itemIds = snapshot(itemIds); }

        public static SelectedItems from(QuestionSelection.Result result) {
            var evidence = result.evidence();
            return new SelectedItems(new RevisionBinding(evidence.quizRevisionId(), evidence.revisionSchemaVersion()),
                    result.itemIds());
        }

        @Override
        public String toString() { return "StructuredQuestionSelection.SelectedItems"; }
    }

    public record Constraints(RevisionBinding source, List<SectionQuota> quotas, List<UUID> excludedItemIds) {
        public Constraints {
            quotas = snapshot(quotas);
            excludedItemIds = snapshot(excludedItemIds);
        }

        @Override
        public String toString() { return "StructuredQuestionSelection.Constraints"; }
    }

    /** Inclusive counts of revision item occurrences. Omit the rule for a section without a quota. */
    public record SectionQuota(UUID sectionId, int minimum, int maximum) {}

    public enum Violation {
        INVALID_INPUT,
        UNSUPPORTED_VALIDATION_VERSION,
        UNSUPPORTED_REVISION_FORMAT,
        POLICY_BINDING_MISMATCH,
        POLICY_PRECEDENCE_CONFLICT,
        CANDIDATE_REVISION_MISMATCH,
        SELECTION_REVISION_MISMATCH,
        CONSTRAINT_REVISION_MISMATCH,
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
                || request.candidates() == null || request.candidates().items() == null
                || request.selection() == null || request.selection().itemIds() == null
                || request.constraints() == null || request.constraints().quotas() == null
                || request.constraints().excludedItemIds() == null) {
            return new Result(List.of(INVALID_INPUT));
        }
        if (request.version() != VERSION) {
            return new Result(List.of(UNSUPPORTED_VALIDATION_VERSION));
        }
        var revision = request.revision();
        if (!revision.flat() && !revision.structured()) {
            return new Result(List.of(UNSUPPORTED_REVISION_FORMAT));
        }
        var violations = EnumSet.noneOf(Violation.class);
        var target = RevisionBinding.from(revision);
        if (!target.equals(request.candidates().source())) violations.add(CANDIDATE_REVISION_MISMATCH);
        if (!target.equals(request.selection().source())) violations.add(SELECTION_REVISION_MISMATCH);
        if (!target.equals(request.constraints().source())) violations.add(CONSTRAINT_REVISION_MISMATCH);
        if (!violations.isEmpty()) {
            return new Result(new ArrayList<>(violations));
        }
        var bindingFailure = policyBindingFailure(revision, request.policy());
        if (bindingFailure != null) {
            return new Result(List.of(bindingFailure));
        }

        var positions = new HashMap<UUID, Integer>();
        revision.items().forEach(item -> positions.put(item.id(), item.authoredPosition()));
        var eligible = new HashSet<UUID>();
        for (var item : request.candidates().items()) {
            if (item == null || !Objects.equals(positions.get(item.id()), item.authoredPosition())) {
                violations.add(INVALID_CANDIDATE);
            } else if (!eligible.add(item.id())) {
                violations.add(DUPLICATE_CANDIDATE);
            }
        }

        var excluded = new HashSet<>(request.constraints().excludedItemIds());
        if (!positions.keySet().containsAll(excluded)) {
            violations.add(INVALID_EXCLUSION);
        }
        var selected = new HashSet<UUID>();
        for (var id : request.selection().itemIds()) {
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
        for (var quota : request.constraints().quotas()) {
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
