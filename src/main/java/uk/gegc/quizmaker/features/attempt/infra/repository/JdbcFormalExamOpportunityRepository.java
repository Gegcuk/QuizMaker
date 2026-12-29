package uk.gegc.quizmaker.features.attempt.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.attempt.domain.model.retake.RetakeEligibility.Scope;
import uk.gegc.quizmaker.features.attempt.domain.repository.FormalExamOpportunityRepository;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.ELIGIBILITY_UNAVAILABLE;

@Repository
public class JdbcFormalExamOpportunityRepository implements FormalExamOpportunityRepository {
    private final NamedParameterJdbcTemplate sql;

    public JdbcFormalExamOpportunityRepository(NamedParameterJdbcTemplate sql) {
        this.sql = sql;
    }

    @Override public Optional<State> find(Scope scope) {
        return sql.query("""
                SELECT BIN_TO_UUID(publication_id) publication_id, BIN_TO_UUID(t.form_id) form_id,
                       first_started_at, finalized_at,
                       finalization_reason, BIN_TO_UUID(finalize_key) finalize_key
                FROM formal_exam_opportunities o JOIN attempt_trace_stream t ON t.attempt_id=o.first_attempt_id
                JOIN attempt_assignment_start_binding b ON b.assignment_id=o.assignment_id
                    AND b.attempt_id=o.first_attempt_id AND b.assignment_version_id=o.publication_id
                    AND b.formal_participant_id=o.participant_id
                WHERE o.assignment_id=UUID_TO_BIN(:assignment) AND o.participant_id=UUID_TO_BIN(:participant)
                """, parameters(scope), (r, n) -> {
            var cause = r.getString("finalization_reason");
            return new State(uuid(r, "publication_id"), uuid(r, "form_id"),
                    time(r, "first_started_at"), time(r, "finalized_at"),
                    cause == null ? null : Closure.valueOf(cause), uuid(r, "finalize_key"));
        }).stream().findFirst();
    }

    @Override public List<GradedAttempt> grades(Scope scope, UUID publicationId) {
        return sql.query("""
                SELECT BIN_TO_UUID(b.attempt_id) attempt_id, BIN_TO_UUID(g.id) result_id, BIN_TO_UUID(e.scope_id) projected_scope,
                       g.created_at graded_at, r.result_id IS NOT NULL officially_released
                FROM attempt_assignment_start_binding b FORCE INDEX (ix_formal_assignment_participant)
                JOIN attempt_automatic_result g ON g.attempt_id=b.attempt_id
                LEFT JOIN attempt_result_release r ON r.result_id=g.id
                LEFT JOIN result_selection_entry e ON e.result_id=g.id
                WHERE b.assignment_id=UUID_TO_BIN(:assignment) AND b.formal_participant_id=UUID_TO_BIN(:participant)
                    AND b.assignment_version_id=UUID_TO_BIN(:publication)
                ORDER BY g.created_at, g.id
                """, parameters(scope).addValue("publication", PrivateSqlText.of(publicationId.toString())),
                (r, n) -> new GradedAttempt(uuid(r, "attempt_id"), uuid(r, "result_id"),
                        uuid(r, "projected_scope"), time(r, "graded_at"), r.getBoolean("officially_released")));
    }

    @Override public Outcomes outcomes(Scope scope, UUID publicationId, int passingScore) {
        // Read after locking the result-selection scope. An unprojected result has no correction writer yet.
        return sql.queryForObject("""
                SELECT COUNT(CASE WHEN g.id IS NOT NULL AND
                           (CASE WHEN e.result_id IS NULL THEN g.basis_points
                                 WHEN e.disposition='RELEASED' THEN e.basis_points END)>=:passing THEN 1 END)>0 passing,
                       COUNT(CASE WHEN l.execution_state='SUBMITTED' AND g.id IS NULL THEN 1 END)>0 awaiting_grade,
                       COUNT(CASE WHEN l.attempt_id IS NULL
                               OR (l.execution_state='SUBMITTED' AND (g.id IS NULL OR e.result_id IS NULL
                                   OR (r.result_id IS NULL AND e.disposition='RELEASED'))) THEN 1 END)>0 unresolved,
                       COUNT(CASE WHEN risk.attempt_id IS NOT NULL AND (risk.settled=FALSE
                                   OR (risk.cancellation_id IS NULL AND e.result_id IS NULL)
                                   OR (risk.cancellation_id IS NOT NULL AND l.execution_state<>'CANCELLED'))
                               THEN 1 END)>0 unresolved_risk
                FROM attempt_assignment_start_binding b FORCE INDEX (ix_formal_assignment_participant)
                LEFT JOIN attempt_lifecycle_state l ON l.attempt_id=b.attempt_id AND l.lifecycle_version=1
                LEFT JOIN attempt_submission s ON s.attempt_id=l.attempt_id AND s.schema_version=1
                    AND l.execution_state='SUBMITTED' AND l.answer_collection_state='COMPLETE'
                    AND l.started_at IS NOT NULL AND s.submitted_at=l.submitted_at
                LEFT JOIN attempt_automatic_result g ON g.submission_id=s.id AND g.attempt_id=s.attempt_id
                    AND g.schema_version=1 AND g.scoring_contract='binary-result/v1'
                    AND g.form_id=s.form_id AND g.quiz_revision_id=s.quiz_revision_id
                    AND g.policy_snapshot_id=s.policy_snapshot_id AND g.created_at>=s.submitted_at
                    AND EXISTS (SELECT 1 FROM attempt_result_created c WHERE c.result_id=g.id
                                AND c.schema_version=1 AND c.created_at=g.created_at)
                LEFT JOIN result_selection_entry e ON e.result_id=g.id AND e.attempt_id=b.attempt_id
                LEFT JOIN attempt_result_release r ON r.result_id=g.id AND r.schema_version=1
                LEFT JOIN result_selection_risk risk ON risk.attempt_id=b.attempt_id
                WHERE b.assignment_id=UUID_TO_BIN(:assignment) AND b.formal_participant_id=UUID_TO_BIN(:participant)
                    AND b.assignment_version_id=UUID_TO_BIN(:publication)
                """, parameters(scope).addValue("publication", PrivateSqlText.of(publicationId.toString()))
                        .addValue("passing", passingScore),
                (row, n) -> new Outcomes(row.getBoolean("passing"), row.getBoolean("awaiting_grade"),
                        row.getBoolean("unresolved"), row.getBoolean("unresolved_risk")));
    }

