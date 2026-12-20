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
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.PERSISTENCE_UNAVAILABLE;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcAssignedActivityNoticeRepository implements AssignedActivityNoticeRepository {
    private record Row(UUID id, UUID attempt, long startVersion) { }

    private final NamedParameterJdbcTemplate sql;

    public JdbcAssignedActivityNoticeRepository(NamedParameterJdbcTemplate sql) { this.sql = sql; }

    @Override public UUID issue(UUID assignmentVersion, UUID participant, Instant at) {
        try {
            var existing = find(assignmentVersion, participant, "");
            if (existing.isPresent()) return existing.orElseThrow().id();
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
            return find(assignmentVersion, participant, " FOR UPDATE").map(row -> {
                if (row.attempt() == null) return new Notice(row.id(), null);
                var start = sql.query("""
                        SELECT BIN_TO_UUID(t.form_id) FROM attempt_trace_stream t
                        JOIN attempt_assignment_start_binding b ON b.attempt_id=t.attempt_id
                        JOIN attempt_ungraded_activity u ON u.attempt_id=t.attempt_id AND u.form_id=t.form_id
                        WHERE t.attempt_id=UUID_TO_BIN(:attempt) AND b.assignment_version_id=UUID_TO_BIN(:version)
                          AND u.response_retention='COMPLETION_ONLY_NO_RESPONSE_RETENTION' AND u.privacy_notice_presented
                        """, Map.of("attempt", value(row.attempt()), "version", value(assignmentVersion)),
                        (rs, index) -> new Acknowledgement(1, row.attempt(), UUID.fromString(rs.getString(1)), row.startVersion()))
                        .stream().findFirst().orElseThrow(() -> new AttemptStartException(PERSISTENCE_UNAVAILABLE));
                return new Notice(row.id(), start);
            });
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    @Override public boolean bind(UUID noticeId, Acknowledgement start) {
        try {
            return sql.update("""
                    UPDATE attempt_assigned_activity_notice n
                    JOIN attempt_assignment_start_binding b ON b.assignment_version_id=n.assignment_version_id
                        AND b.attempt_id=UUID_TO_BIN(:attempt)
                    SET n.attempt_id=b.attempt_id, n.start_state_version=:stateVersion
                    WHERE n.id=UUID_TO_BIN(:id) AND n.attempt_id IS NULL
                    """, Map.of("id", value(noticeId), "attempt", value(start.attemptId()),
                    "stateVersion", start.stateVersion())) == 1;
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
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
