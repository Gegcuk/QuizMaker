package uk.gegc.quizmaker.features.attempt.audit.infra;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.*;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditException;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditRepository;
import static uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditException.Reason.*;

@Repository
public class JdbcExecutionAuditRepository implements ExecutionAuditRepository {
    private static final String DELIVERY_COLUMNS =
            "fact_id, state, lease_token, manual_command_id, available_at, first_failure_at, failures";

    private final JdbcTemplate sql;

    public JdbcExecutionAuditRepository(JdbcTemplate sql) {
        this.sql = sql;
    }

    @Override
    public Evidence append(Fact fact, Instant now) {
        if (!fact.retainedUntil().isAfter(now)) throw new ExecutionAuditException(DENIED);
        update("""
                INSERT INTO execution_audit_fact
                    (fact_id, installation_id, organization_id, actor_id, purpose, resource_type, resource_id,
                     operation, outcome, correlation_id, policy_version, recorded_at, retained_until)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?, UUID_TO_BIN(?),
                        ?, ?, UUID_TO_BIN(?), ?, ?, ?)
                ON DUPLICATE KEY UPDATE fact_id = execution_audit_fact.fact_id
                """, fact.id(), fact.scope().installationId(), fact.scope().organizationId(), fact.actorId(),
                fact.purpose(), fact.resource(), fact.resourceId(), fact.operation(), fact.outcome(),
                fact.correlationId(), fact.policyVersion(), now, fact.retainedUntil());
        var saved = evidence(fact.id()).orElseThrow(() -> new ExecutionAuditException(UNAVAILABLE));
        if (!saved.fact().equals(fact)) throw new ExecutionAuditException(CONFLICT);
        update("""
                INSERT INTO execution_audit_delivery (fact_id, installation_id, queued_at, available_at)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?)
                ON DUPLICATE KEY UPDATE fact_id = execution_audit_delivery.fact_id
                """, fact.id(), fact.scope().installationId(), saved.recordedAt(), saved.recordedAt());
        return saved;
    }

    @Override
    public Optional<Evidence> evidence(UUID factId) {
        return query("SELECT * FROM execution_audit_fact WHERE fact_id = UUID_TO_BIN(?)",
                JdbcExecutionAuditRepository::evidence, factId);
    }

    @Override
    public Optional<Instant> lockRetention(UUID factId, Scope scope) {
        return query("""
                SELECT retained_until FROM execution_audit_fact WHERE fact_id = UUID_TO_BIN(?)
                    AND installation_id = UUID_TO_BIN(?) AND organization_id <=> UUID_TO_BIN(?) FOR SHARE
                """, (row, ignored) -> time(row, "retained_until"), factId, scope.installationId(), scope.organizationId());
    }

