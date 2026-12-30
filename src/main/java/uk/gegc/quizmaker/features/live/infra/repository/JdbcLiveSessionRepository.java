package uk.gegc.quizmaker.features.live.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.live.application.LiveRecoveryAccess;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.StandingsPolicy;
import uk.gegc.quizmaker.features.live.domain.model.LiveSessionException;
import uk.gegc.quizmaker.features.live.domain.repository.LiveSessionRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static uk.gegc.quizmaker.features.live.domain.model.LiveSessionException.Reason.CONFLICT;
import static uk.gegc.quizmaker.features.live.domain.model.LiveSessionException.Reason.UNAVAILABLE;

@Repository
public class JdbcLiveSessionRepository implements LiveSessionRepository {
    private static final String COLUMNS = """
            SELECT BIN_TO_UUID(id) id, BIN_TO_UUID(host_id) host_id, BIN_TO_UUID(quiz_id) quiz_id,
                   BIN_TO_UUID(revision_id) revision_id, mode, config_version, capacity, round_seconds, standings_policy, team_count,
                   state_version, created_at, started_at, BIN_TO_UUID(start_command_id) start_command_id
            FROM live_sessions
            WHERE NOT EXISTS (SELECT 1 FROM live_retention_receipts r
                              WHERE r.session_id=live_sessions.id AND r.kind='ROUNDS')
            """;
    private static final String BY_CREATE = COLUMNS
            + "AND host_id=UUID_TO_BIN(:host) AND create_command_id=UUID_TO_BIN(:command)";
    private static final String BY_SESSION = COLUMNS
            + "AND id=UUID_TO_BIN(:id) AND quiz_id=UUID_TO_BIN(:quiz) AND host_id=UUID_TO_BIN(:host)";

    private final NamedParameterJdbcTemplate sql;
    private final LiveRecoveryAccess recovery;

    public JdbcLiveSessionRepository(NamedParameterJdbcTemplate sql, LiveRecoveryAccess recovery) {
        this.recovery = recovery;
        this.sql = sql;
    }

    @Override
    public Instant currentTime() {
        return safe(() -> sql.getJdbcOperations().queryForObject("SELECT UTC_TIMESTAMP(6)", LocalDateTime.class))
                .toInstant(ZoneOffset.UTC);
    }

    @Override
    public Optional<LiveSession> findCreated(UUID hostId, UUID commandId) {
        return find(BY_CREATE, createKey(hostId, commandId)).map(StartState::session);
    }

    @Override
    public LiveSession insertOrFindCreated(LiveSession candidate, UUID commandId) {
        // The host/command unique key arbitrates concurrent creates. The winner's fields are immutable.
        safe(() -> sql.update("""
                INSERT INTO live_sessions (id, host_id, quiz_id, revision_id, create_command_id,
                    mode, config_version, capacity, round_seconds, standings_policy, team_count, created_at)
                VALUES (UUID_TO_BIN(:id), UUID_TO_BIN(:host), UUID_TO_BIN(:quiz), UUID_TO_BIN(:revision),
                    UUID_TO_BIN(:command), :mode, :format, :capacity, :roundSeconds, :policy, NULLIF(:teamCount, 0), :created)
                ON DUPLICATE KEY UPDATE id=id
                """, Map.ofEntries(Map.entry("id", candidate.id().toString()), Map.entry("host", candidate.hostId().toString()),
                Map.entry("quiz", candidate.quizId().toString()), Map.entry("revision", candidate.revisionId().toString()),
                Map.entry("command", commandId.toString()), Map.entry("mode", candidate.settings().mode().name()),
                Map.entry("format", LiveSession.Settings.VERSION), Map.entry("capacity", candidate.settings().capacity()),
                Map.entry("roundSeconds", candidate.settings().roundSeconds()),
                Map.entry("teamCount", candidate.settings().teamCount() == null ? 0 : candidate.settings().teamCount()),
                Map.entry("policy", candidate.settings().standingsPolicy().name()),
                Map.entry("created", utc(candidate.createdAt())))));
        return find(BY_CREATE + " FOR UPDATE", createKey(candidate.hostId(), commandId))
                .map(StartState::session).orElseThrow(() -> new LiveSessionException(UNAVAILABLE));
    }

