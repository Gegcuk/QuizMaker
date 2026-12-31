package uk.gegc.quizmaker.features.quiz.domain.model.revision;

import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.DifficultyLevel;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Immutable content, independent of the mutable authoring Question entity and grading registry. */
public record QuestionRevision(
        UUID id, UUID questionId, int schemaVersion, QuestionType type, Difficulty difficulty,
        String questionText, String content, String hint, String explanation,
        String attachmentUrl, UUID attachmentAssetId, Instant createdAt, List<Option> options,
        DifficultyLevel difficultyLevel, Set<UUID> topicIds
) {
    public static final int ROUTING_CHOICE_FORMAT = 2;

    public QuestionRevision(UUID id, UUID questionId, int schemaVersion, QuestionType type, Difficulty difficulty,
                            String questionText, String content, String hint, String explanation, String attachmentUrl,
                            UUID attachmentAssetId, Instant createdAt, List<Option> options) {
        this(id, questionId, schemaVersion, type, difficulty, questionText, content, hint, explanation,
                attachmentUrl, attachmentAssetId, createdAt, options, null);
    }

    public QuestionRevision(UUID id, UUID questionId, int schemaVersion, QuestionType type, Difficulty difficulty,
                            String questionText, String content, String hint, String explanation, String attachmentUrl,
                            UUID attachmentAssetId, Instant createdAt, List<Option> options, DifficultyLevel difficultyLevel) {
        this(id, questionId, schemaVersion, type, difficulty, questionText, content, hint, explanation, attachmentUrl,
                attachmentAssetId, createdAt, options, difficultyLevel, Set.of());
    }

    public QuestionRevision {
        RevisionValues.require(topicIds != null && topicIds.size() <= 50 && topicIds.stream().noneMatch(java.util.Objects::isNull));
        topicIds = Set.copyOf(topicIds);
        RevisionValues.require(id != null && questionId != null && type != null && difficulty != null);
        RevisionValues.require(difficultyLevel == null || difficultyLevel.legacyProjection() == difficulty);
        if (schemaVersion == ROUTING_CHOICE_FORMAT) {
            RevisionValues.require(type == QuestionType.MCQ_SINGLE && hint == null && explanation == null
                    && attachmentUrl == null && attachmentAssetId == null);
        } else RevisionValues.version(schemaVersion);
        questionText = RevisionValues.text(questionText, 1000, true);
        content = RevisionValues.json(content);
        hint = RevisionValues.text(hint, 500, false);
        explanation = RevisionValues.text(explanation, 2000, false);
        attachmentUrl = RevisionValues.text(attachmentUrl, 2048, false);
        createdAt = RevisionValues.timestamp(createdAt);
        RevisionValues.require(options != null && options.stream().allMatch(option -> option != null));
        var ids = new HashSet<UUID>();
        var keys = new HashSet<String>();
        var positions = new HashSet<Integer>();
        options.forEach(option -> RevisionValues.require(ids.add(option.id())
                && keys.add(option.sourceKey()) && positions.add(option.authoredPosition())));
        options = options.stream().sorted(Comparator.comparingInt(Option::authoredPosition)).toList();
    }

    public boolean routingChoice() { return schemaVersion == ROUTING_CHOICE_FORMAT; }

    /** The family adapter owns source-key interpretation; this layer never derives IDs from positions. */
    public record Option(UUID id, String sourceKey, int authoredPosition) {
        public Option {
            RevisionValues.require(id != null && authoredPosition >= 0);
            sourceKey = RevisionValues.text(sourceKey, 255, true);
        }
    }
}
