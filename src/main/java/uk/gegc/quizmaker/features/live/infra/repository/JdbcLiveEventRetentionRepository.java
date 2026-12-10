package uk.gegc.quizmaker.features.live.infra.repository;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.live.domain.model.LiveEventHoldReason;
import uk.gegc.quizmaker.features.live.domain.repository.LiveEventRetentionRepository;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

@Repository
public class JdbcLiveEventRetentionRepository implements LiveEventRetentionRepository {
    private static final String AGE_SCAN = """
            SELECT queued_at, BIN_TO_UUID(event_id), BIN_TO_UUID(session_id), round_version
            FROM live_round_outbox_events FORCE INDEX (ix_live_outbox_retention)
            """;

    private final JdbcTemplate jdbc;

    public JdbcLiveEventRetentionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public LocalDateTime databaseTime() {
        return first("SELECT UTC_TIMESTAMP(6)", (row, index) -> row.getObject(1, LocalDateTime.class)).orElseThrow();
    }

    @Override
    public Optional<Cursor> lockCursor() {
        return first("""
                SELECT after_queued_at, BIN_TO_UUID(after_event_id), through_queued_at
                FROM live_event_retention_cursor WHERE id=1 FOR UPDATE SKIP LOCKED
                """, (row, index) -> {
            var queuedAt = row.getObject(1, LocalDateTime.class);
            var position = queuedAt == null ? null : new Position(queuedAt, UUID.fromString(row.getString(2)));
            return new Cursor(position, row.getObject(3, LocalDateTime.class));
        });
    }

    @Override
    public List<Candidate> expiredPage(LocalDateTime cutoff, Position after, int limit) {
        RowMapper<Candidate> mapper = (row, index) -> new Candidate(
                new Position(row.getObject(1, LocalDateTime.class), UUID.fromString(row.getString(2))),
                UUID.fromString(row.getString(3)), row.getLong(4));
        List<Candidate> page;
        if (after == null) {
            // Read at most one page even when every event is newer than the cutoff.
            page = query(AGE_SCAN + "ORDER BY queued_at, event_id LIMIT ?", mapper, limit);
        } else if (after.queuedAt().isAfter(cutoff)) {
            return List.of();
        } else {
            // Seek through ties and then through later timestamps using two index ranges.
            page = new ArrayList<>(query(AGE_SCAN + """
                    WHERE queued_at=? AND event_id>UUID_TO_BIN(?) ORDER BY event_id LIMIT ?
                    """, mapper, after.queuedAt(), after.eventId(), limit));
            if (page.size() < limit && after.queuedAt().isBefore(cutoff)) {
                page.addAll(query(AGE_SCAN + "WHERE queued_at>? ORDER BY queued_at, event_id LIMIT ?",
                        mapper, after.queuedAt(), limit - page.size()));
            }
        }
        return page.stream().takeWhile(candidate -> !candidate.position().queuedAt().isAfter(cutoff)).toList();
    }

    @Override
    public void saveCursor(Cursor cursor) {
        var after = cursor.after();
        update("""
                UPDATE live_event_retention_cursor
                SET after_queued_at=?, after_event_id=UUID_TO_BIN(?), through_queued_at=? WHERE id=1
                """, after == null ? null : after.queuedAt(), after == null ? null : after.eventId(), cursor.through());
    }

    @Override
    public Optional<LocalDateTime> oldestExpired(LocalDateTime cutoff) {
        return first("""
                SELECT queued_at FROM live_round_outbox_events FORCE INDEX (ix_live_outbox_retention)
                ORDER BY queued_at, event_id LIMIT 1
                """, (row, index) -> row.getObject(1, LocalDateTime.class)).filter(time -> !time.isAfter(cutoff));
    }

    @Override
    public boolean lockSession(UUID sessionId, boolean skipLocked) {
        String lock = skipLocked ? "FOR UPDATE SKIP LOCKED" : "FOR UPDATE";
        return exists("SELECT 1 FROM live_sessions WHERE id=UUID_TO_BIN(?) " + lock, sessionId);
    }

    @Override
    public boolean activeHold(UUID sessionId, LocalDateTime now) {
        return exists("""
                SELECT 1 FROM live_event_retention_holds
                WHERE session_id=UUID_TO_BIN(?) AND released_at IS NULL AND ends_at>? LIMIT 1
                """, sessionId, now);
    }

    @Override
    public boolean lockAcknowledgedStream(Candidate candidate) {
        return exists("""
                SELECT 1 FROM live_round_outbox_streams WHERE session_id=UUID_TO_BIN(?)
                    AND last_delivered_version>=? AND (head_version IS NULL OR head_version>?)
                FOR UPDATE SKIP LOCKED
                """, candidate.sessionId(), candidate.sequence(), candidate.sequence());
    }

