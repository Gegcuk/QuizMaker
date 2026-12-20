package uk.gegc.quizmaker.features.attempt.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.SqlValue;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Acknowledgement;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import uk.gegc.quizmaker.features.attempt.domain.repository.AssignedActivityNoticeRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.PERSISTENCE_UNAVAILABLE;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.require;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcAssignedActivityNoticeRepository implements AssignedActivityNoticeRepository {
    private record Row(UUID id, UUID attempt, long startVersion) { }

    private final NamedParameterJdbcTemplate sql;

    public JdbcAssignedActivityNoticeRepository(NamedParameterJdbcTemplate sql) { this.sql = sql; }

    @Override public UUID issue(UUID assignmentVersion, UUID participant, Instant at) {
        try {
            var existing = find(assignmentVersion, participant, "").orElse(null);
            var committed = boundAttempt(assignmentVersion, participant);
            if (committed != null) {
                // The first read might have preceded a successful start. Validate the now-immutable notice.
                return find(assignmentVersion, participant, "").filter(row -> committed.equals(row.attempt()))
                        .orElseThrow(() -> new AttemptStartException(PERSISTENCE_UNAVAILABLE)).id();
            }
            if (existing != null) {
                require(existing.attempt() == null, PERSISTENCE_UNAVAILABLE);
                return existing.id();
            }
            sql.update("""
                    INSERT INTO attempt_assigned_activity_notice(id, assignment_version_id, participant_id, presented_at)
                    VALUES(UUID_TO_BIN(:id), UUID_TO_BIN(:version), UUID_TO_BIN(:participant), :at)
                    ON DUPLICATE KEY UPDATE id=id
                    """, Map.of("id", value(UUID.randomUUID()), "version", value(assignmentVersion),
                    "participant", value(participant), "at", Timestamp.from(at)));
            return find(assignmentVersion, participant, "").orElseThrow(() -> new AttemptStartException(PERSISTENCE_UNAVAILABLE)).id();
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    @Override public Optional<Notice> lock(UUID assignmentVersion, UUID participant) {
        try {
            // Take an exclusive lock only on a pending entrant. A start can commit while a
            // waiter queries that row, in which case the waiter reads the bound notice under a shared lock.
            var locked = find(assignmentVersion, participant, "").map(observed -> {
                var pending = observed.attempt() == null
                        ? find(assignmentVersion, participant, " AND attempt_id IS NULL FOR UPDATE") : Optional.<Row>empty();
                return pending.or(() -> find(assignmentVersion, participant, " FOR SHARE"))
                        .orElseThrow(() -> new AttemptStartException(PERSISTENCE_UNAVAILABLE));
            });
            var committed = boundAttempt(assignmentVersion, participant);
            require(Objects.equals(committed, locked.map(Row::attempt).orElse(null)), PERSISTENCE_UNAVAILABLE);
            return locked.map(row -> {
                if (row.attempt() == null) return new Notice(row.id(), null);
                // Participant commands lock lifecycle before reserving their receipt. Match that order
                // on recovery, including when an exact replay will lock an existing receipt entry.
                var start = sql.query("""
                        SELECT BIN_TO_UUID(t.form_id) FROM attempt_trace_stream t
                        JOIN attempt_assignment_start_binding b ON b.attempt_id=t.attempt_id
                        JOIN attempt_ungraded_activity u ON u.attempt_id=t.attempt_id AND u.form_id=t.form_id
                        JOIN attempt_lifecycle_state l ON l.attempt_id=t.attempt_id
                        WHERE t.attempt_id=UUID_TO_BIN(:attempt) AND b.assignment_version_id=UUID_TO_BIN(:version)
                          AND u.response_retention='COMPLETION_ONLY_NO_RESPONSE_RETENTION' AND u.privacy_notice_presented
                        FOR SHARE OF l
                        """, Map.of("attempt", value(row.attempt()), "version", value(assignmentVersion)),
                        (rs, index) -> new Acknowledgement(1, row.attempt(), UUID.fromString(rs.getString(1)), row.startVersion()))
                        .stream().findFirst().orElseThrow(() -> new AttemptStartException(PERSISTENCE_UNAVAILABLE));
                return new Notice(row.id(), start);
            });
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    @Override public boolean bind(UUID noticeId, Acknowledgement start) {
        try {
            var args = Map.of("id", value(noticeId), "attempt", value(start.attemptId()), "stateVersion", start.stateVersion());
            int entrants = sql.update("""
                    INSERT INTO attempt_assigned_activity_entrant (assignment_version_id, participant_id, attempt_id)
                    SELECT n.assignment_version_id, n.participant_id, b.attempt_id
                    FROM attempt_assigned_activity_notice n
                    JOIN attempt_assignment_start_binding b ON b.assignment_version_id=n.assignment_version_id
                        AND b.attempt_id=UUID_TO_BIN(:attempt)
                    JOIN attempt_participant_subject s ON s.attempt_id=b.attempt_id AND s.user_id=n.participant_id
                    WHERE n.id=UUID_TO_BIN(:id) AND n.attempt_id IS NULL
                    """, args);
            require(entrants == 1, PERSISTENCE_UNAVAILABLE);
            return sql.update("""
                    UPDATE attempt_assigned_activity_notice n
                    JOIN attempt_assigned_activity_entrant e ON e.assignment_version_id=n.assignment_version_id
                        AND e.attempt_id=UUID_TO_BIN(:attempt) AND e.participant_id=n.participant_id
                    SET n.attempt_id=e.attempt_id, n.start_state_version=:stateVersion
                    WHERE n.id=UUID_TO_BIN(:id) AND n.attempt_id IS NULL
                    """, args) == 1;
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    private UUID boundAttempt(UUID assignmentVersion, UUID participant) {
        var args = Map.of("version", value(assignmentVersion), "participant", value(participant));
        var entrant = sql.query("""
                SELECT BIN_TO_UUID(e.attempt_id), e.assignment_version_id=b.assignment_version_id AS exact_version
                FROM attempt_assigned_activity_entrant e JOIN attempt_assignment_start_binding b ON b.attempt_id=e.attempt_id
                WHERE e.assignment_version_id=UUID_TO_BIN(:version) AND e.participant_id=UUID_TO_BIN(:participant)
                """, args, (rs, index) -> {
                    require(rs.getBoolean("exact_version"), PERSISTENCE_UNAVAILABLE);
                    return UUID.fromString(rs.getString(1));
                }).stream().findFirst();
        if (entrant.isPresent()) return entrant.orElseThrow();
        // Read both records together on the fallback. At RC a normal start can commit between
        // the indexed probe and this read, whereas a partial restore can leave only the binding.
        return sql.query("""
                SELECT BIN_TO_UUID(b.attempt_id), e.attempt_id=b.attempt_id AS exact_binding
                FROM attempt_assignment_start_binding b
                JOIN attempt_participant_subject s ON s.attempt_id=b.attempt_id
                LEFT JOIN attempt_assigned_activity_entrant e ON e.assignment_version_id=b.assignment_version_id
                    AND e.participant_id=s.user_id
                WHERE b.assignment_version_id=UUID_TO_BIN(:version)
                  AND s.user_id=UUID_TO_BIN(:participant)
                LIMIT 2
                """, args, (rs, index) -> {
                    require(rs.getBoolean("exact_binding"), PERSISTENCE_UNAVAILABLE);
                    return UUID.fromString(rs.getString(1));
                }).stream().findFirst().orElse(null);
    }

    private Optional<Row> find(UUID assignmentVersion, UUID participant, String lock) {
        return sql.query("""
                SELECT BIN_TO_UUID(id), BIN_TO_UUID(attempt_id), start_state_version
                FROM attempt_assigned_activity_notice
                WHERE assignment_version_id=UUID_TO_BIN(:version) AND participant_id=UUID_TO_BIN(:participant)
                """ + lock, Map.of("version", value(assignmentVersion), "participant", value(participant)), (rs, index) -> {
            var attempt = rs.getString(2);
            return new Row(UUID.fromString(rs.getString(1)), attempt == null ? null : UUID.fromString(attempt), rs.getLong(3));
        }).stream().findFirst();
    }

    private static SqlValue value(UUID id) { return PrivateSqlText.of(id.toString()); }
}
