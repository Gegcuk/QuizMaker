package uk.gegc.quizmaker.features.question.domain.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.question.domain.model.Question;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@Repository
public interface QuestionRepository extends JpaRepository<Question, UUID> {

    @Query("SELECT q FROM Question q JOIN q.quizId quiz WHERE quiz.id = :quizId AND q.id IN :ids")
    List<Question> findBatchQuestions(@Param("quizId") UUID quizId, @Param("ids") List<UUID> ids);
    Page<Question> findAllByQuizId_Id(UUID quizId, Pageable page);
    
    Page<Question> findAllByQuizId_IdIn(List<UUID> quizIds, Pageable page);
    
    // Methods for validating question-quiz membership from Question side
    boolean existsByIdAndQuizId_Id(UUID questionId, UUID quizId);
    
    long countByQuizId_Id(UUID quizId);

    /**
     * Batch fetch question counts for multiple quizzes to avoid N+1 queries.
     * Returns a list of Object arrays where [0] = quizId (UUID), [1] = count (Long).
     * Queries from Quiz entity's perspective for efficiency.
     */
    @Query("""
            SELECT q.id, COUNT(qq.id)
            FROM Quiz q
            LEFT JOIN q.questions qq
            WHERE q.id IN :quizIds
            GROUP BY q.id
            """)
    List<Object[]> countQuestionsForQuizzes(@Param("quizIds") List<UUID> quizIds);
    
    List<Question> findAllByQuizId_IdOrderById(UUID quizId);
    @Query("""
            SELECT receipt.copyId FROM QuestionCopyCommandRecord receipt
            WHERE receipt.copyId IN :ids AND receipt.completed = true AND receipt.operation = 'COPY'
            """)
    Set<UUID> findCopiedQuestionIds(@Param("ids") List<UUID> ids);

    @Query("SELECT DISTINCT q FROM Question q LEFT JOIN FETCH q.tags WHERE q.id IN :ids")
    List<Question> fetchTags(@Param("ids") List<UUID> ids);

    @Query("""
            SELECT DISTINCT q FROM Question q
            LEFT JOIN FETCH q.quizId quiz
            LEFT JOIN FETCH quiz.creator
            LEFT JOIN FETCH quiz.category
            WHERE q.id IN :ids
            """)
    List<Question> fetchQuizzes(@Param("ids") List<UUID> ids);

    String IMPORT_STATE = """
            SELECT BIN_TO_UUID(q.id) AS questionId, q.difficulty, q.difficulty_scale_version AS scaleVersion,
                   q.difficulty_grade AS grade, BIN_TO_UUID(a.owner_id) AS confirmedOwner
            FROM questions q
            LEFT JOIN question_source_authorities a ON a.question_id=q.id AND a.owner_id=q.source_owner_id
            WHERE q.id IN (:ids) AND q.is_deleted=FALSE ORDER BY q.id
            """;

    String IMPORT_QUIZ_OWNERS = """
            SELECT BIN_TO_UUID(m.question_id) AS questionId, BIN_TO_UUID(q.creator_id) AS quizOwner
            FROM quiz_questions m JOIN quizzes q ON q.quiz_id=m.quiz_id
            WHERE m.question_id IN (:ids) AND q.is_deleted=FALSE ORDER BY m.question_id, m.quiz_id
            """;

    @Query(value = IMPORT_STATE, nativeQuery = true)
    List<ImportState> readImportState(@Param("ids") List<byte[]> ids);

    @Query(value = IMPORT_STATE + " FOR UPDATE", nativeQuery = true)
    List<ImportState> lockImportState(@Param("ids") List<byte[]> ids);

    @Query(value = IMPORT_QUIZ_OWNERS, nativeQuery = true)
    List<ImportQuizOwner> readImportQuizOwners(@Param("ids") List<byte[]> ids);

    @Query(value = IMPORT_QUIZ_OWNERS + " FOR SHARE", nativeQuery = true)
    List<ImportQuizOwner> lockImportQuizOwners(@Param("ids") List<byte[]> ids);

    String HASH_IMPORT_QUESTIONS = """
            SELECT BIN_TO_UUID(q.id) AS questionId, q.type AS questionType, q.difficulty, q.difficulty_grade AS grade,
                   q.question AS prompt, q.content, q.hint, q.explanation, q.attachment_url AS attachmentUrl,
                   BIN_TO_UUID(q.attachment_asset_id) AS attachmentAssetId
            FROM quiz_questions m JOIN questions q ON m.question_id=q.id
            WHERE m.quiz_id=UUID_TO_BIN(:quizId) AND q.is_deleted=FALSE ORDER BY q.id
            """;

    @Query(value = HASH_IMPORT_QUESTIONS, nativeQuery = true)
    List<HashImportQuestion> readHashImportQuestions(@Param("quizId") String quizId);

    @Query(value = HASH_IMPORT_QUESTIONS + " FOR SHARE", nativeQuery = true)
    List<HashImportQuestion> lockHashImportQuestions(@Param("quizId") String quizId);

    @Query(value = """
            SELECT COUNT(*) FROM questions q JOIN question_source_authorities a
              ON a.question_id=q.id AND a.owner_id=q.source_owner_id
            WHERE q.id=UUID_TO_BIN(:questionId) AND a.owner_id=UUID_TO_BIN(:actorId) AND q.is_deleted=FALSE
              AND NOT EXISTS (
                  SELECT 1 FROM quiz_questions m JOIN quizzes z ON z.quiz_id=m.quiz_id
                  WHERE m.question_id=q.id AND z.is_deleted=FALSE
              )
            """, nativeQuery = true)
    long countConfirmedDetachedOwner(@Param("questionId") String questionId, @Param("actorId") String actorId);

    interface ImportState {
        String getQuestionId();
        String getDifficulty();
        String getScaleVersion();
        Integer getGrade();
        String getConfirmedOwner();
    }

    interface ImportQuizOwner {
        String getQuestionId();
        String getQuizOwner();
    }

    interface HashImportQuestion {
        String getQuestionId();
        String getQuestionType();
        String getDifficulty();
        Integer getGrade();
        String getPrompt();
        String getContent();
        String getHint();
        String getExplanation();
        String getAttachmentUrl();
        String getAttachmentAssetId();
    }
}
