package uk.gegc.quizmaker.features.certificate.infra;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.SqlValue;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.Proof;
import uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContract;
import uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContractException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubject;
import uk.gegc.quizmaker.features.certificate.application.CertificateIssuanceService.Cursor;
import uk.gegc.quizmaker.features.certificate.domain.repository.CertificateIssuanceRepository;
import uk.gegc.quizmaker.features.result.domain.model.ResultRelease;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

@Repository
public class JdbcCertificateIssuanceRepository implements CertificateIssuanceRepository {
    private static final String RELEASE_SCOPE = """
            FROM attempt_result_release r
            JOIN attempt_automatic_result g ON g.id=r.result_id
            JOIN attempt_assignment_start_binding b ON b.attempt_id=g.attempt_id
            JOIN formal_exam_opportunities o ON o.assignment_id=b.assignment_id
                 AND o.participant_id=b.formal_participant_id AND o.publication_id=b.assignment_version_id
            """;
    private static final String ACTIVITY_READY = """
            (w.blocked_attempt_id IS NULL OR (restored.lifecycle_version=1 AND BINARY restored.activity_kind='GRADED'))
            """;
    private final NamedParameterJdbcTemplate sql;

    public JdbcCertificateIssuanceRepository(NamedParameterJdbcTemplate sql) {
        this.sql = sql;
    }

    @Override public boolean enqueue(ResultRelease release) {
        var parameters = Map.of("release", key(release.id()), "result", key(release.resultId()),
                "version", release.version());
        // The release writer already owns result locks. Inspect scope without taking an
        // opportunity lock, which belongs to the issuer's separate transaction.
        var eligibleScope = sql.query("SELECT 1 " + RELEASE_SCOPE + """
                WHERE r.id=UUID_TO_BIN(:release) AND r.result_id=UUID_TO_BIN(:result)
                    AND r.schema_version=:version
                """, parameters, (row, index) -> true);
        if (eligibleScope.isEmpty()) return false;
        enqueue(release.id(), release.releasedAt());
        return true;
    }

    @Override public void enqueueUpdatedResult(UUID resultId) {
        // The update owns a result selection lock, like the release writer. Do not lock the
        // opportunity here; issuance takes that lock before it reads current selection.
        sql.query("""
                WITH affected_results (result_id) AS (
                    SELECT UUID_TO_BIN(:result)
                    UNION DISTINCT
                    SELECT risk.predecessor_id
                    FROM result_selection_entry retake
                    JOIN result_selection_risk risk ON risk.attempt_id=retake.attempt_id AND risk.scope_id=retake.scope_id
                    JOIN result_selection_entry predecessor ON predecessor.result_id=risk.predecessor_id
                        AND predecessor.scope_id=risk.scope_id AND predecessor.disposition='RELEASED'
                    WHERE retake.result_id=UUID_TO_BIN(:result) AND retake.disposition='TECHNICALLY_INVALID'
                      AND risk.settled=TRUE AND risk.cancellation_id IS NULL
                )
                SELECT BIN_TO_UUID(r.id) release_id, r.released_at
                """ + RELEASE_SCOPE + """
                JOIN affected_results affected ON affected.result_id=r.result_id
                WHERE r.schema_version=1
                  AND NOT EXISTS (SELECT 1 FROM formal_exam_certificates c
                                  WHERE c.assignment_id=o.assignment_id AND c.participant_id=o.participant_id)
                ORDER BY r.id
                """, Map.of("result", key(resultId)), (row, index) ->
                new Cursor(time(row, "released_at"), id(row, "release_id")))
                .forEach(release -> enqueue(release.releaseId(), release.dueAt()));
    }

    private void enqueue(UUID releaseId, Instant releasedAt) {
        sql.update("""
                INSERT INTO formal_exam_certificate_work (release_id, due_at)
                VALUES (UUID_TO_BIN(:release), :due)
                ON DUPLICATE KEY UPDATE due_at=formal_exam_certificate_work.due_at
                """, Map.of("release", key(releaseId), "due", local(releasedAt)));
    }

