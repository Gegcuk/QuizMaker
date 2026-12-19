package uk.gegc.quizmaker.features.attempt.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.application.SubmittedAttemptSource.Failure;
import uk.gegc.quizmaker.features.attempt.domain.repository.*;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcSubmittedAttemptRepository implements SubmittedAttemptRepository {
    private final NamedParameterJdbcTemplate jdbc;
    public JdbcSubmittedAttemptRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public Optional<PublicPracticeParticipant> tryLockPublicPractice(UUID submissionId) {
        try {
            return jdbc.query("""
                    SELECT BIN_TO_UUID(u.user_id), BIN_TO_UUID(q.quiz_id), BIN_TO_UUID(q.owner_id),
                           b.attempt_id IS NOT NULL AS flat_start, section.attempt_id IS NOT NULL AS section_start,
                           structure.form_id IS NOT NULL AS structured_form
                    FROM attempt_finalization_intent i
                    JOIN attempt_submission s ON s.id=i.submission_id AND s.attempt_id=i.attempt_id
                    LEFT JOIN attempt_start_binding b ON b.attempt_id=i.attempt_id AND b.public_practice=TRUE AND b.schema_version=1
                    LEFT JOIN attempt_section_start_binding section ON section.attempt_id=i.attempt_id AND section.schema_version=1
                    LEFT JOIN attempt_form_structure structure ON structure.form_id=s.form_id AND structure.revision_id=s.quiz_revision_id
                    LEFT JOIN attempt_participant_subject u ON u.attempt_id=i.attempt_id AND u.user_id=COALESCE(b.user_id,section.user_id)
                        AND u.subject_type='AUTHENTICATED_USER' AND u.schema_version=1
                    LEFT JOIN quiz_revisions q ON q.id=s.quiz_revision_id AND q.id=COALESCE(b.revision_id,section.revision_id)
                    WHERE i.submission_id=UUID_TO_BIN(:id) AND (b.attempt_id IS NOT NULL OR section.attempt_id IS NOT NULL)
                    FOR UPDATE OF i SKIP LOCKED
                    """, Map.of("id", submissionId.toString()), (row, index) -> {
                String user = row.getString(1);
                String quiz = row.getString(2);
                String owner = row.getString(3);
                boolean section = row.getBoolean("section_start");
                if (user == null || quiz == null || owner == null || row.getBoolean("flat_start") == section
                        || row.getBoolean("structured_form") != section) throw new Failure(Failure.Reason.CORRUPT);
                return new PublicPracticeParticipant(UUID.fromString(user), UUID.fromString(quiz), UUID.fromString(owner));
            }).stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override public Optional<Header> lock(UUID submissionId) {
        // Only the intent is exclusive: never upgrade shared immutable revision locks.
        return jdbc.query("""
                SELECT s.*, BIN_TO_UUID(s.id) sid, BIN_TO_UUID(s.attempt_id) aid,
                    BIN_TO_UUID(s.form_id) fid, BIN_TO_UUID(s.policy_snapshot_id) pid,
                    BIN_TO_UUID(s.quiz_revision_id) rid, BIN_TO_UUID(s.command_id) cid,
                    BIN_TO_UUID(r.owner_id) owner_id, BIN_TO_UUID(t.policy_snapshot_id) bound_policy,
                    BIN_TO_UUID(t.form_id) bound_form, i.schema_version intent_version,
                    t.schema_version stream_version, p.schema_version subject_version, p.subject_type,
                    e.schema_version expiry_version, e.effective_deadline expiry_deadline,
                    BIN_TO_UUID(e.command_id) expiry_command, e.state_version expiry_state_version,
                    fs.form_id IS NOT NULL sectioned, j.phase section_phase, j.transition_kind section_transition,
                    j.effective_at section_effective_at
                FROM attempt_finalization_intent i JOIN attempt_submission s
                    ON s.id=i.submission_id AND s.attempt_id=i.attempt_id
                JOIN quiz_revisions r ON r.id=s.quiz_revision_id
                JOIN attempt_trace_stream t ON t.attempt_id=s.attempt_id
                JOIN attempt_participant_subject p ON p.attempt_id=s.attempt_id
                LEFT JOIN attempt_expiry_receipt e ON e.submission_id=s.id AND e.attempt_id=s.attempt_id
                LEFT JOIN attempt_form_structure fs ON fs.form_id=s.form_id AND fs.revision_id=s.quiz_revision_id
                LEFT JOIN attempt_section_step j ON j.command_id=s.command_id AND j.attempt_id=s.attempt_id
                  AND j.form_id=s.form_id
                WHERE i.submission_id=UUID_TO_BIN(:id) FOR UPDATE OF i FOR SHARE OF s
                """, Map.of("id", submissionId.toString()), (r, n) -> {
            boolean expiry = "EXPIRY".equals(r.getString("completion_cause"));
            boolean sectioned = r.getBoolean("sectioned");
            if (sectioned && !validSectionSubmission(r, expiry)) throw new Failure(Failure.Reason.CORRUPT);
            if (!sectioned && expiry && (r.getInt("expiry_version") != 1
                    || r.getLong("expiry_state_version") != r.getLong("state_version")
                    || !r.getString("cid").equals(r.getString("expiry_command"))
                    || !r.getObject("submitted_at", LocalDateTime.class).equals(r.getObject("expiry_deadline", LocalDateTime.class))))
                throw new Failure(Failure.Reason.CORRUPT);
            return new Header(
                new AttemptSubmissionRepository.Submission(id(r,"sid"),id(r,"aid"),id(r,"fid"),id(r,"pid"),id(r,"rid"),
                        id(r,"cid"),r.getLong("state_version"),r.getInt("accepted_count"),r.getInt("unanswered_count"),
                        r.getObject("submitted_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        AttemptSubmissionRepository.Cause.valueOf(r.getString("completion_cause"))), id(r,"owner_id"),
                id(r,"bound_policy"),id(r,"bound_form"),r.getInt("schema_version"),r.getInt("intent_version"),
                r.getInt("stream_version"),r.getInt("subject_version"),r.getString("subject_type"),sectioned);
        }).stream().findFirst();
    }

    private static boolean validSectionSubmission(ResultSet row, boolean expiry) throws SQLException {
        var phase = row.getString("section_phase");
        var transition = row.getString("section_transition");
        var effective = row.getObject("section_effective_at", LocalDateTime.class);
        var submitted = row.getObject("submitted_at", LocalDateTime.class);
        if (expiry) return "TERMINAL_REQUIRED".equals(phase) && submitted.equals(effective);
        return "COMPLETE".equals(phase) && "SUBMITTED".equals(transition)
                && effective != null && !effective.isAfter(submitted);
    }

    @Override public List<AcceptedResponseRepository.Value> responses(UUID attemptId) {
        return jdbc.query("""
                SELECT *, BIN_TO_UUID(id) rid, BIN_TO_UUID(form_id) fid, BIN_TO_UUID(form_item_id) iid,
                    BIN_TO_UUID(question_revision_id) qid, BIN_TO_UUID(command_id) cid
                FROM attempt_accepted_response WHERE attempt_id=UUID_TO_BIN(:id) ORDER BY form_item_id FOR SHARE
                """, Map.of("id", attemptId.toString()), (r, n) -> {
            if (r.getInt("schema_version") != 1) throw new Failure(Failure.Reason.UNSUPPORTED);
            return new AcceptedResponseRepository.Value(id(r,"rid"),attemptId,id(r,"fid"),id(r,"iid"),id(r,"qid"),
                    new ContractVersion(r.getString("response_contract_id"),r.getInt("response_contract_version")),
                    r.getString("normalized_response"),id(r,"cid"),r.getObject("accepted_at", LocalDateTime.class).toInstant(ZoneOffset.UTC));
        });
    }
    private static UUID id(ResultSet r, String column) throws SQLException { return UUID.fromString(r.getString(column)); }
}
