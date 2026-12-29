package uk.gegc.quizmaker.features.certificate.infra;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.SqlValue;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Scope;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.ScopeKind;
import uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContract;
import uk.gegc.quizmaker.features.certificate.application.CertificateLifecycleService.Binding;
import uk.gegc.quizmaker.features.certificate.application.CertificateLifecycleService.Clarified;
import uk.gegc.quizmaker.features.certificate.application.CertificateLifecycleService.Outcome;
import uk.gegc.quizmaker.features.certificate.application.CertificateLifecycleService.ReasonCode;
import uk.gegc.quizmaker.features.certificate.application.CertificateLifecycleService.Transition;
import uk.gegc.quizmaker.features.certificate.domain.repository.CertificateLifecycleRepository;
import uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Version;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

@Repository
public class JdbcCertificateLifecycleRepository implements CertificateLifecycleRepository {
    private static final String CERTIFICATE = """
            SELECT BIN_TO_UUID(c.id) id, BIN_TO_UUID(c.assignment_id) assignment_id,
                   BIN_TO_UUID(c.publication_id) publication_id, BIN_TO_UUID(c.participant_id) participant_id,
                   v.scope_kind, BIN_TO_UUID(v.organization_id) organization_id, BIN_TO_UUID(c.result_id) result_id,
                   c.result_version, c.expires_at, (c.current_slot=1) is_current,
                   BIN_TO_UUID(t.replacement_id) replacement_id, (t.event_id IS NOT NULL) has_transition
            FROM formal_exam_certificates c
            JOIN assignment_versions v ON v.id=c.publication_id AND v.assignment_id=c.assignment_id
            LEFT JOIN formal_certificate_transitions t ON t.certificate_id=c.id
            """;
    private final NamedParameterJdbcTemplate sql;

    public JdbcCertificateLifecycleRepository(NamedParameterJdbcTemplate sql) {
        this.sql = sql;
    }

    @Override public Optional<Certificate> find(UUID certificateId) {
        return sql.query(CERTIFICATE + " WHERE c.id=UUID_TO_BIN(:id)",
                Map.of("id", key(certificateId)), JdbcCertificateLifecycleRepository::certificate).stream().findFirst();
    }

    @Override public Optional<Certificate> current(Binding binding) {
        return sql.query(CERTIFICATE + """
                WHERE c.assignment_id=UUID_TO_BIN(:assignment) AND c.participant_id=UUID_TO_BIN(:participant)
                  AND c.current_slot=1
                """, Map.of("assignment", key(binding.assignmentId()), "participant", key(binding.participantId())),
                JdbcCertificateLifecycleRepository::certificate).stream().findFirst();
    }

    @Override public boolean isCurrent(Version version) {
        return !sql.query("""
                SELECT 1 FROM result_selection_entry
                WHERE result_id=UUID_TO_BIN(:result) AND current_version=:version
                """, Map.of("result", key(version.resultId()), "version", version.number()),
                (row, index) -> true).isEmpty();
    }

    @Override public boolean hasGradedActivity(UUID resultId) {
        return sql.query("""
                SELECT l.lifecycle_version, l.activity_kind
                FROM attempt_automatic_result g
                JOIN attempt_lifecycle_state l ON l.attempt_id=g.attempt_id
                WHERE g.id=UUID_TO_BIN(:result)
                FOR SHARE OF l
                """, Map.of("result", key(resultId)), (row, index) -> ActivityContract.classify(
                row.getObject("lifecycle_version", Integer.class), row.getString("activity_kind"))
                == ActivityContract.Classification.GRADED)
                .stream().findFirst().orElse(false);
    }

