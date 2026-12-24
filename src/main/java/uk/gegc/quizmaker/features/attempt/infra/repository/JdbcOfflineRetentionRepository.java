package uk.gegc.quizmaker.features.attempt.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService.Action;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService.Change;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService.Command;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService.Scope;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService.Target;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

@Repository
public class JdbcOfflineRetentionRepository {
    private final JdbcTemplate sql;

    public JdbcOfflineRetentionRepository(JdbcTemplate sql) {
        this.sql = sql;
    }

    public enum EventKind { ISSUED, REVOKED, COMMAND_APPLIED }

    public record PackageState(UUID id, UUID subject, int version, int formVersion,
                               Instant expires, Instant revokedAt, boolean payload) {
        @Override public String toString() { return "OfflinePackageState[redacted]"; }
    }

    public record SecurityEvent(UUID id, UUID packageId, int version, String kind, Instant at) {
        @Override public String toString() { return "OfflineSecurityEvent[redacted]"; }
    }

    public record Checkpoint(String binding, long position) {
        @Override public String toString() { return "OfflineRestoreCheckpoint[redacted]"; }
    }

    public record RestoredSecurityScope(Scope scope, UUID packageId) {
        @Override public String toString() { return "OfflineRestoredSecurityScope[redacted]"; }
    }

    public UUID recordEvent(UUID packageId, int version, EventKind kind, Instant at) {
        var event = new SecurityEvent(UUID.randomUUID(), packageId, version, kind.name(), at);
        insertEvent(event);
        return event.id();
    }

    public void insertEvent(SecurityEvent event) {
        update("""
                INSERT INTO attempt_offline_security_event
                    (event_id, package_id, manifest_version, kind, recorded_at)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?, ?)
                """, event.id().toString(), event.packageId().toString(), event.version(), event.kind(), utc(event.at()));
    }

    public void recordAppliedCommand(UUID packageId, Instant at) {
        int rows = update("""
                INSERT INTO attempt_offline_security_event
                    (event_id, package_id, manifest_version, kind, recorded_at)
                SELECT UUID_TO_BIN(?), package_id, manifest_version, 'COMMAND_APPLIED', ?
                FROM attempt_offline_package WHERE package_id=UUID_TO_BIN(?)
                """, UUID.randomUUID().toString(), utc(at), packageId.toString());
        if (rows != 1) throw new IllegalStateException("Missing Offline package for committed sequence");
    }

    public Optional<UUID> practiceRevision(Scope scope) {
        return first("""
                SELECT BIN_TO_UUID(revision_id) revision_id FROM attempt_start_binding
                WHERE attempt_id=UUID_TO_BIN(?) AND user_id=UUID_TO_BIN(?)
                """, (rs, n) -> uuid(rs, "revision_id"), scope.attemptId().toString(), scope.subjectId().toString());
    }

    // The caller holds the same lifecycle root as the participant writers.
    public Optional<PackageState> packageState(UUID attempt) {
        return first("""
                SELECT BIN_TO_UUID(package_id) package_id, BIN_TO_UUID(subject_id) subject_id,
                       manifest_version, form_schema_version, expires_at, revoked_at, payload_available
                FROM attempt_offline_package WHERE attempt_id=UUID_TO_BIN(?)
                """, (rs, n) -> new PackageState(uuid(rs, "package_id"), uuid(rs, "subject_id"),
                rs.getInt("manifest_version"), rs.getInt("form_schema_version"), instant(rs, "expires_at"),
                instant(rs, "revoked_at"), rs.getBoolean("payload_available")), attempt.toString());
    }

    public boolean removedMetadata(Scope scope, UUID packageId) {
        return first("""
                SELECT 1 FROM attempt_offline_removal
                WHERE attempt_id=UUID_TO_BIN(?) AND subject_id=UUID_TO_BIN(?) AND package_id=UUID_TO_BIN(?)
                  AND action='REMOVE_METADATA' AND installation_id=UUID_TO_BIN(?) LIMIT 1
                """, (rs, n) -> true, scope.attemptId().toString(), scope.subjectId().toString(),
                packageId.toString(), scope.installationId().toString()).isPresent();
    }

    private static final String EVENT_COLUMNS = """
            SELECT BIN_TO_UUID(event_id) event_id, BIN_TO_UUID(package_id) package_id,
                   manifest_version, kind, recorded_at FROM attempt_offline_security_event
            """;

    public List<SecurityEvent> events(UUID packageId, UUID after, int limit) {
        return query(EVENT_COLUMNS + """
                WHERE package_id=UUID_TO_BIN(?) AND event_id>=COALESCE(UUID_TO_BIN(?), 0x00000000000000000000000000000000)
                ORDER BY event_id LIMIT ?
                """, JdbcOfflineRetentionRepository::security, packageId.toString(), key(after), limit);
    }

