package uk.gegc.quizmaker.features.attempt.infra.repository;

import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptViewRouteRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcAttemptViewRouteRepository implements AttemptViewRouteRepository {
    private final NamedParameterJdbcTemplate jdbc;
    public JdbcAttemptViewRouteRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public Route classify(UUID attemptId, UUID trustedUserId) {
        try {
            return readRoute(attemptId, trustedUserId);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override public boolean isPreparedSection(UUID attemptId, UUID trustedUserId) {
        try {
            return !jdbc.query("""
                    SELECT 1 FROM attempt_section_start_binding b
                    JOIN attempt_trace_stream t ON t.attempt_id=b.attempt_id
                    JOIN attempt_form_structure f ON f.form_id=t.form_id AND f.revision_id=b.revision_id
                    WHERE b.attempt_id=UUID_TO_BIN(:id) AND b.user_id=UUID_TO_BIN(:user) AND b.schema_version=1
                    """, Map.of("id", attemptId.toString(), "user", trustedUserId.toString()), (row, index) -> true).isEmpty();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private Route readRoute(UUID attemptId, UUID trustedUserId) {
        var parameters = Map.of("id", attemptId.toString(), "user", trustedUserId.toString());
        // This nonlocking probe cannot wait on a foreign attempt and disclose its existence via BUSY.
        // Legacy data keeps its existing snapshot semantics; target access uses #537 current reads.
        var route = jdbc.queryForObject("""
                SELECT CASE
                  WHEN EXISTS (SELECT 1 FROM attempts WHERE id=UUID_TO_BIN(:id) AND user_id=UUID_TO_BIN(:user))
                    THEN 'LEGACY'
                  WHEN EXISTS (
                    SELECT 1 FROM attempt_participant_subject s
                    JOIN attempt_trace_stream t ON t.attempt_id=s.attempt_id
                    JOIN attempt_form f ON f.id=t.form_id
                    JOIN quiz_revisions r ON r.id=f.quiz_revision_id
                    WHERE s.user_id=UUID_TO_BIN(:user) AND s.attempt_id=UUID_TO_BIN(:id) AND r.schema_version IN (2,3)
                  ) THEN 'SECTIONED'
                  ELSE 'POLICY_DRIVEN'
                END
                """, parameters, (row, index) -> Route.valueOf(row.getString(1)));
        if (route != Route.LEGACY) return route;
        // Never interpret incomplete, unknown-version or ambiguous target evidence as a legacy fallback.
        // Current reads also detect target roots committed after a caller's old RR snapshot.
        for (String table : java.util.List.of("attempt_participant_subject", "attempt_lifecycle_state", "attempt_trace_stream")) {
            if (!jdbc.query("SELECT 1 FROM " + table + " WHERE attempt_id=UUID_TO_BIN(:id) FOR SHARE",
                    parameters, (row, index) -> true).isEmpty())
                return Route.MIXED_AUTHORITY;
        }
        return route;
    }
}
