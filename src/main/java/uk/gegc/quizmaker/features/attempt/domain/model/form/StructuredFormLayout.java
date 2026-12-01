package uk.gegc.quizmaker.features.attempt.domain.model.form;

import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.form.FormMaterializationException.Reason.INPUT_MISMATCH;
import static uk.gegc.quizmaker.features.attempt.domain.model.form.FormMaterializationException.require;

/** Immutable structure references. Case stimulus, titles, instructions and question content are absent. */
public record StructuredFormLayout(UUID formId, UUID revisionId, UUID policyId, List<Section> sections,
                                   List<CaseBlock> cases, List<Membership> members) {
    public static final int VERSION = 1;

    public StructuredFormLayout {
        sections = List.copyOf(sections);
        cases = List.copyOf(cases);
        members = List.copyOf(members);
    }

    public record Section(UUID sourceId) {}

    public record CaseBlock(UUID sourceId, UUID sectionId) {}

    /** List order is section membership order. A case can have a different member order. */
    public record Membership(UUID formItemId, UUID sourceItemId, UUID sectionId, UUID caseId, Integer casePosition) {}

    /** The caller has already validated the selection and the captured policy against this revision. */
    public static StructuredFormLayout capture(FixedForm form, QuizRevision revision, UUID policyId) {
        var selected = new HashMap<UUID, FixedForm.Item>();
        form.items().forEach(item -> selected.put(item.sourceItemId(), item));
        var cases = new ArrayList<CaseBlock>();
        var caseMembers = new HashMap<UUID, CaseMembership>();
        for (var block : revision.caseBlocks()) {
            var selectedMembers = block.itemIds().stream().filter(selected::containsKey).toList();
            if (selectedMembers.isEmpty()) continue;
            cases.add(new CaseBlock(block.id(), block.sectionId()));
            for (int index = 0; index < selectedMembers.size(); index++) {
                caseMembers.put(selectedMembers.get(index), new CaseMembership(block.id(), index));
            }
        }
        var sections = new ArrayList<Section>();
        var members = new ArrayList<Membership>();
        for (var section : revision.sections()) {
            var selectedMembers = section.itemIds().stream().filter(selected::containsKey).toList();
            if (selectedMembers.isEmpty()) continue;
            sections.add(new Section(section.id()));
            for (var sourceId : selectedMembers) {
                var block = caseMembers.get(sourceId);
                members.add(new Membership(selected.get(sourceId).id(), sourceId, section.id(),
                        block == null ? null : block.id(), block == null ? null : block.position()));
            }
        }
        require(members.stream().map(Membership::formItemId).toList()
                .equals(form.items().stream().map(FixedForm.Item::id).toList()), INPUT_MISMATCH);
        return new StructuredFormLayout(form.id(), revision.id(), policyId, sections, cases, members);
    }

    private record CaseMembership(UUID id, int position) {}
}
