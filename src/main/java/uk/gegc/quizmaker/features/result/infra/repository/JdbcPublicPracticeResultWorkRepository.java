package uk.gegc.quizmaker.features.result.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.result.application.PublicPracticeResultWork.Cursor;
import uk.gegc.quizmaker.features.result.domain.repository.PublicPracticeResultWorkRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

@Repository
public class JdbcPublicPracticeResultWorkRepository implements PublicPracticeResultWorkRepository {
    private static final String PENDING_SCOPE = """
            FROM attempt_finalization_intent i
            LEFT JOIN attempt_start_binding b ON b.attempt_id=i.attempt_id AND b.public_practice=TRUE
            LEFT JOIN attempt_section_start_binding section ON section.attempt_id=i.attempt_id
            LEFT JOIN attempt_automatic_result r ON r.submission_id=i.submission_id
            LEFT JOIN attempt_result_release p ON p.result_id=r.id
            WHERE p.id IS NULL AND (b.attempt_id IS NOT NULL OR section.attempt_id IS NOT NULL)
            """;
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcPublicPracticeResultWorkRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override public Optional<Cursor> endOfPass() {
        try {
            return jdbc.query("SELECT BIN_TO_UUID(i.submission_id) AS submission_id, i.created_at " + PENDING_SCOPE
                    + " ORDER BY i.created_at DESC, i.submission_id DESC LIMIT 1", Map.of(),
                    (row, index) -> cursor(row)).stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override public List<Pending> pending(int limit, Cursor after, Cursor through) {
        var parameters = new MapSqlParameterSource("lim", limit)
                .addValue("throughAt", LocalDateTime.ofInstant(through.createdAt(), ZoneOffset.UTC))
                .addValue("throughId", through.submissionId().toString());
        String seek = "";
        if (after != null) {
            seek = " AND (i.created_at > :at OR (i.created_at = :at AND i.submission_id > UUID_TO_BIN(:id)))";
            parameters.addValue("at", LocalDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC))
                    .addValue("id", after.submissionId().toString());
        }
        try {
            return jdbc.query("""
                    SELECT BIN_TO_UUID(i.submission_id) AS submission_id, i.created_at, r.id IS NULL AS needs_grade
                    """ + PENDING_SCOPE + """
                     AND (i.created_at < :throughAt OR (i.created_at = :throughAt AND i.submission_id <= UUID_TO_BIN(:throughId)))
                    """ + seek + " ORDER BY i.created_at, i.submission_id LIMIT :lim", parameters,
                    (row, index) -> new Pending(cursor(row), row.getBoolean("needs_grade")));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private static Cursor cursor(ResultSet row) throws SQLException {
        return new Cursor(row.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                UUID.fromString(row.getString("submission_id")));
    }
}
