package uk.gegc.quizmaker.features.quiz.domain.repository;

import uk.gegc.quizmaker.features.question.domain.model.contract.QuestionContractBinding;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.AuthorQuestion;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.Binding;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionStructure;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Internal persistence port for an already authorized publication caller. Owner IDs are trusted
 * server context, never request authorization. There is deliberately no update/delete operation.
 */
public interface QuizRevisionRepository {
    /** Inserts the complete aggregate atomically, including the chosen layout and its immutable evidence. */
    void insert(QuizRevision revision);

    /** Serializes publication by revision ID, validating a new graph or comparing an exact replay. */
    ScenarioPublication publishScenario(QuizRevision revision);

    record ScenarioPublication(QuizRevision revision, boolean replayed) { }

    /** Exact immutable items already authorized by a section-delivery caller in its RC transaction. */
    Map<UUID, SectionQuestion> findSectionQuestions(UUID ownerId, UUID quizRevisionId, Set<UUID> sourceItemIds);

    record SectionQuestion(QuestionRevision question, QuestionContractBinding binding) { }

    /** A single bound item from a published flat revision already authorized by Live. */
    Optional<BoundQuestion> findLiveResponseQuestion(UUID revisionId, UUID itemId);

    record BoundQuestion(QuestionRevision question, QuestionContractBinding binding) { }

    List<QuizRevision> findByIds(UUID ownerId, Collection<UUID> revisionIds);

    /** Exact author structure after authorization, without question or option payloads. */
    Optional<AuthorLayout> findAuthorLayout(UUID quizId, UUID ownerId, UUID revisionId);

    record AuthorLayout(int schemaVersion, RevisionStructure structure, Map<UUID, AuthorQuestion> questionRevisions,
                        Set<Binding> bindings) { }

    /** Single-question reads for callers that already established current source authority. */
    boolean containsPublishedQuestion(UUID questionId, UUID questionRevisionId);
    Optional<QuestionRevision> findPublishedQuestion(UUID questionId, UUID questionRevisionId);

    /** Inserts an author-only fork. It is not a quiz item or an executable scoring binding. */
    void insertRubricQuestion(QuestionRevision revision);

    /**
     * Current read of the entire immutable aggregate, joining the caller's transaction.
     * Callers needing exclusive question-contract locks must declare that scope first,
     * before this method takes shared locks on the question rows.
     */
    Optional<QuizRevision> findByIdForShare(UUID ownerId, UUID revisionId);

    default Optional<QuizRevision> findById(UUID ownerId, UUID revisionId) {
        return findByIds(ownerId, List.of(revisionId)).stream().findFirst();
    }
}
