package uk.gegc.quizmaker.features.question.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionBulkDeleteRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

@Repository
public class JdbcQuestionBulkDeleteRepository implements QuestionBulkDeleteRepository {
    private final NamedParameterJdbcTemplate sql;

    public JdbcQuestionBulkDeleteRepository(NamedParameterJdbcTemplate sql) {
        this.sql = sql;
    }

    @Override
    public List<UUID> ownedQuestions(List<UUID> questionIds, UUID ownerId, boolean lock) {
        return safely(() -> sql.query("""
                SELECT BIN_TO_UUID(q.id) FROM questions q
                JOIN question_source_authorities a ON a.question_id=q.id AND a.owner_id=q.source_owner_id
                WHERE q.id IN (:ids) AND q.is_deleted=FALSE AND a.owner_id=:owner ORDER BY q.id
                """ + (lock ? " FOR UPDATE" : ""), Map.of("ids", binary(questionIds), "owner", binary(ownerId)),
                (rs, row) -> UUID.fromString(rs.getString(1))));
    }

    @Override
    public List<Membership> memberships(List<UUID> questionIds) {
        return safely(() -> sql.query("""
                SELECT BIN_TO_UUID(quiz_id), BIN_TO_UUID(question_id)
                FROM quiz_questions WHERE question_id IN (:ids) ORDER BY quiz_id, question_id
                """, ids(questionIds), (rs, row) -> new Membership(UUID.fromString(rs.getString(1)), UUID.fromString(rs.getString(2)))));
    }

    @Override
    public List<Quiz> lockQuizzes(List<UUID> quizIds) {
        if (quizIds.isEmpty()) return List.of();
        return safely(() -> sql.query("""
                SELECT BIN_TO_UUID(creator_id), status='DRAFT' AND COALESCE(locked_for_review,FALSE)=FALSE
                FROM quizzes
                WHERE quiz_id IN (:ids) AND is_deleted=FALSE ORDER BY quiz_id FOR UPDATE
                """, ids(quizIds), (rs, row) -> {
            String owner = rs.getString(1);
            return new Quiz(owner == null ? null : UUID.fromString(owner), rs.getBoolean(2));
        }));
    }

    @Override
    public boolean hasQuizHistory(List<UUID> quizIds) {
        if (quizIds.isEmpty()) return false;
        return safely(() -> Boolean.TRUE.equals(sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM attempts WHERE quiz_id IN (:ids))
                    OR EXISTS(SELECT 1 FROM quiz_publications WHERE quiz_id IN (:ids))
                    OR EXISTS(SELECT 1 FROM quiz_revisions r JOIN quiz_scenario_publication_keys p ON p.quiz_revision_id=r.id
                        WHERE r.quiz_id IN (:ids))
                """, ids(quizIds), Boolean.class)));
    }

    @Override
    public boolean hasQuestionHistory(List<UUID> questionIds) {
        return safely(() -> Boolean.TRUE.equals(sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM answers WHERE question_id IN (:ids))
                    OR EXISTS(SELECT 1 FROM question_revisions q
                        JOIN quiz_revision_items i ON i.question_revision_id=q.id
                        WHERE q.question_id IN (:ids)
                          AND (EXISTS(SELECT 1 FROM quiz_publications p WHERE p.revision_id=i.quiz_revision_id)
                            OR EXISTS(SELECT 1 FROM quiz_scenario_publication_keys p WHERE p.quiz_revision_id=i.quiz_revision_id)))
                """, ids(questionIds), Boolean.class)));
    }

    @Override
    public int markDeleted(List<UUID> questionIds) {
        return safely(() -> sql.update("""
                UPDATE questions SET is_deleted=TRUE, deleted_at=CURRENT_TIMESTAMP
                WHERE id IN (:ids) AND is_deleted=FALSE
                """, ids(questionIds)));
    }

    private static Map<String, ?> ids(List<UUID> ids) {
        return Map.of("ids", binary(ids));
    }

    private static List<byte[]> binary(List<UUID> ids) {
        return ids.stream().map(JdbcQuestionBulkDeleteRepository::binary).toList();
    }

    private static byte[] binary(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    private static <T> T safely(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
