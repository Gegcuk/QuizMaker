package uk.gegc.quizmaker.features.learning.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.learning.application.LearningRestoreControl.Receipt;
import uk.gegc.quizmaker.features.learning.application.LearningRetention.Scope;
import uk.gegc.quizmaker.features.learning.application.LearningRetention.Step;

@Repository
public class JdbcLearningRetention {
    private static final UUID INITIAL_VERSION = new UUID(0, 0);
    private final JdbcTemplate jdbc;

    public JdbcLearningRetention(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean lockActiveLearner(UUID learner) {
        return !query("""
                SELECT 1 FROM users WHERE user_id=UUID_TO_BIN(?) AND is_active=TRUE AND is_deleted=FALSE
                  AND username<>'anonymous' FOR SHARE
                """, (r, i) -> true, learner.toString()).isEmpty();
    }

    /** A removed account has no active readers. The durable fence still serializes its executor. */
    public void serializeErasure(UUID learner) {
        query("SELECT 1 FROM users WHERE user_id=UUID_TO_BIN(?) FOR UPDATE",
                (r, i) -> true, learner.toString());
    }

    public Fence lock(UUID learner, boolean write, boolean create) {
        String key = learner.toString();
        String query = """
                SELECT BIN_TO_UUID(graph_version) version, BIN_TO_UUID(work_id) work
                FROM learning_retention_fence WHERE learner_id=UUID_TO_BIN(?)
                """ + (write ? " FOR UPDATE" : " FOR SHARE");
        var found = query(query, (r, i) -> new Fence(uuid(r, "version"), uuid(r, "work")), key);
        if (!found.isEmpty()) return found.get(0);
        if (!create) return new Fence(INITIAL_VERSION, null);
        update("""
                INSERT INTO learning_retention_fence(learner_id, graph_version)
                VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?)) ON DUPLICATE KEY UPDATE learner_id=learner_id
                """, key, INITIAL_VERSION.toString());
        return query(query, (r, i) -> new Fence(uuid(r, "version"), uuid(r, "work")), key).get(0);
    }

    public void mark(UUID learner, UUID version, UUID work) {
        update("""
                UPDATE learning_retention_fence SET graph_version=UUID_TO_BIN(?),work_id=UUID_TO_BIN(?)
                WHERE learner_id=UUID_TO_BIN(?)
                """, version.toString(), key(work), learner.toString());
    }

    public Optional<Work> work(UUID id) {
        return query("""
                SELECT BIN_TO_UUID(installation_id) installation, BIN_TO_UUID(learner_id) learner,
                       BIN_TO_UUID(actor_id) actor, BIN_TO_UUID(graph_version) version,
                       next_step,phase,removed_rows,first_erased_at,completed_at,started_at
                FROM learning_retention_request WHERE request_id=UUID_TO_BIN(?)
                """, (r, i) -> new Work(new Scope(uuid(r, "installation"), uuid(r, "learner")),
                uuid(r, "actor"), uuid(r, "version"), instant(r, "started_at"), r.getInt("phase"),
                state(r, r.getLong("next_step"))), id.toString()).stream().findFirst();
    }

    public void create(Step step, UUID actor, Instant startedAt) {
        update("""
                INSERT INTO learning_retention_request(request_id,installation_id,learner_id,actor_id,graph_version,started_at)
                VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),?)
                """, step.requestId().toString(), step.scope().installationId().toString(),
                step.scope().learnerId().toString(), actor.toString(), step.previewVersion().toString(), utc(startedAt));
    }

    public Optional<Instant> oldestPending() {
        return query("""
                SELECT started_at FROM learning_retention_request
                WHERE completed_at IS NULL AND started_at IS NOT NULL ORDER BY started_at LIMIT 1
                """, (r, i) -> instant(r, "started_at")).stream().findFirst();
    }

    public Optional<Status> receipt(Step step) {
        return originalReceipt(step.requestId(), step.position()).map(JdbcLearningRetention::receiptStatus);
    }

    public Optional<Receipt> originalReceipt(UUID requestId, long position) {
        return query("""
                SELECT removed_rows,first_erased_at,completed_at,recorded_at FROM learning_retention_step
                WHERE request_id=UUID_TO_BIN(?) AND position=?
                """, (r, i) -> new Receipt(position, r.getLong("removed_rows"), instant(r, "recorded_at"),
                        instant(r, "first_erased_at"), instant(r, "completed_at")), requestId.toString(), position)
                .stream().findFirst();
    }

    public void advance(Step step, int phase, Status status, Instant at) {
        saveStatus(step.requestId(), phase, status);
        insertReceipt(step.requestId(), new Receipt(step.position(), status.removedRows(), at,
                status.firstErasedAt(), status.completedAt()));
    }

    public void saveStatus(UUID requestId, int phase, Status status) {
        update("""
                UPDATE learning_retention_request SET next_step=?,phase=?,removed_rows=?,
                    first_erased_at=?,completed_at=? WHERE request_id=UUID_TO_BIN(?)
                """, status.nextStep(), phase, status.removedRows(), utc(status.firstErasedAt()),
                utc(status.completedAt()), requestId.toString());
    }

    public void insertReceipt(UUID requestId, Receipt receipt) {
        update("""
                INSERT INTO learning_retention_step
                    (request_id,position,removed_rows,first_erased_at,completed_at,recorded_at)
                VALUES(UUID_TO_BIN(?),?,?,?,?,?)
                """, requestId.toString(), receipt.position(), receipt.removedRows(),
                utc(receipt.firstErasedAt()), utc(receipt.completedAt()), utc(receipt.recordedAt()));
    }

    public static Status receiptStatus(Receipt receipt) {
        return new Status(receipt.position() + 1, receipt.removedRows(), receipt.firstErasedAt(), receipt.completedAt());
    }

    public Optional<Checkpoint> checkpoint(UUID learner, UUID restoreId) {
        return query("""
                SELECT binding,phase,receipt_position,completed FROM learning_retention_replay
                WHERE restore_id=UUID_TO_BIN(?) AND learner_id=UUID_TO_BIN(?)
                """, (r, i) -> new Checkpoint(r.getString("binding"), r.getInt("phase"),
                        r.getLong("receipt_position"), r.getBoolean("completed")),
                restoreId.toString(), learner.toString()).stream().findFirst();
    }

    public void checkpoint(UUID learner, UUID restoreId, Checkpoint value) {
        update("""
                INSERT INTO learning_retention_replay(restore_id,learner_id,binding,phase,receipt_position,completed)
                VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?),?,?,?,?) AS incoming
                ON DUPLICATE KEY UPDATE binding=incoming.binding,phase=incoming.phase,
                    receipt_position=incoming.receipt_position,completed=incoming.completed
                """, restoreId.toString(), learner.toString(), value.binding(), value.phase(),
                value.receiptPosition(), value.complete());
    }

    public record Fence(UUID version, UUID workId) { }
    public record Work(Scope scope, UUID actor, UUID version, Instant startedAt, int phase, Status status) { }
    public record Status(long nextStep, long removedRows, Instant firstErasedAt, Instant completedAt) { }
    public record Checkpoint(String binding, int phase, long receiptPosition, boolean complete) { }

    private static Status state(ResultSet row, long next) throws SQLException {
        return new Status(next, row.getLong("removed_rows"), instant(row, "first_erased_at"),
                instant(row, "completed_at"));
    }

    private static String key(UUID value) { return value == null ? null : value.toString(); }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant value) {
        return value == null ? null : LocalDateTime.ofInstant(value, ZoneOffset.UTC);
    }

    private <T> List<T> query(String sql, RowMapper<T> read, Object... args) {
        return jdbc.query(sql, bind(args), read);
    }

    private void update(String sql, Object... args) { jdbc.update(sql, bind(args)); }

    // Direct binding keeps private scope and receipt identifiers out of Spring's parameter trace.
    static PreparedStatementSetter bind(Object... args) {
        return statement -> {
            for (int index = 0; index < args.length; index++) statement.setObject(index + 1, args[index]);
        };
    }
}