    @Override
    public Optional<Delivery> lockDue(UUID installationId, Instant now) {
        return query("SELECT " + DELIVERY_COLUMNS + """
                 FROM execution_audit_delivery FORCE INDEX (idx_execution_audit_due)
                 WHERE installation_id = UUID_TO_BIN(?) AND available_at <= ?
                 ORDER BY available_at, fact_id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, JdbcExecutionAuditRepository::delivery, installationId, now);
    }

    @Override
    public Optional<Delivery> lockDelivery(UUID factId) {
        return query("SELECT " + DELIVERY_COLUMNS + """
                 FROM execution_audit_delivery WHERE fact_id = UUID_TO_BIN(?) FOR UPDATE
                """, JdbcExecutionAuditRepository::delivery, factId);
    }

    @Override
    public void lease(UUID factId, UUID token, Instant until) {
        update("""
                UPDATE execution_audit_delivery SET lease_token = UUID_TO_BIN(?), available_at = ?
                WHERE fact_id = UUID_TO_BIN(?)
                """, token, until, factId);
    }

    @Override
    public void finish(Delivery delivery, DeliveryState state, Instant availableAt,
                       Instant firstFailureAt, int failures, String manualOutcome) {
        update("""
                UPDATE execution_audit_delivery
                SET state = ?, available_at = ?, first_failure_at = ?, failures = ?,
                    lease_token = NULL, manual_command_id = NULL
                WHERE fact_id = UUID_TO_BIN(?)
                """, state, availableAt, firstFailureAt, failures, delivery.factId());
        if (delivery.manualCommandId() != null) {
            update("""
                    UPDATE execution_audit_manual_export SET delivery_outcome = ? WHERE command_id = UUID_TO_BIN(?)
                    """, manualOutcome, delivery.manualCommandId());
        }
    }

    @Override
    public Optional<ManualReceipt> manualReceipt(UUID commandId, Scope scope) {
        return query("""
                SELECT m.fact_id, m.operator_id, m.requested_at FROM execution_audit_manual_export m
                JOIN execution_audit_fact e ON e.fact_id = m.fact_id
                WHERE m.command_id = UUID_TO_BIN(?) AND e.installation_id = UUID_TO_BIN(?)
                    AND e.organization_id <=> UUID_TO_BIN(?)
                """, (row, ignored) -> new ManualReceipt(new ManualExport(commandId, id(row, "fact_id"), scope),
                        id(row, "operator_id"), time(row, "requested_at")),
                commandId, scope.installationId(), scope.organizationId());
    }

    @Override
    public ManualReceipt enqueueManual(ManualReceipt receipt) {
        var request = receipt.request();
        update("""
                INSERT INTO execution_audit_manual_export (command_id, fact_id, operator_id, requested_at)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), ?)
                ON DUPLICATE KEY UPDATE command_id = execution_audit_manual_export.command_id
                """, request.commandId(), request.factId(), receipt.operatorId(), receipt.requestedAt());
        var stored = manualReceipt(request.commandId(), request.scope())
                .orElseThrow(() -> new ExecutionAuditException(DENIED));
        if (!stored.request().equals(request) || !stored.operatorId().equals(receipt.operatorId())) {
            throw new ExecutionAuditException(CONFLICT);
        }
        update("""
                UPDATE execution_audit_delivery SET state = 'MANUAL', available_at = ?, manual_command_id = UUID_TO_BIN(?)
                WHERE fact_id = UUID_TO_BIN(?)
                """, receipt.requestedAt(), request.commandId(), request.factId());
        return stored;
    }

    @Override
    public Incident refreshIncident(UUID installationId, Instant now, Instant laggedSince) {
        // The destination row serializes incident transitions across workers and restarts.
        update("""
                INSERT INTO execution_audit_export_incident (installation_id) VALUES (UUID_TO_BIN(?))
                ON DUPLICATE KEY UPDATE installation_id = execution_audit_export_incident.installation_id
                """, installationId);
        boolean lagged = query("""
                SELECT EXISTS(
                    SELECT 1 FROM execution_audit_delivery d FORCE INDEX (idx_execution_audit_lag)
                    JOIN execution_audit_fact e ON e.fact_id = d.fact_id
                    WHERE d.installation_id = UUID_TO_BIN(?) AND d.state = 'PENDING' AND d.queued_at <= ?
                        AND e.retained_until > ?)
                OR EXISTS(
                    SELECT 1 FROM execution_audit_delivery d FORCE INDEX (idx_execution_audit_lag)
                    JOIN execution_audit_manual_export m ON m.command_id = d.manual_command_id AND m.fact_id = d.fact_id
                    JOIN execution_audit_fact e ON e.fact_id = d.fact_id
                    WHERE d.installation_id = UUID_TO_BIN(?) AND d.state = 'MANUAL' AND m.requested_at <= ?
                        AND e.retained_until > ?)
                """, (row, ignored) -> row.getBoolean(1),
                installationId, laggedSince, now, installationId, laggedSince, now).orElseThrow();
        if (!lagged) {
            update("""
                    UPDATE execution_audit_export_incident SET opened_at = NULL
                    WHERE installation_id = UUID_TO_BIN(?) AND opened_at IS NOT NULL
                    """, installationId);
            return new Incident(false, false);
        }
        boolean opened = update("""
                UPDATE execution_audit_export_incident SET opened_at = ?
                WHERE installation_id = UUID_TO_BIN(?) AND opened_at IS NULL
                """, now, installationId) == 1;
        return new Incident(true, opened);
    }

    private static Evidence evidence(ResultSet row, int ignored) throws SQLException {
        try {
            var scope = new Scope(id(row, "installation_id"), id(row, "organization_id"));
            var fact = new Fact(id(row, "fact_id"), scope, id(row, "actor_id"),
                    Purpose.valueOf(row.getString("purpose")), Resource.valueOf(row.getString("resource_type")),
                    id(row, "resource_id"), Operation.valueOf(row.getString("operation")),
                    Outcome.valueOf(row.getString("outcome")), id(row, "correlation_id"),
                    row.getInt("policy_version"), time(row, "retained_until"));
            return new Evidence(fact, time(row, "recorded_at"));
        } catch (IllegalArgumentException | NullPointerException failure) {
            throw new ExecutionAuditException(CORRUPT_EVIDENCE);
        }
    }

    private static Delivery delivery(ResultSet row, int ignored) throws SQLException {
        return new Delivery(id(row, "fact_id"), DeliveryState.valueOf(row.getString("state")),
                id(row, "lease_token"), id(row, "manual_command_id"), time(row, "available_at"),
                time(row, "first_failure_at"), row.getInt("failures"));
    }

    private <T> Optional<T> query(String statement, RowMapper<T> mapper, Object... values) {
        try {
            return sql.query(statement, ps -> bind(ps, values), mapper).stream().findFirst();
        } catch (DataAccessException | IllegalArgumentException failure) {
            throw new ExecutionAuditException(UNAVAILABLE);
        }
    }

    private int update(String statement, Object... values) {
        try {
            return sql.update(statement, ps -> bind(ps, values));
        } catch (DataAccessException failure) {
            throw new ExecutionAuditException(UNAVAILABLE);
        }
    }

    private static void bind(PreparedStatement statement, Object... values) throws SQLException {
        for (int index = 0; index < values.length; index++) {
            Object value = values[index];
            if (value instanceof UUID id) value = id.toString();
            if (value instanceof Enum<?> option) value = option.name();
            if (value instanceof Instant time) value = LocalDateTime.ofInstant(time, ZoneOffset.UTC);
            // Direct JDBC binding avoids logging private parameter values through StatementCreatorUtils.
            statement.setObject(index + 1, value);
        }
    }

    private static UUID id(ResultSet row, String column) throws SQLException {
        byte[] value = row.getBytes(column);
        if (value == null) return null;
        var buffer = java.nio.ByteBuffer.wrap(value);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    private static Instant time(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}
