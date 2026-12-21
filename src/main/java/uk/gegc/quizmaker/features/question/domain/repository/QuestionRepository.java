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

    @Query(value = """
            SELECT BIN_TO_UUID(id) AS questionId, difficulty, difficulty_scale_version AS scaleVersion, difficulty_grade AS grade
            FROM questions WHERE id IN (:ids) AND is_deleted=FALSE ORDER BY id FOR UPDATE
            """, nativeQuery = true)
    List<LockedDifficulty> lockDifficulty(@Param("ids") List<byte[]> ids);

    interface LockedDifficulty {
        String getQuestionId();
        String getDifficulty();
        String getScaleVersion();
        Integer getGrade();
    }
}
