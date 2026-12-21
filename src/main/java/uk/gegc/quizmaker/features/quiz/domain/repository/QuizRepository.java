package uk.gegc.quizmaker.features.quiz.domain.repository;

import jakarta.persistence.LockModeType;
import jakarta.persistence.criteria.JoinType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.quiz.domain.model.Quiz;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizStatus;
import uk.gegc.quizmaker.features.quiz.domain.model.Visibility;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface QuizRepository extends JpaRepository<Quiz, UUID>, JpaSpecificationExecutor<Quiz> {

    default Page<UUID> findPageIds(Specification<Quiz> specification, Pageable pageable) {
        Specification<Quiz> pageSpecification = (root, query, builder) -> {
            if (query != null && Quiz.class.equals(query.getResultType())) {
                // MySQL requires DISTINCT sort columns in SELECT, including to-one properties.
                // These joins do not multiply parent rows; tags remain a separate batch fetch.
                root.fetch("category", JoinType.LEFT);
                root.fetch("creator", JoinType.LEFT);
            }
            return specification == null ? null : specification.toPredicate(root, query, builder);
        };
        return findBy(pageSpecification, query -> query.page(pageable)).map(Quiz::getId);
    }

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select q from Quiz q where q.id = :quizId and q.creator.id = :ownerId")
    Optional<Quiz> findOwnedByIdForUpdate(@Param("quizId") UUID quizId, @Param("ownerId") UUID ownerId);

    @Query("""
              SELECT q
              FROM Quiz q
              LEFT JOIN FETCH q.tags
              WHERE q.id = :id AND q.isDeleted = false
            """)
    Optional<Quiz> findByIdWithTags(@Param("id") UUID id);

    @Query("""
              SELECT q
              FROM Quiz q
              LEFT JOIN FETCH q.questions
              WHERE q.id = :id AND q.isDeleted = false
            """)
    Optional<Quiz> findByIdWithQuestions(@Param("id") UUID id);

    @Query("""
              SELECT q
              FROM Quiz q
              LEFT JOIN FETCH q.tags
              LEFT JOIN FETCH q.questions
              WHERE q.id = :id AND q.isDeleted = false
            """)
    Optional<Quiz> findByIdWithTagsAndQuestions(@Param("id") UUID id);

    String IMPORT_SCOPE = """
            SELECT BIN_TO_UUID(quiz_id) AS quizId, BIN_TO_UUID(creator_id) AS ownerId,
                   is_deleted AS deleted, version
            FROM quizzes FORCE INDEX (PRIMARY) WHERE quiz_id IN (:ids) ORDER BY quiz_id
            """;

    @Query(value = IMPORT_SCOPE, nativeQuery = true)
    List<ImportScope> readImportScope(@Param("ids") List<byte[]> ids);

    @Query(value = IMPORT_SCOPE + " FOR UPDATE", nativeQuery = true)
    List<ImportScope> lockImportScope(@Param("ids") List<byte[]> ids);

    interface ImportScope {
        String getQuizId();
        String getOwnerId();
        boolean getDeleted();
        Integer getVersion();
    }

    @Query("""
              SELECT q
              FROM Quiz q
              LEFT JOIN FETCH q.tags
              LEFT JOIN FETCH q.questions
              WHERE q.creator.id = :creatorId AND q.importContentHash = :importContentHash AND q.isDeleted = false
            """)
    Optional<Quiz> findByCreatorIdAndImportContentHashWithTagsAndQuestions(@Param("creatorId") UUID creatorId,
                                                                          @Param("importContentHash") String importContentHash);

    Page<Quiz> findAllByVisibility(Visibility visibility, Pageable pageable);

    Page<Quiz> findAllByVisibilityAndStatus(Visibility visibility, QuizStatus status, Pageable pageable);

    List<Quiz> findAllByStatusOrderByCreatedAtDesc(QuizStatus status);

    List<Quiz> findByCreatorId(UUID creatorId);
    boolean existsByCreatorIdAndTitle(UUID creatorId, String title);

    @EntityGraph(attributePaths = {"creator", "category", "tags"})
    List<Quiz> findByIdIn(Collection<UUID> ids);

    /**
     * Override Specification-based findAll to eagerly fetch small associations used in DTO mapping
     * to avoid N+1 queries on list endpoints.
     */
    @Override
    @EntityGraph(attributePaths = {"creator", "category", "tags"})
    Page<Quiz> findAll(Specification<Quiz> spec, Pageable pageable);
}
