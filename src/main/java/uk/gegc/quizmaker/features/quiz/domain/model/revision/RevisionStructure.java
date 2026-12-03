package uk.gegc.quizmaker.features.quiz.domain.model.revision;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/** Internal author-side structure view, not participant delivery or reconstructed legacy history. */
public record RevisionStructure(Provenance provenance, UUID revisionId, List<Section> sections, List<CaseBlock> caseBlocks) {
    public RevisionStructure(Provenance provenance, UUID revisionId, List<Section> sections) {
        this(provenance, revisionId, sections, List.of());
    }
    public enum Provenance { LEGACY, IMPLICIT_FLAT, EXPLICIT }
    public record Section(UUID id, int schemaVersion, int authoredPosition, boolean implicit,
                          String title, String instructions, List<UUID> itemIds) {
        public Section { itemIds = List.copyOf(itemIds); }
        @Override public String toString() { return "StructureSection[implicit=" + implicit + "]"; }
    }

    /** Safe structure only; author-side stimulus references and question payloads are intentionally absent. */
    public record CaseBlock(UUID id, int schemaVersion, UUID sectionId, int authoredPosition,
                            boolean atomic, List<UUID> itemIds) {
        public CaseBlock { itemIds = List.copyOf(itemIds); }
    }

    public RevisionStructure { sections = List.copyOf(sections); caseBlocks = List.copyOf(caseBlocks); }

    public static RevisionStructure legacy() { return new RevisionStructure(Provenance.LEGACY, null, List.of()); }

    public static RevisionStructure from(QuizRevision revision) {
        if (revision.scenarioGraph() != null)
            throw new RevisionIntegrityException(RevisionIntegrityException.Reason.UNSUPPORTED_VERSION);
        return from(revision.id(), revision.items().stream().map(QuizRevision.Item::id).toList(),
                revision.sections(), revision.caseBlocks());
    }

    public static RevisionStructure from(UUID revisionId, List<UUID> itemIds,
                                         List<RevisionSection> sections, List<RevisionCaseBlock> cases) {
        if (sections.isEmpty()) {
            // Bounded identity metadata only; never read/hash document or question content.
            UUID implicitId = UUID.nameUUIDFromBytes(("quizmaker:implicit-section:v1:" + revisionId)
                    .getBytes(StandardCharsets.UTF_8));
            return new RevisionStructure(Provenance.IMPLICIT_FLAT, revisionId, List.of(new Section(
                    implicitId, 1, 0, true, null, null, itemIds)));
        }
        return new RevisionStructure(Provenance.EXPLICIT, revisionId, sections.stream()
                .map(section -> new Section(section.id(), section.schemaVersion(), section.authoredPosition(), false,
                        section.title(), section.instructions(), section.itemIds())).toList(),
                cases.stream().map(block -> new CaseBlock(block.id(), block.schemaVersion(), block.sectionId(),
                        block.authoredPosition(), block.atomic(), block.itemIds())).toList());
    }

    @Override public String toString() { return "RevisionStructure[provenance=" + provenance + "]"; }
}
