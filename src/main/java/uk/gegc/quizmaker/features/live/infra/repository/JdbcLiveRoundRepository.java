package uk.gegc.quizmaker.features.live.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress.Phase;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress.Round;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcLiveRoundRepository implements LiveRoundRepository {
    static final int EVENT_VERSION = 1;
    private static final String COLUMNS = """
            SELECT BIN_TO_UUID(session_id) session_id, BIN_TO_UUID(revision_id) revision_id,
                   event_version, state_version, BIN_TO_UUID(command_id) command_id, operation,
                   BIN_TO_UUID(actor_id) actor_id,
                   phase, round_number, BIN_TO_UUID(item_id) item_id, item_position, opened_at, deadline, closed_at,
            """;

    private final JdbcTemplate sql;

    public JdbcLiveRoundRepository(JdbcTemplate sql) {
        this.sql = sql;
    }

    @Override
    public Optional<Transition> latest(UUID sessionId) {
        return read(COLUMNS + """
                NULL AS audit_reason FROM live_round_transitions
                WHERE session_id=UUID_TO_BIN(?) ORDER BY state_version DESC LIMIT 1
                """, sessionId.toString());
    }

    @Override
    public Optional<Transition> receipt(UUID sessionId, UUID commandId) {
        return read(COLUMNS + """
                audit_reason FROM live_round_transitions
                WHERE session_id=UUID_TO_BIN(?) AND command_id=UUID_TO_BIN(?)
                """, sessionId.toString(), commandId.toString());
    }

    @Override
    public boolean hasOutstandingAnswers(LiveRoundProgress opening) {
        var round = opening.round();
        try {
            // Match LiveRoundEligibility, including the timestamp fallback for retained pre-V172 memberships.
            return sql.query("""
                    SELECT EXISTS (
                        SELECT 1 FROM live_memberships m
                        WHERE m.session_id=UUID_TO_BIN(?) AND m.terminal_kind IS NULL
                          AND (m.admitted_round_version<?
                               OR (m.admitted_round_version IS NULL AND m.admitted_at<=?))
                          AND NOT EXISTS (
                              SELECT 1 FROM live_round_responses r
                              WHERE r.session_id=m.session_id AND r.membership_id=m.id
                                AND r.round_number=? AND r.round_version=? AND r.item_id=UUID_TO_BIN(?)
                          )
                    )
                    """, statement -> {
                statement.setString(1, opening.sessionId().toString());
                statement.setLong(2, opening.version());
                statement.setObject(3, utc(round.openedAt()));
                statement.setInt(4, round.number());
                statement.setLong(5, opening.version());
                statement.setString(6, round.itemId().toString());
            }, rows -> {
                if (!rows.next()) throw new LiveRoundException(LiveRoundException.Reason.UNAVAILABLE);
                return rows.getBoolean(1);
            });
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    public void append(Transition transition) {
        var progress = transition.progress();
        var round = progress.round();
        try {
            // Bind the audit reason directly so Spring's argument tracer does not log it.
            sql.update("""
                    INSERT INTO live_round_transitions (
                        session_id, revision_id, state_version, command_id, operation, actor_id,
                        audit_reason, phase, round_number, item_id, item_position, opened_at, deadline, closed_at,
                        event_version
                    ) VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), ?, UUID_TO_BIN(?), ?, UUID_TO_BIN(?),
                              ?, ?, ?, UUID_TO_BIN(?), ?, ?, ?, ?, ?)
                    """, statement -> {
                statement.setString(1, progress.sessionId().toString());
                statement.setString(2, transition.revisionId().toString());
                statement.setLong(3, progress.version());
                statement.setString(4, transition.commandId().toString());
                statement.setString(5, transition.operation().name());
                statement.setString(6, transition.actorId() == null ? null : transition.actorId().toString());
                statement.setString(7, transition.auditReason());
                statement.setString(8, progress.phase().name());
                statement.setInt(9, round.number());
                statement.setString(10, round.itemId().toString());
                statement.setInt(11, transition.itemPosition());
                statement.setObject(12, utc(round.openedAt()));
                statement.setObject(13, utc(round.deadline()));
                statement.setObject(14, utc(round.closedAt()));
                statement.setInt(15, EVENT_VERSION);
            });
            indexRecovery(progress.sessionId(), progress.version(), progress.phase() == Phase.OPEN ? round.deadline() : null);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    public Optional<UUID> lastSession() {
        return query("""
                SELECT BIN_TO_UUID(id) AS id FROM live_sessions ORDER BY live_sessions.id DESC LIMIT 1
                """, (row, index) -> uuid(row, "id")).stream().findFirst();
    }

    @Override
    public List<IndexEntry> recoveryIndexPage(UUID after, UUID through, int limit) {
        String prefix = """
                SELECT BIN_TO_UUID(page.id) AS id, CASE
                    WHEN page.state_version<>1 THEN FALSE
                    WHEN page.recovery_round_version IS NULL THEN TRUE
                    WHEN EXISTS (
                        SELECT 1 FROM live_round_transitions successor
                        WHERE successor.session_id=page.id
                          AND successor.state_version=page.recovery_round_version+1
                    ) THEN TRUE
                    ELSE page.recovery_round_version>1 AND NOT EXISTS (
                        SELECT 1 FROM live_round_transitions indexed_round
                        WHERE indexed_round.session_id=page.id
                          AND indexed_round.state_version=page.recovery_round_version
                          AND (page.recovery_deadline <=> CASE WHEN indexed_round.phase='OPEN'
                                   THEN indexed_round.deadline ELSE NULL END)
                    )
                END AS needs_repair
                FROM (
                    SELECT id, state_version, recovery_round_version, recovery_deadline FROM live_sessions
                    WHERE id<=UUID_TO_BIN(?)
                """;
        // Transition versions advance by one. Probe exact journal keys before rebuilding a flagged session.
        // The derived page bounds physical reads even when most sessions have nothing to repair.
        String suffix = " ORDER BY live_sessions.id LIMIT ?) page ORDER BY page.id";
        RowMapper<IndexEntry> mapper = (row, index) -> new IndexEntry(uuid(row, "id"), row.getBoolean("needs_repair"));
        if (after == null) return query(prefix + suffix, mapper, through.toString(), limit);
        return query(prefix + " AND id>UUID_TO_BIN(?)" + suffix, mapper, through.toString(), after.toString(), limit);
    }

    @Override
    public Optional<DuePosition> lastDue() {
        return query("""
                SELECT BIN_TO_UUID(id) AS id, recovery_deadline
                FROM live_sessions FORCE INDEX (ix_live_recovery_due)
                WHERE recovery_deadline<=UTC_TIMESTAMP(6)
                ORDER BY recovery_deadline DESC, live_sessions.id DESC LIMIT 1
                """, (row, index) -> mapDuePosition(row)).stream().findFirst();
    }

    @Override
    public List<Due> due(DuePosition after, DuePosition through, int limit) {
        String query = """
                SELECT BIN_TO_UUID(id) AS id, recovery_deadline, recovery_round_version,
                       BIN_TO_UUID(recovery_command_id) AS recovery_command_id
                FROM live_sessions FORCE INDEX (ix_live_recovery_due)
                WHERE recovery_deadline<=UTC_TIMESTAMP(6)
                  AND (recovery_deadline<? OR (recovery_deadline=? AND id<=UUID_TO_BIN(?)))
                """;
        String order = " ORDER BY recovery_deadline, live_sessions.id LIMIT ?";
        var end = utc(through.deadline());
        if (after == null) return query(query + order, (row, index) -> mapDue(row),
                end, end, through.sessionId().toString(), limit);
        return query(query + """
                 AND (recovery_deadline>? OR (recovery_deadline=? AND id>UUID_TO_BIN(?)))
                """ + order, (row, index) -> mapDue(row), end, end, through.sessionId().toString(),
                utc(after.deadline()), utc(after.deadline()),
                after.sessionId().toString(), limit);
    }

    @Override
    public void indexRecovery(UUID sessionId, long version, Instant deadline) {
        try {
            // Assign command first. MySQL evaluates single-table assignments left to right.
            sql.update("""
                    UPDATE live_sessions SET recovery_command_id=CASE
                        WHEN CAST(? AS DATETIME(6)) IS NULL THEN NULL
                        WHEN recovery_round_version=? AND recovery_command_id IS NOT NULL THEN recovery_command_id
                        ELSE UUID_TO_BIN(?) END,
                        recovery_round_version=?, recovery_deadline=?
                    WHERE id=UUID_TO_BIN(?)
                    """, utc(deadline), version, UUID.randomUUID().toString(), version, utc(deadline), sessionId.toString());
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private <T> List<T> query(String query, RowMapper<T> mapper, Object... arguments) {
        try {
            return sql.query(query, mapper, arguments);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private static Due mapDue(ResultSet row) throws SQLException {
        return new Due(mapDuePosition(row), row.getLong("recovery_round_version"), uuid(row, "recovery_command_id"));
    }

    private static DuePosition mapDuePosition(ResultSet row) throws SQLException {
        return new DuePosition(instant(row, "recovery_deadline"), uuid(row, "id"));
    }

    private Optional<Transition> read(String query, String... arguments) {
        try {
            return sql.query(query, (rows, index) -> map(rows), (Object[]) arguments).stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private static Transition map(ResultSet row) throws SQLException {
        if (row.getInt("event_version") != EVENT_VERSION) {
            throw new LiveRoundException(LiveRoundException.Reason.UNSUPPORTED_EVENT_VERSION);
        }
        var round = new Round(row.getInt("round_number"), uuid(row, "item_id"),
                instant(row, "opened_at"), instant(row, "deadline"), instant(row, "closed_at"));
        var progress = new LiveRoundProgress(uuid(row, "session_id"), row.getLong("state_version"),
                Phase.valueOf(row.getString("phase")), round);
        return new Transition(uuid(row, "revision_id"), row.getInt("item_position"), uuid(row, "command_id"),
                Operation.valueOf(row.getString("operation")), uuid(row, "actor_id"), row.getString("audit_reason"),
                progress);
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        LocalDateTime value = row.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
