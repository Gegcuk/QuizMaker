package uk.gegc.quizmaker.features.attempt.infra.repository;

import org.springframework.dao.DataAccessException;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptSubmissionRepository;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcAttemptSubmissionRepository implements AttemptSubmissionRepository {
    private final NamedParameterJdbcTemplate jdbc;
    public JdbcAttemptSubmissionRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }
    @Override public void insert(Submission v) {
        try {
            jdbc.update("""
                    INSERT INTO attempt_submission (id,schema_version,attempt_id,form_id,policy_snapshot_id,
                        quiz_revision_id,command_id,state_version,accepted_count,unanswered_count,submitted_at,completion_cause)
                    VALUES (UUID_TO_BIN(:id),1,UUID_TO_BIN(:attempt),UUID_TO_BIN(:form),UUID_TO_BIN(:policy),
                        UUID_TO_BIN(:revision),UUID_TO_BIN(:command),:version,:accepted,:unanswered,:at,:cause)
                    """, parameters(v));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
    @Override public void enqueue(Submission v) {
        try {
            jdbc.update("DELETE FROM attempt_expiry_work WHERE attempt_id=UUID_TO_BIN(:attempt)", parameters(v));
            jdbc.update("""
                    INSERT INTO attempt_finalization_intent (submission_id,attempt_id,schema_version,created_at)
                    VALUES (UUID_TO_BIN(:id),UUID_TO_BIN(:attempt),1,:at)
                    """, parameters(v));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public boolean matchesVoluntaryReceipt(UUID commandId, UUID attemptId, UUID submissionId, long stateVersion) {
        try {
            return !jdbc.query("""
                    SELECT 1 FROM attempt_submission
                    WHERE id=UUID_TO_BIN(:submission) AND command_id=UUID_TO_BIN(:command)
                      AND attempt_id=UUID_TO_BIN(:attempt) AND state_version=:version
                      AND schema_version=1 AND completion_cause='VOLUNTARY'
                    """, new MapSqlParameterSource("submission", submissionId.toString())
                    .addValue("command", commandId.toString()).addValue("attempt", attemptId.toString())
                    .addValue("version", stateVersion), (row, index) -> true).isEmpty();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public boolean hasVoluntarySubmission(UUID attemptId, UUID formId, UUID quizRevisionId,
            long stateVersion, Instant submittedAt) {
        try {
            return !jdbc.query("""
                    SELECT 1 FROM attempt_submission s
                    JOIN attempt_trace_stream t ON t.attempt_id=s.attempt_id AND t.form_id=s.form_id
                      AND t.policy_snapshot_id=s.policy_snapshot_id AND t.schema_version=1
                    WHERE s.attempt_id=UUID_TO_BIN(:attempt) AND s.form_id=UUID_TO_BIN(:form)
                      AND s.quiz_revision_id=UUID_TO_BIN(:revision) AND s.state_version=:version
                      AND s.submitted_at=:at AND s.schema_version=1 AND s.completion_cause='VOLUNTARY'
                      AND NOT EXISTS (SELECT 1 FROM attempt_expiry_receipt e WHERE e.attempt_id=s.attempt_id)
                    """, new MapSqlParameterSource("attempt", attemptId.toString())
                    .addValue("form", formId.toString()).addValue("revision", quizRevisionId.toString())
                    .addValue("version", stateVersion).addValue("at", Timestamp.from(submittedAt)),
                    (row, index) -> true).isEmpty();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private static MapSqlParameterSource parameters(Submission v) {
        return new MapSqlParameterSource("id", v.id().toString()).addValue("attempt", v.attemptId().toString())
                .addValue("form", v.formId().toString()).addValue("policy", v.policySnapshotId().toString())
                .addValue("revision", v.quizRevisionId().toString()).addValue("command", v.commandId().toString())
                .addValue("version", v.stateVersion()).addValue("accepted", v.acceptedCount())
                .addValue("unanswered", v.unansweredCount()).addValue("at", Timestamp.from(v.at())).addValue("cause", v.cause().name());
    }
}