    @Override public void open(Scope scope, UUID publication, UUID attempt, Instant startedAt) {
        sql.update("""
                INSERT INTO formal_exam_opportunities
                    (assignment_id, participant_id, publication_id, first_attempt_id, first_started_at)
                VALUES (UUID_TO_BIN(:assignment), UUID_TO_BIN(:participant), UUID_TO_BIN(:publication),
                        UUID_TO_BIN(:attempt), :started)
                """, parameters(scope).addValue("publication", PrivateSqlText.of(publication.toString()))
                .addValue("attempt", PrivateSqlText.of(attempt.toString()))
                .addValue("started", LocalDateTime.ofInstant(startedAt, ZoneOffset.UTC)));
    }

    @Override public Optional<Offer> offer(Scope scope) {
        return sql.query("""
                SELECT BIN_TO_UUID(offer_id) offer_id, BIN_TO_UUID(result_id) result_id, result_version, deadline
                FROM formal_exam_risk_offers
                WHERE assignment_id=UUID_TO_BIN(:assignment) AND participant_id=UUID_TO_BIN(:participant)
                """, parameters(scope), (r, n) -> new Offer(uuid(r, "offer_id"), uuid(r, "result_id"),
                r.getLong("result_version"), time(r, "deadline"))).stream().findFirst();
    }

    @Override public void saveOffer(Scope scope, Offer offer) {
        sql.update("""
                INSERT INTO formal_exam_risk_offers (assignment_id,participant_id,offer_id,result_id,result_version,deadline)
                VALUES (UUID_TO_BIN(:assignment),UUID_TO_BIN(:participant),UUID_TO_BIN(:offer),UUID_TO_BIN(:result),:version,:deadline)
                AS incoming ON DUPLICATE KEY UPDATE offer_id=incoming.offer_id,result_id=incoming.result_id,
                    result_version=incoming.result_version,deadline=incoming.deadline
                """, parameters(scope).addValue("offer", PrivateSqlText.of(offer.id().toString()))
                .addValue("result", PrivateSqlText.of(offer.resultId().toString()))
                .addValue("version", offer.resultVersion()).addValue("deadline", LocalDateTime.ofInstant(offer.deadline(), ZoneOffset.UTC)));
    }

    @Override public void clearOffer(Scope scope) {
        sql.update("""
                DELETE FROM formal_exam_risk_offers
                WHERE assignment_id=UUID_TO_BIN(:assignment) AND participant_id=UUID_TO_BIN(:participant)
                """, parameters(scope));
    }

    @Override public void close(Scope scope, Instant finalizedAt, Closure reason, UUID key) {
        int rows = sql.update("""
                UPDATE formal_exam_opportunities
                SET finalized_at=:finalized, finalization_reason=:reason, finalize_key=UUID_TO_BIN(:key)
                WHERE assignment_id=UUID_TO_BIN(:assignment) AND participant_id=UUID_TO_BIN(:participant)
                  AND finalized_at IS NULL
                """, parameters(scope).addValue("finalized", LocalDateTime.ofInstant(finalizedAt, ZoneOffset.UTC))
                .addValue("reason", reason.name()).addValue("key", key == null ? null : PrivateSqlText.of(key.toString())));
        AttemptStartException.require(rows == 1, ELIGIBILITY_UNAVAILABLE);
    }

    private static MapSqlParameterSource parameters(Scope scope) {
        return new MapSqlParameterSource("assignment", PrivateSqlText.of(scope.contextId().toString()))
                .addValue("participant", PrivateSqlText.of(scope.subjectId().toString()));
    }

    private static UUID uuid(ResultSet row, String name) throws SQLException {
        var value = row.getString(name);
        return value == null ? null : UUID.fromString(value);
    }

    private static Instant time(ResultSet row, String name) throws SQLException {
        var value = row.getObject(name, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}