    public Optional<SecurityEvent> event(UUID eventId) {
        return first(EVENT_COLUMNS + " WHERE event_id=UUID_TO_BIN(?)",
                JdbcOfflineRetentionRepository::security, eventId.toString());
    }

    /** Indexed probe for any package event strictly between supplied boundaries. */
    public boolean hasSecurityBetween(UUID packageId, UUID after, UUID before) {
        var statement = new StringBuilder("""
                SELECT 1 FROM attempt_offline_security_event WHERE package_id=UUID_TO_BIN(?)
                """);
        var args = new ArrayList<String>();
        args.add(packageId.toString());
        if (after != null) {
            statement.append(" AND event_id>UUID_TO_BIN(?)");
            args.add(after.toString());
        }
        if (before != null) {
            statement.append(" AND event_id<UUID_TO_BIN(?)");
            args.add(before.toString());
        }
        return first(statement.append(" LIMIT 1").toString(), (rs, n) -> true, args.toArray()).isPresent();
    }

    public Optional<RestoredSecurityScope> restoredSecurityScope(UUID attempt) {
        return first("""
                SELECT BIN_TO_UUID(installation_id) installation_id, BIN_TO_UUID(subject_id) subject_id,
                       BIN_TO_UUID(package_id) package_id
                FROM attempt_offline_restored_security_scope WHERE attempt_id=UUID_TO_BIN(?)
                """, (rs, n) -> new RestoredSecurityScope(new Scope(uuid(rs, "installation_id"), attempt,
                uuid(rs, "subject_id")), uuid(rs, "package_id")), attempt.toString());
    }

    public void bindRestoredSecurityScope(RestoredSecurityScope binding) {
        var scope = binding.scope();
        update("""
                INSERT INTO attempt_offline_restored_security_scope (attempt_id, installation_id, subject_id, package_id)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?))
                """, scope.attemptId().toString(), scope.installationId().toString(), scope.subjectId().toString(),
                binding.packageId().toString());
    }

    public void deleteRestoredSecurityScope(RestoredSecurityScope binding) {
        var scope = binding.scope();
        update("""
                DELETE FROM attempt_offline_restored_security_scope
                WHERE attempt_id=UUID_TO_BIN(?) AND installation_id=UUID_TO_BIN(?) AND subject_id=UUID_TO_BIN(?)
                  AND package_id=UUID_TO_BIN(?)
                """, scope.attemptId().toString(), scope.installationId().toString(), scope.subjectId().toString(),
                binding.packageId().toString());
    }

    public Optional<UUID> sequenceCommand(UUID packageId, long sequence) {
        return first("""
                SELECT BIN_TO_UUID(command_id) command_id FROM attempt_offline_replay_sequence
                WHERE package_id=UUID_TO_BIN(?) AND sequence_number=?
                """, (rs, n) -> uuid(rs, "command_id"), packageId.toString(), sequence);
    }

    public void insertSequence(UUID packageId, long sequence, UUID commandId) {
        update("""
                INSERT INTO attempt_offline_replay_sequence (package_id, sequence_number, command_id)
                VALUES (UUID_TO_BIN(?), ?, UUID_TO_BIN(?))
                """, packageId.toString(), sequence, commandId.toString());
    }

    public boolean hasSequenceAfter(UUID packageId, long sequence) {
        return first("""
                SELECT 1 FROM attempt_offline_replay_sequence
                WHERE package_id=UUID_TO_BIN(?) AND sequence_number>? LIMIT 1
                """, (rs, n) -> true, packageId.toString(), sequence).isPresent();
    }

    private static SecurityEvent security(ResultSet rs, int n) throws SQLException {
        return new SecurityEvent(uuid(rs, "event_id"), uuid(rs, "package_id"), rs.getInt("manifest_version"),
                rs.getString("kind"), instant(rs, "recorded_at"));
    }

