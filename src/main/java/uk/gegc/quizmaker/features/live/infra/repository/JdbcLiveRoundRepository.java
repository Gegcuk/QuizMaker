package uk.gegc.quizmaker.features.live.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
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
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcLiveRoundRepository implements LiveRoundRepository {
    private static final int EVENT_VERSION = 1;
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
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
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