    @Override public List<WorkItem> due(Instant now, int limit, Cursor after) {
        var parameters = new MapSqlParameterSource("now", local(now)).addValue("limit", limit);
        String cursor = "";
        if (after != null) {
            cursor = """
                    AND (due_at>:after OR (due_at=:after AND release_id>UUID_TO_BIN(:afterId)))
                    """;
            parameters.addValue("after", local(after.dueAt())).addValue("afterId", key(after.releaseId()));
        }
        // Page before checking blockers so even a page of unresolved rows advances the cursor.
        return sql.query("""
                SELECT BIN_TO_UUID(w.release_id) release_id, w.due_at, %s runnable
                FROM (
                    SELECT release_id, due_at, blocked_attempt_id FROM formal_exam_certificate_work
                    WHERE due_at<=:now %s
                    ORDER BY due_at, release_id LIMIT :limit
                ) w
                LEFT JOIN attempt_lifecycle_state restored ON restored.attempt_id=w.blocked_attempt_id
                ORDER BY w.due_at, w.release_id
                """.formatted(ACTIVITY_READY, cursor), parameters,
                (row, index) -> new WorkItem(new Cursor(time(row, "due_at"), id(row, "release_id")),
                        row.getBoolean("runnable")));
    }

    @Override public Optional<Candidate> dueCandidate(UUID releaseId, Instant now) {
        return sql.query("""
                SELECT BIN_TO_UUID(o.assignment_id) assignment_id, BIN_TO_UUID(o.publication_id) publication_id,
                       v.version publication_number, BIN_TO_UUID(b.attempt_id) attempt_id,
                       BIN_TO_UUID(o.participant_id) participant_id, BIN_TO_UUID(r.result_id) result_id
                """ + RELEASE_SCOPE + """
                JOIN formal_exam_certificate_work w ON w.release_id=r.id
                JOIN assignment_versions v ON v.id=o.publication_id AND v.assignment_id=o.assignment_id
                JOIN attempt_participant_subject s ON s.attempt_id=b.attempt_id AND s.user_id=o.participant_id
                    AND s.schema_version=1 AND BINARY s.subject_type='AUTHENTICATED_USER'
                LEFT JOIN attempt_lifecycle_state restored ON restored.attempt_id=w.blocked_attempt_id
                WHERE r.id=UUID_TO_BIN(:release) AND r.schema_version=1 AND w.due_at<=:now
                  AND
                """ + ACTIVITY_READY, Map.of("release", key(releaseId), "now", local(now)), (row, index) -> new Candidate(
                new Reference(id(row, "assignment_id"), id(row, "publication_id"), row.getInt("publication_number")),
                AttemptSubject.authenticated(id(row, "attempt_id"), id(row, "participant_id")), id(row, "result_id")))
                .stream().findFirst();
    }

    @Override public Optional<ClassifiedAttempt> resultActivity(UUID resultId) {
        return sql.query("""
                SELECT l.lifecycle_version, l.activity_kind, BIN_TO_UUID(g.attempt_id) attempt_id
                FROM attempt_automatic_result g
                LEFT JOIN attempt_lifecycle_state l ON l.attempt_id=g.attempt_id
                WHERE g.id=UUID_TO_BIN(:result)
                """, Map.of("result", key(resultId)), (row, index) -> new ClassifiedAttempt(id(row, "attempt_id"),
                classify(row.getObject("lifecycle_version", Integer.class), row.getString("activity_kind"))))
                .stream().findFirst();
    }

    private static ResultActivity classify(Integer version, String activity) {
        try {
            return switch (ActivityContract.classify(version, activity)) {
                case GRADED -> ResultActivity.GRADED;
                case UNGRADED -> ResultActivity.UNGRADED;
                case LEGACY -> ResultActivity.UNKNOWN;
            };
        } catch (ActivityContractException invalidEvidence) {
            return ResultActivity.UNKNOWN;
        }
    }

