package uk.gegc.quizmaker.features.result.infra.repository;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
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
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcPublicPracticeResultWorkRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override public List<Pending> pending(int limit, Cursor after) {
        var parameters = new MapSqlParameterSource("lim", limit);
        String seek = "";
        if (after != null) {
            seek = " AND (i.created_at > :at OR (i.created_at = :at AND i.submission_id > UUID_TO_BIN(:id)))";
            parameters.addValue("at", LocalDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC))
                    .addValue("id", after.submissionId().toString());
        }
        try {
            return jdbc.query("""
                    SELECT BIN_TO_UUID(i.submission_id) AS submission_id, i.created_at, r.id IS NULL AS needs_grade
                    FROM attempt_finalization_intent i
                    JOIN attempt_start_binding b ON b.attempt_id=i.attempt_id AND b.public_practice=TRUE
                    LEFT JOIN attempt_automatic_result r ON r.submission_id=i.submission_id
                    LEFT JOIN attempt_result_release p ON p.result_id=r.id
                    WHERE p.id IS NULL
                    """ + seek + " ORDER BY i.created_at, i.submission_id LIMIT :lim", parameters, (row, index) ->
                    new Pending(new Cursor(row.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                            UUID.fromString(row.getString("submission_id"))), row.getBoolean("needs_grade")));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
