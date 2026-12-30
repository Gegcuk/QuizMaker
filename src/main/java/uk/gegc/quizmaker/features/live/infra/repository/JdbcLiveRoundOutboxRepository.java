package uk.gegc.quizmaker.features.live.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.live.application.LiveRecoveryAccess;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundOutboxRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcLiveRoundOutboxRepository implements LiveRoundOutboxRepository {
    private final JdbcTemplate sql;
    private final LiveRecoveryAccess recovery;

    public JdbcLiveRoundOutboxRepository(JdbcTemplate sql, LiveRecoveryAccess recovery) {
        this.recovery = recovery;
        this.sql = sql;
    }

    @Override
    public void append(UUID sessionId, long roundVersion, UUID eventId) {
        var session = sessionId.toString();
        // The producer and dispatcher both take the stream lock before touching its queue.
        update("""
                INSERT INTO live_round_outbox_streams (session_id) VALUES (UUID_TO_BIN(?))
                ON DUPLICATE KEY UPDATE session_id=live_round_outbox_streams.session_id
                """, session);
        update("""
                INSERT INTO live_round_outbox_events (session_id, round_version, event_id, format_version, queued_at)
                VALUES (UUID_TO_BIN(?), ?, UUID_TO_BIN(?), ?, UTC_TIMESTAMP(6))
                """, session, roundVersion, eventId.toString(), FORMAT_VERSION);
        update("""
                UPDATE live_round_outbox_streams s
                JOIN live_round_outbox_events e ON e.session_id=s.session_id AND e.round_version=?
                SET s.head_version=e.round_version, s.head_queued_at=e.queued_at, s.ready_at=e.queued_at
                WHERE s.session_id=UUID_TO_BIN(?) AND s.head_version IS NULL
                """, roundVersion, session);
    }

    @Override
    public Optional<Head> lockReadyHead(Head after) {
        String seek = after == null ? "" : " AND (ready_at>? OR (ready_at=? AND session_id>UUID_TO_BIN(?)))";
        return query("""
                SELECT BIN_TO_UUID(session_id), head_version, attempts, ready_at
                FROM live_round_outbox_streams FORCE INDEX (ix_live_round_outbox_ready)
                WHERE ready_at <= UTC_TIMESTAMP(6)%s
                ORDER BY ready_at, session_id LIMIT 1 FOR UPDATE SKIP LOCKED
                """.formatted(seek), (row, index) -> new Head(UUID.fromString(row.getString(1)), row.getLong(2),
                        row.getInt(3), row.getObject(4, LocalDateTime.class)),
                after == null ? new Object[0] : new Object[]{after.readyAt(), after.readyAt(), after.sessionId().toString()});
    }

    @Override
    public boolean available(UUID sessionId) {
        return recovery.available(sessionId);
    }

    @Override
    public Optional<EventRecord> event(Head head) {
        return query("""
                SELECT BIN_TO_UUID(event_id), format_version FROM live_round_outbox_events
                WHERE session_id=UUID_TO_BIN(?) AND round_version=?
                """, (row, index) -> new EventRecord(UUID.fromString(row.getString(1)), row.getInt(2)),
                head.sessionId().toString(), head.sequence());
    }

    @Override
    public TransportAcceptance acceptForTransport(UUID sessionId, long sequence, UUID eventId, int formatVersion) {
        if (!recovery.available(sessionId)) return TransportAcceptance.UNCONFIRMED;
        var key = new Object[]{sessionId.toString(), sequence, eventId.toString(), formatVersion};
        String acceptedAt = """
                SELECT transport_accepted_at IS NOT NULL FROM live_round_outbox_events
                WHERE session_id=UUID_TO_BIN(?) AND round_version=? AND event_id=UUID_TO_BIN(?)
                    AND format_version=?
                """;
        var locked = query(acceptedAt + " FOR UPDATE SKIP LOCKED", (row, index) -> row.getBoolean(1), key);
        if (locked.isEmpty()) {
            // A committed marker proves acceptance. A skipped row with no marker may be committing one now.
            return query(acceptedAt, (row, index) -> row.getBoolean(1)
                    ? TransportAcceptance.REPEATED : TransportAcceptance.UNCONFIRMED, key).orElse(TransportAcceptance.MISSING);
        }
        if (locked.get()) return TransportAcceptance.REPEATED;
        int updated = update("""
                UPDATE live_round_outbox_events SET transport_accepted_at=UTC_TIMESTAMP(6)
                WHERE session_id=UUID_TO_BIN(?) AND round_version=? AND event_id=UUID_TO_BIN(?)
                    AND format_version=? AND transport_accepted_at IS NULL
                """, key);
        if (updated != 1) throw new IllegalStateException("Locked Live event acceptance did not complete");
        return TransportAcceptance.FIRST;
    }

    @Override
    public List<ReplayEvent> replay(UUID sessionId, long afterSequence, long throughSequence, int limit) {
        try {
            return sql.query("""
                    SELECT BIN_TO_UUID(event_id), round_version, format_version,
                           GREATEST(0, TIMESTAMPDIFF(MICROSECOND, queued_at, UTC_TIMESTAMP(6)))
                    FROM live_round_outbox_events FORCE INDEX (PRIMARY)
                    WHERE session_id=UUID_TO_BIN(?) AND round_version>? AND round_version<=?
                    ORDER BY round_version LIMIT ?
                    """, ps -> bind(ps, new Object[]{sessionId.toString(), afterSequence, throughSequence, limit}),
                    (row, index) -> new ReplayEvent(UUID.fromString(row.getString(1)), row.getLong(2), row.getInt(3),
                            row.getLong(4)));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    public void claim(Head head, UUID token, int availableInSeconds) {
        update("""
                UPDATE live_round_outbox_streams
                SET attempts=attempts+1, claim_token=UUID_TO_BIN(?), ready_at=TIMESTAMPADD(SECOND, ?, UTC_TIMESTAMP(6))
                WHERE session_id=UUID_TO_BIN(?)
                """, token.toString(), availableInSeconds, head.sessionId().toString());
    }

    @Override
    public boolean lockClaim(Head head, UUID token) {
        return query("""
                SELECT 1 FROM live_round_outbox_streams
                WHERE session_id=UUID_TO_BIN(?) AND head_version=? AND claim_token=UUID_TO_BIN(?) FOR UPDATE
                """, (row, index) -> true, head.sessionId().toString(), head.sequence(), token.toString()).isPresent();
    }

    @Override
    public long acknowledge(Head head) {
        var session = head.sessionId().toString();
        // MySQL samples UTC_TIMESTAMP at statement start. The claim lock is already held here.
        var acknowledgement = query("""
                SELECT next_event.round_version, next_event.queued_at,
                       GREATEST(0, TIMESTAMPDIFF(MICROSECOND, s.head_queued_at, UTC_TIMESTAMP(6)))
                FROM live_round_outbox_streams s
                LEFT JOIN (SELECT round_version, queued_at FROM live_round_outbox_events
                           WHERE session_id=UUID_TO_BIN(?) AND round_version>? ORDER BY round_version LIMIT 1) next_event ON TRUE
                WHERE s.session_id=UUID_TO_BIN(?)
                """, (row, index) -> new Acknowledgement(row.getObject(1, Long.class),
                row.getObject(2, LocalDateTime.class), row.getLong(3)), session, head.sequence(), session).orElseThrow();
        update("""
                UPDATE live_round_outbox_streams
                SET last_delivered_version=?, head_version=?, head_queued_at=?, ready_at=?, claim_token=NULL, attempts=0
                WHERE session_id=UUID_TO_BIN(?)
                """, head.sequence(), acknowledgement.nextVersion(), acknowledgement.nextQueuedAt(),
                acknowledgement.nextQueuedAt(), session);
        return acknowledgement.ageMicros();
    }

    @Override
    public void retry(Head head, int delaySeconds) {
        update("""
                UPDATE live_round_outbox_streams
                SET claim_token=NULL, ready_at=TIMESTAMPADD(SECOND, ?, UTC_TIMESTAMP(6))
                WHERE session_id=UUID_TO_BIN(?)
                """, delaySeconds, head.sessionId().toString());
    }

    @Override
    public void deadLetter(Head head, DeadLetter reason) {
        update("""
                UPDATE live_round_outbox_streams
                SET claim_token=NULL, ready_at=NULL, dead_letter_reason=?, dead_lettered_at=UTC_TIMESTAMP(6)
                WHERE session_id=UUID_TO_BIN(?)
                """, reason.name(), head.sessionId().toString());
    }

    @Override
    public Backlog backlog() {
        return query("""
                SELECT COUNT(*), COALESCE(TIMESTAMPDIFF(SECOND, MIN(head_queued_at), UTC_TIMESTAMP(6)), 0),
                    EXISTS(SELECT 1 FROM live_round_outbox_streams FORCE INDEX (ix_live_round_outbox_quarantine)
                           WHERE dead_lettered_at IS NOT NULL)
                FROM (SELECT head_queued_at FROM live_round_outbox_streams WHERE head_queued_at IS NOT NULL
                      ORDER BY head_queued_at LIMIT 1001) AS oldest_heads
                """, (row, index) -> new Backlog(row.getInt(1), Math.max(0, row.getLong(2)), row.getBoolean(3))).orElseThrow();
    }

    private <T> Optional<T> query(String statement, RowMapper<T> mapper, Object... values) {
        try {
            return sql.query(statement, ps -> bind(ps, values), mapper).stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private int update(String statement, Object... values) {
        try {
            return sql.update(statement, ps -> bind(ps, values));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private static void bind(PreparedStatement statement, Object[] values) throws SQLException {
        for (int index = 0; index < values.length; index++) {
            statement.setObject(index + 1, values[index]);
        }
    }

    private record Acknowledgement(Long nextVersion, LocalDateTime nextQueuedAt, long ageMicros) { }
}
