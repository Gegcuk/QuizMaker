package uk.gegc.quizmaker.features.assignment.infra.repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAttemptAdjustmentService.Command;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAttemptAdjustmentService.Result;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentAttemptAdjustmentRepository;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.CORRUPT;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;

@Repository
public class JdbcAssignmentAttemptAdjustmentRepository implements AssignmentAttemptAdjustmentRepository {
    private final JdbcTemplate sql;

    public JdbcAssignmentAttemptAdjustmentRepository(JdbcTemplate sql) { this.sql = sql; }

    @Override public Optional<Saved> receipt(UUID assignment, UUID actor, UUID commandId) {
        return sql.query("""
                SELECT BIN_TO_UUID(a.id) id,BIN_TO_UUID(a.learner_id) learner,a.expected_version,a.amount,
                       BIN_TO_UUID(a.restored_attempt_id) restored,a.incident_reference,a.reason,
                       a.remaining_attempts,a.schema_version
                FROM formal_attempt_adjustment_keys k
                LEFT JOIN formal_attempt_adjustments a ON a.id=k.id AND a.assignment_id=k.assignment_id
                    AND a.learner_id=k.learner_id AND a.actor_id=k.actor_id AND a.command_id=k.command_id
                WHERE k.assignment_id=UUID_TO_BIN(?) AND k.actor_id=UUID_TO_BIN(?) AND k.command_id=UUID_TO_BIN(?)
                """, (row, index) -> {
            require(row.getString("id") != null && row.getInt("schema_version") == 1, CORRUPT);
            return new Saved(new Command(assignment, uuid(row.getString("learner")), commandId,
                    row.getLong("expected_version"), row.getLong("amount"), uuid(row.getString("restored")),
                    row.getString("incident_reference"), row.getString("reason"), true),
                    new Result(uuid(row.getString("id")), row.getLong("remaining_attempts")));
        }, assignment.toString(), actor.toString(), commandId.toString()).stream().findFirst();
    }

    @Override public Optional<UUID> boundStartPublication(UUID assignment, UUID learner, UUID attempt) {
        return sql.query("""
                SELECT BIN_TO_UUID(assignment_version_id) FROM attempt_assignment_start_binding
                WHERE attempt_id=UUID_TO_BIN(?) AND assignment_id=UUID_TO_BIN(?) AND formal_participant_id=UUID_TO_BIN(?)
                """, (row, index) -> uuid(row.getString(1)), attempt.toString(), assignment.toString(), learner.toString())
                .stream().findFirst();
    }

    @Override public void record(Saved saved, UUID actor, UUID publication, UUID restoredPublication, Instant recordedAt) {
        var command = saved.command();
        require(sql.update("""
                INSERT INTO formal_attempt_adjustments
                    (id,assignment_id,publication_id,learner_id,actor_id,command_id,schema_version,expected_version,
                     amount,restored_attempt_id,restored_publication_id,incident_reference,reason,recorded_at,remaining_attempts)
                VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),1,?,?,
                        UUID_TO_BIN(?),UUID_TO_BIN(?),?,?,?,?)
                """, statement -> {
            // Bind private incident and reason values without Spring's parameter trace logger.
            statement.setString(1, saved.result().adjustmentId().toString());
            statement.setString(2, command.assignmentId().toString());
            statement.setString(3, publication.toString());
            statement.setString(4, command.learnerId().toString());
            statement.setString(5, actor.toString());
            statement.setString(6, command.commandId().toString());
            statement.setLong(7, command.expectedVersion());
            statement.setLong(8, command.amount());
            statement.setString(9, text(command.restoredAttemptId()));
            statement.setString(10, text(restoredPublication));
            statement.setString(11, command.incidentReference());
            statement.setString(12, command.reason());
            statement.setObject(13, LocalDateTime.ofInstant(recordedAt, ZoneOffset.UTC));
            statement.setLong(14, saved.result().remainingAttempts());
        }) == 1, CORRUPT);
    }

    @Override public void freezeTerms(UUID assignment, UUID publication) {
        String id = assignment.toString();
        if (Boolean.TRUE.equals(sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM assignment_attempt_policy_freezes WHERE assignment_id=UUID_TO_BIN(?))
                """, Boolean.class, id))) return;

        sql.update("""
                INSERT INTO assignment_attempt_policy_freezes (assignment_id,assignment_version_id)
                VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?))
                ON DUPLICATE KEY UPDATE assignment_id=assignment_attempt_policy_freezes.assignment_id
                """, id, publication.toString());
    }

    private static UUID uuid(String value) { return value == null ? null : UUID.fromString(value); }
    private static String text(UUID value) { return value == null ? null : value.toString(); }
}
