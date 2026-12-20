package uk.gegc.quizmaker.features.quiz.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPracticeSourceRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.util.*;
import java.util.function.Supplier;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcQuizPracticeSourceRepository implements QuizPracticeSourceRepository {
    private final NamedParameterJdbcTemplate sql;
    public JdbcQuizPracticeSourceRepository(NamedParameterJdbcTemplate sql) { this.sql = sql; }

    @Override public boolean lockActiveUser(UUID id) {
        return !safe(() -> sql.query("""
                SELECT user_id FROM users WHERE user_id=UUID_TO_BIN(:id)
                  AND is_active=TRUE AND is_deleted=FALSE AND username <> 'anonymous' FOR SHARE
                """, Map.of("id", id.toString()), (rs, row) -> rs.getBytes(1))).isEmpty();
    }
    @Override public Set<String> lockPermissions(UUID id) {
        return new HashSet<>(safe(() -> sql.query("""
                SELECT p.permission_name FROM user_roles ur
                JOIN role_permissions rp ON rp.role_id=ur.role_id
                JOIN permissions p ON p.permission_id=rp.permission_id
                WHERE ur.user_id=UUID_TO_BIN(:id) FOR SHARE
                """, Map.of("id", PrivateSqlText.of(id.toString())), (rs, row) -> rs.getString(1))));
    }
    @Override public Optional<Source> lockQuiz(UUID quizId) {
        // Publication takes the same quiz lock exclusively before changing its head. Locking reads
        // also avoid a stale REPEATABLE_READ snapshot when a caller performed earlier reads.
        var parameters = Map.of("id", quizId.toString());
        return safe(() -> sql.query("""
                SELECT BIN_TO_UUID(creator_id) owner_id, is_timer_enabled FROM quizzes
                WHERE quiz_id=UUID_TO_BIN(:id) AND is_deleted=FALSE FOR SHARE
                """, parameters, (rs, row) -> new Source(UUID.fromString(rs.getString(1)),
                (Boolean) rs.getObject(2), null, 0))).stream().findFirst();
    }
    @Override public Optional<Source> lockSource(UUID quizId) {
        var quiz = lockQuiz(quizId);
        if (quiz.isEmpty()) return Optional.empty();
        var head = safe(() -> sql.query("""
                SELECT BIN_TO_UUID(h.revision_id), h.publication_version FROM quiz_publication_heads h
                JOIN quiz_publications p ON p.revision_id=h.revision_id AND p.quiz_id=h.quiz_id
                JOIN quiz_revisions r ON r.id=h.revision_id
                WHERE h.quiz_id=UUID_TO_BIN(:id) AND r.owner_id=UUID_TO_BIN(:owner) FOR SHARE
                """, new org.springframework.jdbc.core.namedparam.MapSqlParameterSource("id", quizId.toString())
                .addValue("owner", quiz.get().ownerId().toString()), (rs, row) ->
                new Source(quiz.get().ownerId(), quiz.get().timerEnabled(), UUID.fromString(rs.getString(1)), rs.getLong(2))));
        return head.stream().findFirst();
    }

    @Override public Optional<RevisionSource> lockPublishedRevision(UUID revisionId) {
        return safe(() -> sql.query("""
                SELECT BIN_TO_UUID(q.quiz_id), BIN_TO_UUID(q.creator_id), r.title
                FROM quiz_publications p
                JOIN quiz_revisions r ON r.id=p.revision_id
                JOIN quizzes q ON q.quiz_id=p.quiz_id AND q.creator_id=r.owner_id
                WHERE p.revision_id=UUID_TO_BIN(:id) AND q.is_deleted=FALSE FOR SHARE
                """, Map.of("id", revisionId.toString()), (rs, row) ->
                new RevisionSource(UUID.fromString(rs.getString(1)), UUID.fromString(rs.getString(2)), rs.getString(3)))).stream().findFirst();
    }

    @Override public Optional<RevisionSource> lockPublishedScenario(UUID revisionId) {
        return safe(() -> sql.query("""
                SELECT BIN_TO_UUID(r.quiz_id), BIN_TO_UUID(r.owner_id), r.title
                FROM quiz_scenario_author_receipts a
                JOIN quiz_revisions r ON r.id=a.revision_id AND r.quiz_id=a.quiz_id
                JOIN quizzes q ON q.quiz_id=r.quiz_id AND q.creator_id=r.owner_id
                WHERE a.revision_id=UUID_TO_BIN(:id) AND r.schema_version=4 AND q.is_deleted=FALSE
                FOR SHARE
                """, Map.of("id", PrivateSqlText.of(revisionId.toString())), (rs, row) ->
                new RevisionSource(UUID.fromString(rs.getString(1)), UUID.fromString(rs.getString(2)), rs.getString(3)))).stream().findFirst();
    }

    @Override public boolean hasPublishedStructure(UUID revisionId, UUID flatRevisionId) {
        return Boolean.TRUE.equals(safe(() -> sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM quiz_case_content_publications WHERE quiz_revision_id=UUID_TO_BIN(:revision))
                  AND NOT EXISTS (
                    SELECT items.question_revision_id
                    FROM (
                      SELECT question_revision_id, 1 AS delta FROM quiz_revision_items WHERE quiz_revision_id=UUID_TO_BIN(:revision)
                      UNION ALL
                      SELECT question_revision_id, -1 AS delta FROM quiz_revision_items WHERE quiz_revision_id=UUID_TO_BIN(:flat)
                    ) items
                    GROUP BY items.question_revision_id HAVING SUM(items.delta) <> 0
                  )
                """, Map.of("revision", PrivateSqlText.of(revisionId.toString()),
                        "flat", PrivateSqlText.of(flatRevisionId.toString())), Boolean.class)));
    }

    @Override public boolean hasPublishedFlatContent(UUID quizId, UUID revisionId) {
        return Boolean.TRUE.equals(safe(() -> sql.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM quiz_publications p
                    JOIN quiz_revisions r ON r.id=p.revision_id AND r.quiz_id=p.quiz_id
                    JOIN quizzes q ON q.quiz_id=p.quiz_id AND q.creator_id=r.owner_id
                    WHERE p.quiz_id=UUID_TO_BIN(:quiz) AND p.revision_id=UUID_TO_BIN(:revision)
                      AND r.schema_version=1
                      AND EXISTS (SELECT 1 FROM quiz_revision_items i WHERE i.quiz_revision_id=r.id)
                )
                """, Map.of("quiz", quizId.toString(), "revision", revisionId.toString()), Boolean.class)));
    }

    @Override
    public Optional<PublishedItem> nextPublishedFlatItem(UUID quizId, UUID revisionId, int afterPosition) {
        return safe(() -> sql.query("""
                SELECT BIN_TO_UUID(i.id) AS id, i.authored_position
                FROM quiz_publications p
                JOIN quiz_revisions r ON r.id=p.revision_id AND r.quiz_id=p.quiz_id AND r.schema_version=1
                JOIN quiz_revision_items i ON i.quiz_revision_id=r.id
                WHERE p.quiz_id=UUID_TO_BIN(:quiz) AND p.revision_id=UUID_TO_BIN(:revision)
                  AND i.authored_position > :afterPosition
                ORDER BY i.authored_position
                LIMIT 1
                """, Map.of("quiz", quizId.toString(), "revision", revisionId.toString(),
                "afterPosition", afterPosition),
                (row, index) -> new PublishedItem(UUID.fromString(row.getString("id")),
                        row.getInt("authored_position")))).stream().findFirst();
    }

    private static <T> T safe(Supplier<T> query) {
        try {
            return query.get();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
