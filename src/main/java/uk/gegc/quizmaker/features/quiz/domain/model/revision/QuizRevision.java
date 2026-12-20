package uk.gegc.quizmaker.features.quiz.domain.model.revision;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/** Stored delivery content. Publication, current pointers and attempt binding are separate use cases. */
public record QuizRevision(
        UUID id, UUID quizId, UUID ownerId, int schemaVersion, String title, String description,
        Instant createdAt, List<Item> items, List<RevisionSection> sections, List<RevisionCaseBlock> caseBlocks,
        ScenarioGraph scenarioGraph
) {
    public static final int SCENARIO_FORMAT = 4;

    public QuizRevision(UUID id, UUID quizId, UUID ownerId, int schemaVersion, String title, String description,
                        Instant createdAt, List<Item> items, List<RevisionSection> sections,
                        List<RevisionCaseBlock> caseBlocks) {
        this(id, quizId, ownerId, linearVersion(schemaVersion), title, description, createdAt, items, sections, caseBlocks, null);
    }

    /** The section-only format remains unchanged; cases require explicit format 3. */
    public QuizRevision(UUID id, UUID quizId, UUID ownerId, int schemaVersion, String title, String description,
                        Instant createdAt, List<Item> items, List<RevisionSection> sections) {
        this(id, quizId, ownerId, schemaVersion, title, description, createdAt, items, sections, List.of());
    }
    /** Existing callers create the original flat format only. Structured content must be explicit. */
    public QuizRevision(UUID id, UUID quizId, UUID ownerId, int schemaVersion, String title, String description,
                        Instant createdAt, List<Item> items) {
        this(id, quizId, ownerId, flatVersion(schemaVersion), title, description, createdAt, items, List.of());
    }

    public QuizRevision {
        RevisionValues.require(id != null && quizId != null && ownerId != null);
        if (schemaVersion != 1 && schemaVersion != 2 && schemaVersion != 3 && schemaVersion != SCENARIO_FORMAT)
            throw new RevisionIntegrityException(RevisionIntegrityException.Reason.UNSUPPORTED_VERSION);
        boolean sectioned = schemaVersion == 2 || schemaVersion == 3;
        RevisionValues.require((schemaVersion == SCENARIO_FORMAT) == (scenarioGraph != null));
        title = RevisionValues.text(title, 100, true);
        description = RevisionValues.text(description, 1000, false);
        createdAt = RevisionValues.timestamp(createdAt);
        RevisionValues.require(items != null && items.stream().allMatch(item -> item != null));
        var ids = new HashSet<UUID>();
        var positions = new HashSet<Integer>();
        var questions = new HashMap<UUID, QuestionRevision>();
        items.forEach(item -> {
            RevisionValues.require(ids.add(item.id()) && positions.add(item.authoredPosition()));
            RevisionValues.require(!item.question().routingChoice() || scenarioGraph != null);
            QuestionRevision previous = questions.putIfAbsent(item.question().id(), item.question());
            RevisionValues.require(previous == null || previous.equals(item.question()));
        });
        items = items.stream().sorted(Comparator.comparingInt(Item::authoredPosition)).toList();
        RevisionValues.require(sections != null && sections.stream().allMatch(section -> section != null)
                && (sectioned == !sections.isEmpty()));
        var sectionIds = new HashSet<UUID>();
        var sectionPositions = new HashSet<Integer>();
        sections.forEach(section -> RevisionValues.require(sectionIds.add(section.id())
                && sectionPositions.add(section.authoredPosition())));
        sections = sections.stream().sorted(Comparator.comparingInt(RevisionSection::authoredPosition)).toList();
        // Exactly one binding per item, in the same total order. No hidden reordering or partial partition.
        if (sectioned) RevisionValues.require(sections.stream().flatMap(section -> section.itemIds().stream())
                .toList().equals(items.stream().map(Item::id).toList()));
        RevisionValues.require(caseBlocks != null && caseBlocks.stream().allMatch(block -> block != null)
                && (schemaVersion == 3 ? !caseBlocks.isEmpty() : caseBlocks.isEmpty()));
        var bySection = new HashMap<UUID, RevisionSection>();
        sections.forEach(section -> bySection.put(section.id(), section));
        var sectionMembers = new HashMap<UUID, HashSet<UUID>>();
        sections.forEach(section -> sectionMembers.put(section.id(), new HashSet<>(section.itemIds())));
        var blockIds = new HashSet<UUID>();
        var blockPositions = new HashMap<UUID, HashSet<Integer>>();
        var boundItems = new HashSet<UUID>();
        caseBlocks.forEach(block -> {
            var section = bySection.get(block.sectionId());
            RevisionValues.require(blockIds.add(block.id()) && section != null
                    && blockPositions.computeIfAbsent(block.sectionId(), ignored -> new HashSet<>()).add(block.authoredPosition()));
            var members = sectionMembers.get(block.sectionId());
            block.itemIds().forEach(item -> RevisionValues.require(members.contains(item) && boundItems.add(item)));
        });
        caseBlocks = caseBlocks.stream().sorted(Comparator
                .comparingInt((RevisionCaseBlock block) -> bySection.get(block.sectionId()).authoredPosition())
                .thenComparingInt(RevisionCaseBlock::authoredPosition)).toList();
        if (scenarioGraph != null) {
            RevisionValues.require(scenarioGraph.nodes().stream()
                    .filter(node -> node.type() == ScenarioGraph.NodeType.ITEM)
                    .allMatch(node -> ids.contains(node.itemId())));
        }
    }

    public boolean structured() { return schemaVersion == 2 || schemaVersion == 3; }

    public boolean flat() { return schemaVersion == 1; }

    private static int linearVersion(int schemaVersion) {
        if (schemaVersion == SCENARIO_FORMAT)
            throw new RevisionIntegrityException(RevisionIntegrityException.Reason.UNSUPPORTED_VERSION);
        return schemaVersion;
    }

    private static int flatVersion(int version) { RevisionValues.version(version); return version; }

    public record Item(UUID id, int authoredPosition, QuestionRevision question) {
        public Item {
            RevisionValues.require(id != null && authoredPosition >= 0 && question != null);
        }
    }
}