    @Override public boolean exists(UUID assignmentId, UUID participantId) {
        return !sql.query("""
                SELECT 1 FROM formal_exam_certificates
                WHERE assignment_id=UUID_TO_BIN(:assignment) AND participant_id=UUID_TO_BIN(:participant)
                """, Map.of("assignment", key(assignmentId), "participant", key(participantId)),
                (row, index) -> true).isEmpty();
    }

    @Override public void insert(UUID id, Proof proof, Instant issuedAt) {
        insertCertificate(id, proof, issuedAt, null, null);
    }

    @Override public void insertReplacement(UUID id, Proof proof, Instant issuedAt, UUID predecessorId, Instant expiresAt) {
        insertCertificate(id, proof, issuedAt, Objects.requireNonNull(predecessorId), expiresAt);
    }

    private void insertCertificate(UUID id, Proof proof, Instant issuedAt, UUID predecessorId, Instant expiresAt) {
        var parameters = new MapSqlParameterSource()
                .addValue("id", key(id)).addValue("assignment", key(proof.assignmentId()))
                .addValue("participant", key(proof.participantId())).addValue("publication", key(proof.publicationId()))
                .addValue("finalized", local(proof.finalizedAt())).addValue("result", key(proof.resultId()))
                .addValue("resultVersion", proof.resultVersion()).addValue("release", key(proof.releaseId()))
                .addValue("releaseVersion", proof.releaseVersion()).addValue("issued", local(issuedAt))
                .addValue("predecessor", predecessorId == null ? null : key(predecessorId))
                .addValue("expiry", expiresAt == null ? null : local(expiresAt));
        sql.update("""
                INSERT INTO formal_exam_certificates (id, schema_version, assignment_id, participant_id,
                    publication_id, finalized_at, result_id, result_version, release_id, release_version,
                    issued_at, certificate_status, predecessor_id, expires_at)
                VALUES (UUID_TO_BIN(:id), 1, UUID_TO_BIN(:assignment), UUID_TO_BIN(:participant),
                    UUID_TO_BIN(:publication), :finalized, UUID_TO_BIN(:result), :resultVersion,
                    UUID_TO_BIN(:release), :releaseVersion, :issued, 'ISSUED', UUID_TO_BIN(:predecessor), :expiry)
                """, parameters);
    }

    @Override public void defer(UUID releaseId, Instant dueAt) {
        sql.update("""
                UPDATE formal_exam_certificate_work SET due_at=:due, blocked_attempt_id=NULL
                WHERE release_id=UUID_TO_BIN(:release)
                """, Map.of("due", local(dueAt), "release", key(releaseId)));
    }

    @Override public boolean waitForActivity(UUID releaseId, UUID attemptId) {
        return sql.update("""
                UPDATE formal_exam_certificate_work SET blocked_attempt_id=UUID_TO_BIN(:attempt)
                WHERE release_id=UUID_TO_BIN(:release)
                  AND NOT (blocked_attempt_id <=> UUID_TO_BIN(:attempt))
                """, Map.of("attempt", key(attemptId), "release", key(releaseId))) == 1;
    }

    @Override public void complete(UUID releaseId) {
        sql.update("DELETE FROM formal_exam_certificate_work WHERE release_id=UUID_TO_BIN(:release)",
                Map.of("release", key(releaseId)));
    }

    private static SqlValue key(UUID id) { return PrivateSqlText.of(id.toString()); }
    private static LocalDateTime local(Instant instant) { return LocalDateTime.ofInstant(instant, ZoneOffset.UTC); }
    private static UUID id(ResultSet row, String field) throws SQLException { return UUID.fromString(row.getString(field)); }
    private static Instant time(ResultSet row, String field) throws SQLException {
        return row.getObject(field, LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }
}
