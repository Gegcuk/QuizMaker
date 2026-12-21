package uk.gegc.quizmaker.features.question.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.DifficultyLevel;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionBulkUpdateRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

@Repository
public class JdbcQuestionBulkUpdateRepository implements QuestionBulkUpdateRepository {
    private final NamedParameterJdbcTemplate sql;

    public JdbcQuestionBulkUpdateRepository(NamedParameterJdbcTemplate sql) {
        this.sql = sql;
    }

    @Override
    public List<UUID> memberships(UUID questionId, boolean lock) {
        return safely(() -> sql.query("""
                SELECT BIN_TO_UUID(quiz_id) FROM quiz_questions
                WHERE question_id=UUID_TO_BIN(:question) ORDER BY quiz_id
                """ + (lock ? " FOR SHARE" : ""), question(questionId),
                (rs, row) -> UUID.fromString(rs.getString(1))));
    }

    @Override
    public List<UUID> activeQuizOwners(List<UUID> quizIds, boolean lock) {
        if (quizIds.isEmpty()) return List.of();
        return safely(() -> sql.query("""
                SELECT BIN_TO_UUID(creator_id) FROM quizzes
                WHERE quiz_id IN (:ids) AND is_deleted=FALSE ORDER BY quiz_id
                """ + (lock ? " FOR SHARE" : ""), Map.of("ids", binary(quizIds)),
                (rs, row) -> UUID.fromString(rs.getString(1))));
    }

    @Override
    public Optional<Question> question(UUID questionId, boolean lock) {
        return safely(() -> sql.query("""
                SELECT BIN_TO_UUID(a.owner_id) owner_id, q.difficulty, q.difficulty_scale_version, q.difficulty_grade FROM questions q
                LEFT JOIN question_source_authorities a ON a.question_id=q.id AND a.owner_id=q.source_owner_id
                WHERE q.id=UUID_TO_BIN(:question) AND q.is_deleted=FALSE
                """ + (lock ? " FOR UPDATE" : ""), question(questionId), (rs, row) -> {
            String owner = rs.getString("owner_id");
            try {
                var difficulty = Difficulty.valueOf(rs.getString("difficulty"));
                return new Question(owner == null ? null : UUID.fromString(owner), difficulty,
                        DifficultyLevel.stored(difficulty, rs.getString("difficulty_scale_version"),
                                rs.getObject("difficulty_grade", Integer.class)));
            } catch (IllegalArgumentException failure) {
                throw new DataRetrievalFailureException("Question metadata is unavailable");
            }
        }).stream().findFirst());
    }

    @Override
    public boolean tagsExist(List<UUID> tagIds, boolean lock) {
        return tagIds.isEmpty() || safely(() -> sql.query("""
                SELECT tag_id FROM tags WHERE tag_id IN (:ids) ORDER BY tag_id
                """ + (lock ? " FOR SHARE" : ""), Map.of("ids", binary(tagIds)),
                (rs, row) -> rs.getBytes(1)).size() == tagIds.size());
    }

    @Override
    public int addMissingTags(UUID questionId, List<UUID> tagIds) {
        if (tagIds.isEmpty()) return 0;
        return safely(() -> sql.update("""
                INSERT INTO question_tags (question_id, tag_id)
                SELECT UUID_TO_BIN(:question), t.tag_id FROM tags t
                LEFT JOIN question_tags qt ON qt.question_id=UUID_TO_BIN(:question) AND qt.tag_id=t.tag_id
                WHERE t.tag_id IN (:ids) AND qt.question_id IS NULL
                """, Map.of("question", PrivateSqlText.of(questionId.toString()), "ids", binary(tagIds))));
    }

    @Override
    public void updateMetadata(UUID questionId, Difficulty difficulty, DifficultyLevel level) {
        safely(() -> sql.update("""
                UPDATE questions SET difficulty=:difficulty, difficulty_scale_version=:scale,
                    difficulty_grade=:grade, updated_at=CURRENT_TIMESTAMP
                WHERE id=UUID_TO_BIN(:question)
                """, new MapSqlParameterSource("question", PrivateSqlText.of(questionId.toString()))
                .addValue("difficulty", difficulty.name()).addValue("scale", level == null ? null : level.scaleVersion())
                .addValue("grade", level == null ? null : level.grade())));
    }

    private static Map<String, ?> question(UUID questionId) {
        return Map.of("question", PrivateSqlText.of(questionId.toString()));
    }

    private static List<byte[]> binary(List<UUID> ids) {
        return ids.stream().map(id -> ByteBuffer.allocate(16)
                .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array()).toList();
    }

    private static <T> T safely(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