    @Override public Optional<RecordedTransition> transition(UUID eventId) {
        return sql.query("""
                SELECT BIN_TO_UUID(requested_certificate_id) requested_id, BIN_TO_UUID(certificate_id) certificate_id,
                       BIN_TO_UUID(result_id) result_id, result_version, BIN_TO_UUID(replacement_id) replacement_id,
                       reason_code, recorded_at
                FROM formal_certificate_transitions WHERE event_id=UUID_TO_BIN(:event)
                """, Map.of("event", key(eventId)), (row, index) -> {
                    var replacement = id(row, "replacement_id");
                    var reason = row.getString("reason_code");
                    var transition = new Transition(replacement == null ? Outcome.REVOKED : Outcome.SUPERSEDED,
                            id(row, "certificate_id"), replacement, time(row, "recorded_at"));
                    return new RecordedTransition(id(row, "requested_id"), id(row, "result_id"),
                            row.getLong("result_version"), transition, reason == null ? null : ReasonCode.valueOf(reason));
                }).stream().findFirst();
    }

    @Override public boolean close(UUID certificateId) {
        return sql.update("""
                UPDATE formal_exam_certificates SET current_slot=NULL
                WHERE id=UUID_TO_BIN(:id) AND current_slot=1
                """, Map.of("id", key(certificateId))) == 1;
    }

    @Override public void record(UUID eventId, RecordedTransition recorded) {
        var transition = recorded.transition();
        var parameters = new MapSqlParameterSource()
                .addValue("event", key(eventId)).addValue("requested", key(recorded.requestedCertificateId()))
                .addValue("certificate", key(transition.certificateId())).addValue("result", key(recorded.resultId()))
                .addValue("version", recorded.resultVersion()).addValue("replacement", key(transition.replacementId()))
                .addValue("reason", recorded.reason() == null ? null : recorded.reason().name())
                .addValue("recorded", local(transition.recordedAt()));
        sql.update("""
                INSERT INTO formal_certificate_transitions
                    (event_id, requested_certificate_id, certificate_id, result_id, result_version,
                     replacement_id, reason_code, recorded_at)
                VALUES (UUID_TO_BIN(:event), UUID_TO_BIN(:requested), UUID_TO_BIN(:certificate), UUID_TO_BIN(:result),
                        :version, UUID_TO_BIN(:replacement), :reason, :recorded)
                """, parameters);
    }

    @Override public Optional<RecordedClarification> clarification(UUID revocationEventId) {
        return sql.query("""
                SELECT BIN_TO_UUID(evidence_id) evidence_id, reason_code, recorded_at
                FROM formal_certificate_reason_clarifications WHERE revocation_event_id=UUID_TO_BIN(:event)
                """, Map.of("event", key(revocationEventId)), (row, index) -> new RecordedClarification(
                id(row, "evidence_id"), revocationEventId,
                new Clarified(ReasonCode.valueOf(row.getString("reason_code")), time(row, "recorded_at"))))
                .stream().findFirst();
    }

    @Override public void record(RecordedClarification recorded) {
        sql.update("""
                INSERT INTO formal_certificate_reason_clarifications
                    (evidence_id, revocation_event_id, reason_code, recorded_at)
                VALUES (UUID_TO_BIN(:evidence), UUID_TO_BIN(:event), :reason, :recorded)
                """, Map.of("evidence", key(recorded.evidenceId()), "event", key(recorded.revocationEventId()),
                "reason", recorded.clarification().reason().name(), "recorded", local(recorded.clarification().recordedAt())));
    }

    private static Certificate certificate(ResultSet row, int index) throws SQLException {
        var scope = new Scope(ScopeKind.valueOf(row.getString("scope_kind")), id(row, "organization_id"));
        var binding = new Binding(id(row, "assignment_id"), id(row, "publication_id"), id(row, "participant_id"), scope);
        boolean current = row.getBoolean("is_current");
        if (current == row.getBoolean("has_transition")) throw new IllegalStateException("Inconsistent certificate state");
        return new Certificate(id(row, "id"), binding, id(row, "result_id"), row.getLong("result_version"),
                time(row, "expires_at"), current, id(row, "replacement_id"));
    }

    private static SqlValue key(UUID id) {
        return id == null ? null : PrivateSqlText.of(id.toString());
    }

    private static UUID id(ResultSet row, String field) throws SQLException {
        var value = row.getString(field);
        return value == null ? null : UUID.fromString(value);
    }

    private static Instant time(ResultSet row, String field) throws SQLException {
        var value = row.getObject(field, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime local(Instant value) { return LocalDateTime.ofInstant(value, ZoneOffset.UTC); }
}
