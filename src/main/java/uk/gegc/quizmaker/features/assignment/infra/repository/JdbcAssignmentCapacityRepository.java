package uk.gegc.quizmaker.features.assignment.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentCapacityRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.util.UUID;
import java.util.function.Supplier;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.CAPACITY_UNAVAILABLE;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;

@Repository
public class JdbcAssignmentCapacityRepository implements AssignmentCapacityRepository {
    private final NamedParameterJdbcTemplate sql;

    public JdbcAssignmentCapacityRepository(NamedParameterJdbcTemplate sql) {
        this.sql = sql;
    }

    @Override
    public boolean hasSeat(UUID assignmentId, UUID participantId) {
        return safe(() -> !sql.query("""
                SELECT 1 FROM assignment_capacity_seat
                WHERE assignment_id=UUID_TO_BIN(:assignment) AND participant_id=UUID_TO_BIN(:participant)
                """, seat(assignmentId, participantId), (rs, row) -> 1).isEmpty());
    }

    @Override
    public void lock(UUID assignmentId) {
        safe(() -> sql.update("""
                INSERT INTO assignment_capacity_state(assignment_id,occupied)
                SELECT UUID_TO_BIN(:assignment), CASE WHEN EXISTS (
                    SELECT 1 FROM attempt_assignment_start_binding WHERE assignment_id=UUID_TO_BIN(:assignment)
                ) THEN NULL ELSE 0 END
                ON DUPLICATE KEY UPDATE assignment_id=assignment_capacity_state.assignment_id
                """, assignment(assignmentId)));
    }

    @Override
    public long occupied(UUID assignmentId) {
        return safe(() -> {
            var params = assignment(assignmentId);
            var values = sql.query("""
                    SELECT occupied FROM assignment_capacity_state WHERE assignment_id=UUID_TO_BIN(:assignment) FOR UPDATE
                    """, params, (rs, row) -> rs.getObject("occupied", Long.class));
            require(values.size() == 1 && values.get(0) != null, CAPACITY_UNAVAILABLE);
            return values.get(0);
        });
    }

    @Override
    public void admit(UUID assignmentId, UUID participantId, UUID overageAttemptId) {
        safe(() -> {
            sql.update("""
                    INSERT INTO assignment_capacity_seat(assignment_id,participant_id,overage_attempt_id)
                    VALUES (UUID_TO_BIN(:assignment),UUID_TO_BIN(:participant),UUID_TO_BIN(:overage))
                    """, seat(assignmentId, participantId)
                    .addValue("overage", overageAttemptId == null ? null : PrivateSqlText.of(overageAttemptId.toString())));
            require(sql.update("""
                    UPDATE assignment_capacity_state SET occupied=occupied+1
                    WHERE assignment_id=UUID_TO_BIN(:assignment) AND occupied IS NOT NULL
                    """, assignment(assignmentId)) == 1, CAPACITY_UNAVAILABLE);
            return null;
        });
    }

    @Override
    public boolean wasOverage(UUID assignmentId, UUID participantId, UUID attemptId) {
        return safe(() -> {
            var values = sql.query("""
                    SELECT overage_attempt_id <=> UUID_TO_BIN(:attempt) AS overage
                    FROM assignment_capacity_seat
                    WHERE assignment_id=UUID_TO_BIN(:assignment) AND participant_id=UUID_TO_BIN(:participant)
                    """, seat(assignmentId, participantId).addValue("attempt", PrivateSqlText.of(attemptId.toString())),
                    (rs, row) -> rs.getBoolean("overage"));
            require(values.size() == 1, CAPACITY_UNAVAILABLE);
            return values.get(0);
        });
    }

    private static MapSqlParameterSource assignment(UUID id) {
        return new MapSqlParameterSource("assignment", PrivateSqlText.of(id.toString()));
    }

    private static MapSqlParameterSource seat(UUID assignment, UUID participant) {
        return assignment(assignment).addValue("participant", PrivateSqlText.of(participant.toString()));
    }

    private static <T> T safe(Supplier<T> work) {
        try { return work.get(); }
        catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
        catch (IllegalArgumentException failure) { throw new AssignmentPublicationException(CAPACITY_UNAVAILABLE); }
    }
}
