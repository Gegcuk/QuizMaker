package uk.gegc.quizmaker.features.quiz.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import uk.gegc.quizmaker.features.question.api.dto.DifficultyLevelView;
import uk.gegc.quizmaker.features.quiz.application.QuizSectionAuthoring.AuthorRevision;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Schema(name = "AuthorQuizRevisionStructure", requiredProperties = {"quizId", "revisionId", "revisionSchemaVersion", "sections"})
public record AuthorQuizRevisionStructure(UUID quizId, UUID revisionId, int revisionSchemaVersion, List<Section> sections) {
    public static AuthorQuizRevisionStructure from(AuthorRevision revision) {
        var structure = revision.structure();
        var casesBySection = structure.caseBlocks().stream().collect(Collectors.groupingBy(block -> block.sectionId()));
        return new AuthorQuizRevisionStructure(revision.quizId(), structure.revisionId(), revision.revisionSchemaVersion(),
                structure.sections().stream().map(section -> new Section(section.id(), section.authoredPosition(), section.implicit(),
                        section.title(), section.instructions(), section.itemIds().stream()
                                .map(id -> {
                                    var question = revision.questionRevisions().get(id);
                                    return new Item(id, question.revisionId(),
                                            DifficultyLevelView.from(question.difficulty(), question.difficultyLevel()));
                                }).toList(),
                        casesBySection.getOrDefault(section.id(), List.of()).stream().map(block -> {
                            var passage = revision.passages().get(block.id());
                            return new Case(block.id(), block.authoredPosition(), block.atomic(), block.itemIds(),
                                    passage.version(), passage.text());
                        }).toList())).toList());
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "AuthorQuizSection", requiredProperties = {"sectionId", "position", "implicit", "items", "cases"})
    public record Section(UUID sectionId, @Schema(minimum = "0") int position, boolean implicit,
                          String title, String instructions, List<Item> items, List<Case> cases) {
        @Override public String toString() { return "AuthorQuizSection[redacted]"; }
    }

    @Schema(name = "AuthorQuizSectionItem", requiredProperties = {"itemId", "questionRevisionId", "difficultyLevel"})
    public record Item(UUID itemId, UUID questionRevisionId, DifficultyLevelView difficultyLevel) { }

    @Schema(name = "AuthorQuizCase", requiredProperties = {"caseId", "position", "atomic", "itemIds", "textVersion", "text"})
    public record Case(UUID caseId, @Schema(minimum = "0") int position, boolean atomic, List<UUID> itemIds,
                       @Schema(minimum = "1") int textVersion, String text) {
        @Override public String toString() { return "AuthorQuizCase[redacted]"; }
    }

    @Override public String toString() { return "AuthorQuizRevisionStructure[redacted]"; }
}
