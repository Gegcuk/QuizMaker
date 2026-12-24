package uk.gegc.quizmaker.features.attempt.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Header;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Protection;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageStore;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService.Action;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService.Change;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService.Command;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService.Scope;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService.Target;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcOfflineRetentionRepository.EventKind;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.require;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcOfflinePackageStore implements OfflinePackageStore {
    private final NamedParameterJdbcTemplate sql;
    private final JdbcOfflineRetentionRepository retention;

    public JdbcOfflinePackageStore(NamedParameterJdbcTemplate sql, JdbcOfflineRetentionRepository retention) {
        this.sql = sql;
        this.retention = retention;
    }

    @Override public boolean ownsPracticeStart(UUID attemptId, UUID subjectId, UUID revisionId) {
        var parameters = attempt(attemptId).addValue("subject", subjectId.toString())
                .addValue("revision", revisionId.toString());
        return !query("""
                SELECT 1 FROM attempt_start_binding b
                JOIN attempt_trace_event e ON e.event_id=b.start_event_id AND e.attempt_id=b.attempt_id
                WHERE b.attempt_id=UUID_TO_BIN(:attempt) AND b.user_id=UUID_TO_BIN(:subject)
                  AND b.revision_id=UUID_TO_BIN(:revision) AND b.schema_version=1
                  AND e.schema_version=1 AND e.event_type='ATTEMPT_STARTED' AND e.actor_type='PARTICIPANT'
                  AND NOT EXISTS (SELECT 1 FROM attempt_assignment_start_binding a WHERE a.attempt_id=b.attempt_id)
                """, parameters, (row, index) -> true).isEmpty();
    }

    @Override public boolean used(UUID attemptId) {
        return !query("SELECT 1 FROM attempt_offline_package_used WHERE attempt_id=UUID_TO_BIN(:attempt)",
                attempt(attemptId), (row, index) -> true).isEmpty();
    }

    @Override public Optional<Stored> lockPackage(UUID attemptId) {
        return query("""
                SELECT BIN_TO_UUID(package_id) package_id, BIN_TO_UUID(command_id) command_id,
                       BIN_TO_UUID(subject_id) subject_id, BIN_TO_UUID(form_id) form_id,
                       manifest_version, form_schema_version, algorithm_version, key_version,
                       issued_state_version, issued_at, expires_at, revoked_at IS NOT NULL revoked
                FROM attempt_offline_package WHERE attempt_id=UUID_TO_BIN(:attempt) FOR UPDATE
                """, attempt(attemptId), (row, index) -> new Stored(new Header(
                row.getInt("manifest_version"), uuid(row, "package_id"), uuid(row, "subject_id"), attemptId,
                uuid(row, "form_id"), row.getInt("form_schema_version"), row.getLong("issued_state_version"),
                time(row, "issued_at"), time(row, "expires_at"),
                new Protection(row.getInt("algorithm_version"), row.getInt("key_version"))),
                uuid(row, "command_id"), row.getBoolean("revoked"))).stream().findFirst();
    }

    @Override public Optional<byte[]> readPayload(UUID attemptId, long maxBytes) {
        return query("""
                SELECT CASE WHEN OCTET_LENGTH(protected_payload) <= :maxBytes THEN protected_payload END payload,
                       OCTET_LENGTH(protected_payload) > :maxBytes over_limit
                FROM attempt_offline_package WHERE attempt_id=UUID_TO_BIN(:attempt) AND payload_available=TRUE
                """, attempt(attemptId).addValue("maxBytes", maxBytes), (row, index) -> {
            require(!row.getBoolean("over_limit"), LIMIT);
            return row.getBytes("payload");
        })
                .stream().findFirst();
    }

    @Override public void insert(Stored row, byte[] bytes) {
        var h = row.header();
        update("INSERT INTO attempt_offline_package_used (attempt_id) VALUES (UUID_TO_BIN(:attempt))",
                attempt(h.attemptId()));
        var parameters = attempt(h.attemptId()).addValue("package", h.packageId().toString())
                .addValue("command", row.commandId().toString()).addValue("subject", h.subjectId().toString())
                .addValue("form", h.formId().toString()).addValue("manifestVersion", h.version())
                .addValue("formVersion", h.formSchemaVersion())
                .addValue("algorithm", h.protection().algorithmVersion()).addValue("keyVersion", h.protection().keyVersion())
                .addValue("state", h.issuedStateVersion()).addValue("issuedAt", utc(h.issuedAt()))
                .addValue("expiresAt", utc(h.expiresAt())).addValue("payload", bytes);
        update("""
                INSERT INTO attempt_offline_package (attempt_id, package_id, command_id, subject_id, form_id,
                    manifest_version, form_schema_version, algorithm_version, key_version, issued_state_version,
                    issued_at, expires_at, protected_payload)
                VALUES (UUID_TO_BIN(:attempt), UUID_TO_BIN(:package), UUID_TO_BIN(:command), UUID_TO_BIN(:subject),
                    UUID_TO_BIN(:form), :manifestVersion, :formVersion, :algorithm, :keyVersion, :state,
                    :issuedAt, :expiresAt, :payload)
                """, parameters);
        retention.recordEvent(h.packageId(), h.version(), EventKind.ISSUED, h.issuedAt());
    }

    @Override public void revoke(Stored row, Instant revokedAt) {
        var h = row.header();
        var scope = new Scope(null, h.attemptId(), h.subjectId());
        var eventId = retention.recordEvent(h.packageId(), h.version(), EventKind.REVOKED, revokedAt);
        var target = new Target(h.packageId(), h.version(), Action.REVOKE, h.expiresAt(), eventId);
        require(retention.apply(scope, target, revokedAt), UNAVAILABLE);
        retention.record(new Change(new Command(UUID.randomUUID(), scope, target), h.subjectId(),
                OfflineRetentionService.POLICY_VERSION, revokedAt));
    }

    private static MapSqlParameterSource attempt(UUID id) {
        return new MapSqlParameterSource("attempt", id.toString());
    }

    private <T> List<T> query(String statement, MapSqlParameterSource parameters, RowMapper<T> mapper) {
        try { return sql.query(statement, parameters, mapper); }
        catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    private int update(String statement, MapSqlParameterSource parameters) {
        try { return sql.update(statement, parameters); }
        catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    private static LocalDateTime utc(Instant time) { return LocalDateTime.ofInstant(time, ZoneOffset.UTC); }
    private static Instant time(ResultSet row, String column) throws SQLException {
        return row.getObject(column, LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }
    private static UUID uuid(ResultSet row, String column) throws SQLException {
        return UUID.fromString(row.getString(column));
    }
}