    public boolean apply(Scope scope, Target target, Instant removedAt) {
        var args = new Object[]{scope.attemptId().toString(), target.packageId().toString(), target.version()};
        return switch (target.action()) {
            case EXPIRE_PAYLOAD -> update("""
                    UPDATE attempt_offline_package SET protected_payload=NULL
                    WHERE attempt_id=UUID_TO_BIN(?) AND package_id=UUID_TO_BIN(?) AND manifest_version=?
                      AND payload_available=TRUE
                    """, args) == 1;
            case REVOKE -> update("""
                    UPDATE attempt_offline_package SET revoked_at=?, protected_payload=NULL
                    WHERE attempt_id=UUID_TO_BIN(?) AND package_id=UUID_TO_BIN(?) AND manifest_version=?
                      AND revoked_at IS NULL
                    """, utc(removedAt), args[0], args[1], args[2]) == 1;
            case REMOVE_METADATA -> update("""
                    DELETE FROM attempt_offline_package
                    WHERE attempt_id=UUID_TO_BIN(?) AND package_id=UUID_TO_BIN(?) AND manifest_version=?
                      AND payload_available=FALSE
                    """, args) == 1;
            case REMOVE_SECURITY -> update("""
                    DELETE FROM attempt_offline_security_event
                    WHERE event_id=UUID_TO_BIN(?) AND package_id=UUID_TO_BIN(?) AND manifest_version=?
                    """, target.eventId().toString(), args[1], args[2]) == 1;
        };
    }

    public void preserveSingleUse(UUID attempt) {
        update("""
                INSERT INTO attempt_offline_package_used (attempt_id) VALUES (UUID_TO_BIN(?))
                ON DUPLICATE KEY UPDATE attempt_id=attempt_offline_package_used.attempt_id
                """, attempt.toString());
    }

    public void record(Change change) {
        var command = change.command();
        var scope = command.scope();
        var target = command.target();
        update("""
                INSERT INTO attempt_offline_removal (operation_id, installation_id, attempt_id, subject_id, actor_id,
                    package_id, manifest_version, policy_version, action, event_id, source_at, removed_at)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?),
                    UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?, ?, UUID_TO_BIN(?), ?, ?)
                """, command.id().toString(), key(scope.installationId()), scope.attemptId().toString(),
                scope.subjectId().toString(), change.actorId().toString(), target.packageId().toString(),
                target.version(), change.policyVersion(), target.action().name(),
                key(target.eventId()), utc(target.sourceAt()), utc(change.removedAt()));
    }

    public Optional<Change> change(UUID attempt, UUID operation) {
        return first("""
                SELECT BIN_TO_UUID(installation_id) installation_id, BIN_TO_UUID(attempt_id) attempt_id,
                       BIN_TO_UUID(subject_id) subject_id, BIN_TO_UUID(actor_id) actor_id, BIN_TO_UUID(package_id) package_id,
                       manifest_version, policy_version, action, BIN_TO_UUID(event_id) event_id, source_at, removed_at
                FROM attempt_offline_removal WHERE attempt_id=UUID_TO_BIN(?) AND operation_id=UUID_TO_BIN(?)
                """, (rs, n) -> new Change(new Command(operation,
                new Scope(uuid(rs, "installation_id"), uuid(rs, "attempt_id"), uuid(rs, "subject_id")),
                new Target(uuid(rs, "package_id"), rs.getInt("manifest_version"), Action.valueOf(rs.getString("action")),
                        instant(rs, "source_at"), uuid(rs, "event_id"))), uuid(rs, "actor_id"),
                rs.getInt("policy_version"), instant(rs, "removed_at")),
                attempt.toString(), operation.toString());
    }

    public Optional<Checkpoint> checkpoint(UUID restore, UUID attempt) {
        return first("""
                SELECT window_binding, position FROM attempt_offline_restore_checkpoint
                WHERE restore_id=UUID_TO_BIN(?) AND attempt_id=UUID_TO_BIN(?)
                """, (rs, n) -> new Checkpoint(rs.getString("window_binding"), rs.getLong("position")),
                restore.toString(), attempt.toString());
    }

    public void saveCheckpoint(UUID restore, UUID attempt, String binding, long position) {
        update("""
                INSERT INTO attempt_offline_restore_checkpoint (restore_id, attempt_id, window_binding, position)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?)
                ON DUPLICATE KEY UPDATE position=?
                """, restore.toString(), attempt.toString(), binding, position, position);
    }

    private <T> Optional<T> first(String statement, RowMapper<T> mapper, Object... args) {
        return query(statement, mapper, args).stream().findFirst();
    }

    private <T> List<T> query(String statement, RowMapper<T> mapper, Object... args) {
        try { return sql.query(statement, mapper, args); }
        catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    private int update(String statement, Object... args) {
        try { return sql.update(statement, args); }
        catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    private static String key(UUID id) {
        return id == null ? null : id.toString();
    }

    private static UUID uuid(ResultSet row, String name) throws SQLException {
        String value = row.getString(name);
        return value == null ? null : UUID.fromString(value);
    }

    private static LocalDateTime utc(Instant at) {
        return LocalDateTime.ofInstant(at, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet row, String name) throws SQLException {
        LocalDateTime value = row.getObject(name, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}