    @Override
    public boolean lockEvent(Candidate candidate) {
        return exists("""
                SELECT 1 FROM live_round_outbox_events
                WHERE session_id=UUID_TO_BIN(?) AND round_version=? AND event_id=UUID_TO_BIN(?) AND queued_at=?
                FOR UPDATE SKIP LOCKED
                """, eventKey(candidate));
    }

    @Override
    public void deleteEvent(Candidate candidate) {
        update("""
                DELETE FROM live_round_outbox_events
                WHERE session_id=UUID_TO_BIN(?) AND round_version=? AND event_id=UUID_TO_BIN(?) AND queued_at=?
                """, eventKey(candidate));
    }

    @Override
    public boolean lockOperatorGrant(UUID actorId) {
        return exists("""
                SELECT 1 FROM user_roles ur
                JOIN role_permissions rp ON rp.role_id=ur.role_id
                JOIN permissions p ON p.permission_id=rp.permission_id
                WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name=?
                LIMIT 1 FOR SHARE
                """, actorId, PermissionName.LIVE_EVENT_HOLD_MANAGE.name());
    }

    @Override
    public Optional<Hold> hold(UUID sessionId, UUID holdId) {
        return first("""
                SELECT reason, ends_at, released_at FROM live_event_retention_holds
                WHERE session_id=UUID_TO_BIN(?) AND hold_id=UUID_TO_BIN(?)
                """, (row, index) -> new Hold(LiveEventHoldReason.valueOf(row.getString(1)),
                row.getObject(2, LocalDateTime.class), row.getObject(3, LocalDateTime.class)), sessionId, holdId);
    }

    @Override
    public Optional<Audit> audit(UUID sessionId, UUID commandId) {
        return first("""
                SELECT BIN_TO_UUID(hold_id), BIN_TO_UUID(actor_id), operation, reason, ends_at
                FROM live_event_retention_hold_audit
                WHERE session_id=UUID_TO_BIN(?) AND command_id=UUID_TO_BIN(?)
                """, (row, index) -> new Audit(UUID.fromString(row.getString(1)), UUID.fromString(row.getString(2)),
                Operation.valueOf(row.getString(3)), LiveEventHoldReason.valueOf(row.getString(4)),
                row.getObject(5, LocalDateTime.class)), sessionId, commandId);
    }

    @Override
    public void insertHold(UUID sessionId, UUID holdId, LiveEventHoldReason reason,
                           LocalDateTime now, LocalDateTime endsAt) {
        update("""
                INSERT INTO live_event_retention_holds (session_id, hold_id, reason, placed_at, ends_at)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?, ?)
                """, sessionId, holdId, reason.name(), now, endsAt);
    }

    @Override
    public void renewHold(UUID sessionId, UUID holdId, LocalDateTime endsAt) {
        update("""
                UPDATE live_event_retention_holds SET ends_at=? WHERE session_id=UUID_TO_BIN(?) AND hold_id=UUID_TO_BIN(?)
                """, endsAt, sessionId, holdId);
    }

    @Override
    public void releaseHold(UUID sessionId, UUID holdId, LocalDateTime now) {
        update("""
                UPDATE live_event_retention_holds SET released_at=GREATEST(placed_at, ?)
                WHERE session_id=UUID_TO_BIN(?) AND hold_id=UUID_TO_BIN(?)
                """, now, sessionId, holdId);
    }

    @Override
    public void appendAudit(UUID sessionId, UUID commandId, Audit audit, LocalDateTime now) {
        update("""
                INSERT INTO live_event_retention_hold_audit
                    (session_id, command_id, hold_id, actor_id, operation, reason, ends_at, recorded_at)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?, ?, ?)
                """, sessionId, commandId, audit.holdId(), audit.actorId(), audit.operation().name(),
                audit.reason().name(), audit.endsAt(), now);
    }

    private static Object[] eventKey(Candidate candidate) {
        return new Object[]{candidate.sessionId(), candidate.sequence(), candidate.position().eventId(),
                candidate.position().queuedAt()};
    }

    private boolean exists(String statement, Object... values) {
        return first(statement, (row, index) -> 1, values).isPresent();
    }

    private <T> Optional<T> first(String statement, RowMapper<T> mapper, Object... values) {
        return query(statement, mapper, values).stream().findFirst();
    }

    private <T> List<T> query(String statement, RowMapper<T> mapper, Object... values) {
        try {
            return jdbc.query(statement, ps -> bind(ps, values), mapper);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private void update(String statement, Object... values) {
        try {
            if (jdbc.update(statement, ps -> bind(ps, values)) != 1) {
                throw new IllegalStateException("Expected one Live retention row to change");
            }
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private static void bind(PreparedStatement statement, Object[] values) throws SQLException {
        for (int index = 0; index < values.length; index++) {
            var value = values[index];
            // Bind private identifiers here so Spring JDBC cannot log them as parameter values.
            statement.setObject(index + 1, value instanceof UUID id ? id.toString() : value);
        }
    }
}
