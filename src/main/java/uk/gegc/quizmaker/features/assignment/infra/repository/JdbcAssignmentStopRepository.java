package uk.gegc.quizmaker.features.assignment.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentStop.*;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentStopRepository;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.CONFLICT;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.CORRUPT;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;

@Repository
public class JdbcAssignmentStopRepository implements AssignmentStopRepository {
    private final NamedParameterJdbcTemplate sql;

    public JdbcAssignmentStopRepository(NamedParameterJdbcTemplate sql) { this.sql = sql; }

    @Override public Receipt reserve(Reservation reservation) {
        var command = reservation.command();
        var params = key(command, reservation.actor())
                .addValue("id", privateId(reservation.id())).addValue("publication", privateId(reservation.publicationId()))
                .addValue("fingerprint", PrivateSqlText.of(reservation.fingerprint()))
                .addValue("operation", command.operation().name())
                .addValue("reason", command.reason() == null ? null : command.reason().name())
                .addValue("resumes", privateId(reservation.resumesId()))
                .addValue("version", reservation.resultVersion()).addValue("at", Timestamp.from(reservation.recordedAt()));
        sql.update("""
                INSERT INTO assignment_stop_commands(id,assignment_id,publication_id,actor_id,command_id,
                  fingerprint,operation,reason_code,result_version,recorded_at,resumes_id)
                VALUES(UUID_TO_BIN(:id),UUID_TO_BIN(:assignment),UUID_TO_BIN(:publication),UUID_TO_BIN(:actor),
                  UUID_TO_BIN(:command),:fingerprint,:operation,:reason,:version,:at,UUID_TO_BIN(:resumes))
                ON DUPLICATE KEY UPDATE id=assignment_stop_commands.id
                """, params);
        return lock(command, reservation.actor()).orElseThrow(() -> new AssignmentPublicationException(CONFLICT));
    }

    @Override public Optional<Receipt> lock(Command command, UUID actor) {
        return lockReceipt("""
                assignment_id=UUID_TO_BIN(:assignment) AND actor_id=UUID_TO_BIN(:actor)
                  AND command_id=UUID_TO_BIN(:command)
                """, key(command, actor));
    }

    @Override public Optional<Receipt> lockBulk(UUID assignmentId) {
        return lockReceipt("bulk_assignment_id=UUID_TO_BIN(:assignment)", assignment(assignmentId));
    }

    private Optional<Receipt> lockReceipt(String condition, MapSqlParameterSource params) {
        return sql.query("""
                SELECT BIN_TO_UUID(id) id,fingerprint,BIN_TO_UUID(publication_id) publication_id,
                       BIN_TO_UUID(resumes_id) resumes_id,BIN_TO_UUID(last_attempt_id) last_attempt_id,
                       result_version,complete,cancelled_count,skipped_count
                FROM assignment_stop_commands WHERE
                """ + condition + " FOR UPDATE", params, (row, index) ->
                new Receipt(uuid(row, "id"), row.getString("fingerprint"), uuid(row, "publication_id"),
                        uuid(row, "resumes_id"), uuid(row, "last_attempt_id"),
                        new Outcome(row.getLong("result_version"), row.getBoolean("complete"), row.getLong("cancelled_count"),
                                row.getLong("skipped_count")))).stream().findFirst();
    }

    @Override public void revoke(UUID assignmentId, long version, Instant at) {
        require(sql.update("""
                UPDATE assignment_publication_heads SET row_version=row_version+1, revoked_at=COALESCE(revoked_at,:at)
                WHERE assignment_id=UUID_TO_BIN(:assignment) AND row_version=:version
                """, assignment(assignmentId).addValue("version", version).addValue("at", Timestamp.from(at))) == 1, CORRUPT);
    }

    @Override public Optional<BoundAttempt> attempt(UUID assignmentId, UUID attemptId) {
        return binding(" AND attempt_id=UUID_TO_BIN(:attempt)", assignment(assignmentId).addValue("attempt", privateId(attemptId)));
    }

    @Override public Optional<BoundAttempt> nextAttempt(UUID assignmentId, UUID after) {
        var params = assignment(assignmentId);
        String filter = "";
        if (after != null) {
            filter = " AND attempt_id>UUID_TO_BIN(:after)";
            params.addValue("after", privateId(after));
        }
        return binding(filter + " ORDER BY attempt_id LIMIT 1", params);
    }

    private Optional<BoundAttempt> binding(String filter, MapSqlParameterSource params) {
        return sql.query("""
                SELECT BIN_TO_UUID(attempt_id) attempt_id,BIN_TO_UUID(assignment_version_id) publication_id
                FROM attempt_assignment_start_binding WHERE assignment_id=UUID_TO_BIN(:assignment)
                """ + filter, params, (row, index) -> new BoundAttempt(
                uuid(row, "attempt_id"), uuid(row, "publication_id"))).stream().findFirst();
    }

    @Override public Optional<ExecutionTrace.Scope> traceScope(UUID attemptId) {
        return sql.query("""
                SELECT BIN_TO_UUID(policy_snapshot_id) policy_id,BIN_TO_UUID(form_id) form_id
                FROM attempt_trace_stream WHERE attempt_id=UUID_TO_BIN(:attempt) AND schema_version=1
                """, new MapSqlParameterSource("attempt", privateId(attemptId)),
                (row, index) -> new ExecutionTrace.Scope(attemptId, uuid(row, "policy_id"), uuid(row, "form_id")))
                .stream().findFirst();
    }

    @Override public void recordAttempt(UUID stopId, UUID assignmentId, BoundAttempt attempt, long stateVersion, UUID auditId) {
        sql.update("""
                INSERT INTO assignment_stop_attempts(stop_id,assignment_id,publication_id,attempt_id,cancelled,state_version,audit_id)
                VALUES(UUID_TO_BIN(:stop),UUID_TO_BIN(:assignment),UUID_TO_BIN(:publication),UUID_TO_BIN(:attempt),
                  :cancelled,:version,UUID_TO_BIN(:audit))
                """, assignment(assignmentId).addValue("stop", privateId(stopId))
                .addValue("publication", privateId(attempt.publicationId())).addValue("attempt", privateId(attempt.attemptId()))
                .addValue("cancelled", auditId != null).addValue("version", stateVersion).addValue("audit", privateId(auditId)));
    }

    @Override public void saveProgress(UUID stopId, UUID lastAttemptId, Outcome outcome) {
        require(sql.update("""
                UPDATE assignment_stop_commands SET last_attempt_id=UUID_TO_BIN(:last),
                  cancelled_count=:cancelled,skipped_count=:skipped,complete=:complete
                WHERE id=UUID_TO_BIN(:id) AND resumes_id IS NULL AND complete=FALSE
                """, new MapSqlParameterSource("id", privateId(stopId)).addValue("last", privateId(lastAttemptId))
                .addValue("cancelled", outcome.cancelledCount()).addValue("skipped", outcome.skippedCount())
                .addValue("complete", outcome.complete())) == 1, CORRUPT);
    }

    private static MapSqlParameterSource key(Command command, UUID actor) {
        return assignment(command.assignmentId()).addValue("actor", privateId(actor)).addValue("command", privateId(command.commandId()));
    }

    private static MapSqlParameterSource assignment(UUID id) { return new MapSqlParameterSource("assignment", privateId(id)); }
    private static Object privateId(UUID id) { return id == null ? null : PrivateSqlText.of(id.toString()); }
    private static UUID uuid(ResultSet row, String name) throws SQLException {
        String id = row.getString(name);
        return id == null ? null : UUID.fromString(id);
    }
}