    @Override
    public Optional<LiveSession> read(UUID quizId, UUID sessionId, UUID hostId) {
        return find(BY_SESSION, sessionKey(quizId, sessionId, hostId)).map(StartState::session);
    }

    @Override
    public Optional<LiveSession> lockForHostSnapshot(UUID quizId, UUID sessionId, UUID hostId) {
        return find(BY_SESSION + " FOR SHARE", sessionKey(quizId, sessionId, hostId)).map(StartState::session);
    }

    @Override
    public Optional<StartState> lockForStart(UUID quizId, UUID sessionId, UUID hostId) {
        return find(BY_SESSION + " FOR UPDATE", sessionKey(quizId, sessionId, hostId));
    }

    @Override
    public Optional<LiveSession> lockForRoundExpiry(UUID sessionId) {
        return find(COLUMNS + "AND id=UUID_TO_BIN(:id) FOR UPDATE", Map.of("id", sessionId.toString()))
                .map(StartState::session);
    }

    @Override
    public Optional<LiveSession> tryLockForRoundRecovery(UUID sessionId) {
        return find(COLUMNS + "AND id=UUID_TO_BIN(:id) FOR UPDATE SKIP LOCKED",
                Map.of("id", sessionId.toString())).map(StartState::session);
    }

    @Override
    public LiveSession start(LiveSession current, UUID commandId) {
        // Join and start hold the same lobby lock. Bound the timestamp by the already committed timeline.
        int count = safe(() -> sql.update("""
                UPDATE live_sessions
                SET state_version=1, start_command_id=UUID_TO_BIN(:command),
                    started_at=GREATEST(UTC_TIMESTAMP(6), created_at, COALESCE((
                        SELECT MAX(admitted_at) FROM live_memberships WHERE session_id=UUID_TO_BIN(:id)
                    ), created_at))
                WHERE id=UUID_TO_BIN(:id) AND quiz_id=UUID_TO_BIN(:quiz) AND host_id=UUID_TO_BIN(:host)
                  AND state_version=0
                """, Map.of("id", current.id().toString(), "quiz", current.quizId().toString(),
                "host", current.hostId().toString(), "command", commandId.toString())));
        if (count != 1) throw new LiveSessionException(CONFLICT);
        return read(current.quizId(), current.id(), current.hostId())
                .orElseThrow(() -> new LiveSessionException(UNAVAILABLE));
    }

    private Optional<StartState> find(String query, Map<String, ?> key) {
        var result = safe(() -> sql.query(query, key, (row, index) -> mapped(row))).stream().findFirst();
        if (result.isPresent() && !recovery.available(result.get().session().id())) {
            throw new DataAccessResourceFailureException("Live recovery pending");
        }
        return result;
    }

    private static StartState mapped(ResultSet row) throws SQLException {
        if (row.getInt("config_version") != LiveSession.Settings.VERSION) throw new LiveSessionException(UNAVAILABLE);
        var settings = new LiveSession.Settings(row.getInt("capacity"), row.getInt("round_seconds"),
                standingsPolicy(row.getString("standings_policy")), row.getObject("team_count", Integer.class));
        if (!settings.mode().name().equals(row.getString("mode"))) throw new LiveSessionException(UNAVAILABLE);
        var started = row.getObject("started_at", LocalDateTime.class);
        var session = new LiveSession(id(row, "id"), id(row, "host_id"), id(row, "quiz_id"),
                id(row, "revision_id"), settings, row.getLong("state_version"),
                row.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                started == null ? null : started.toInstant(ZoneOffset.UTC));
        return new StartState(session, id(row, "start_command_id"));
    }

    private static StandingsPolicy standingsPolicy(String value) {
        for (StandingsPolicy policy : StandingsPolicy.values()) {
            if (policy.name().equals(value)) return policy;
        }
        throw new LiveSessionException(UNAVAILABLE);
    }

    private static UUID id(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    private static LocalDateTime utc(Instant time) {
        return LocalDateTime.ofInstant(time, ZoneOffset.UTC);
    }

    private static Map<String, String> createKey(UUID host, UUID command) {
        return Map.of("host", host.toString(), "command", command.toString());
    }

    private static Map<String, ?> sessionKey(UUID quiz, UUID session, UUID host) {
        return Map.of("quiz", quiz.toString(), "id", session.toString(), "host", PrivateSqlText.of(host.toString()));
    }

    private static <T> T safe(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
