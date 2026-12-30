package uk.gegc.quizmaker.features.live.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.live.application.LiveRecoveryAccess;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveMembershipEnd;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundEligibility;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.Mode;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.State;
import uk.gegc.quizmaker.features.live.domain.repository.LiveAdmissionRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.UNAVAILABLE;

@Repository
public class JdbcLiveAdmissionRepository implements LiveAdmissionRepository {
    static final String MEMBERSHIP_COLUMNS = """
            BIN_TO_UUID(id) id, BIN_TO_UUID(grant_id) grant_id, BIN_TO_UUID(command_id) command_id,
                   admitted_at, admitted_round_version, membership_version, terminal_kind, BIN_TO_UUID(participant_id) participant_id,
                   BIN_TO_UUID(terminal_command_id) terminal_command_id,
                   BIN_TO_UUID(terminal_actor_id) terminal_actor_id, terminal_at
            """;
    private static final String MEMBERSHIP = "SELECT " + MEMBERSHIP_COLUMNS + """
            FROM live_memberships WHERE session_id=UUID_TO_BIN(?) AND
            """;
    private final JdbcTemplate jdbc;
    private final LiveRecoveryAccess recovery;

    public JdbcLiveAdmissionRepository(JdbcTemplate jdbc, LiveRecoveryAccess recovery) {
        this.recovery = recovery;
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Lobby> lockLobby(UUID sessionId, LobbyLock lock) {
        String clause = switch (lock) {
            case SHARED -> "FOR SHARE";
            case EXCLUSIVE -> "FOR UPDATE";
        };
        var lobby = find("""
                SELECT started_at, capacity, created_at, mode, config_version, team_count FROM live_sessions
                WHERE id=UUID_TO_BIN(?)
                  AND NOT EXISTS (SELECT 1 FROM live_retention_receipts r
                                  WHERE r.session_id=live_sessions.id AND r.kind='ROUNDS')
                """ + clause, keys(sessionId), (row, index) -> new Lobby(
                row.getObject("started_at") == null ? State.CREATED : State.STARTED,
                row.getInt("capacity"), instant(row, "created_at"), storedMode(row.getString("mode")),
                row.getInt("config_version"), row.getObject("team_count", Integer.class)));
        if (lobby.isPresent() && !recovery.available(sessionId)) throw new LiveAdmissionException(UNAVAILABLE);
        return lobby;
    }

    private static Optional<Mode> storedMode(String value) {
        for (Mode mode : Mode.values()) {
            if (mode.name().equals(value)) return Optional.of(mode);
        }
        return Optional.empty();
    }

    @Override
    public boolean insertGrantIfUnexpired(UUID id, UUID sessionId, UUID participantId, byte[] digest, Instant expiresAt) {
        var expiry = utc(expiresAt);
        return update("""
                INSERT INTO live_join_grants(id, session_id, participant_id, credential_digest, expires_at)
                SELECT UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?
                WHERE CAST(? AS DATETIME(6)) > UTC_TIMESTAMP(6)
                """, statement -> {
            statement.setString(1, id.toString());
            statement.setString(2, sessionId.toString());
            statement.setString(3, participantId.toString());
            statement.setBytes(4, digest);
            statement.setObject(5, expiry);
            statement.setObject(6, expiry);
        }) == 1;
    }

    @Override
    public boolean revokeGrant(UUID sessionId, UUID grantId) {
        int updated = update("""
                UPDATE live_join_grants SET revoked_at=UTC_TIMESTAMP(6)
                WHERE id=UUID_TO_BIN(?) AND session_id=UUID_TO_BIN(?) AND revoked_at IS NULL
                """, keys(grantId, sessionId));
        return updated == 1 || find("""
                SELECT 1 FROM live_join_grants WHERE id=UUID_TO_BIN(?) AND session_id=UUID_TO_BIN(?)
                """, keys(grantId, sessionId), (row, index) -> row.getInt(1)).isPresent();
    }

    @Override
    public Optional<Grant> grant(UUID sessionId, UUID participantId, byte[] digest) {
        return find("""
                SELECT BIN_TO_UUID(id) id, expires_at, revoked_at, UTC_TIMESTAMP(6) checked_at
                FROM live_join_grants
                WHERE credential_digest=? AND session_id=UUID_TO_BIN(?) AND participant_id=UUID_TO_BIN(?)
                """, statement -> {
            statement.setBytes(1, digest);
            statement.setString(2, sessionId.toString());
            statement.setString(3, participantId.toString());
        }, (row, index) -> new Grant(id(row, "id"), instant(row, "expires_at"),
                instant(row, "revoked_at"), instant(row, "checked_at")));
    }

    @Override
    public Optional<Receipt> receipt(UUID sessionId, UUID participantId) {
        return find(MEMBERSHIP + " participant_id=UUID_TO_BIN(?)", keys(sessionId, participantId),
                JdbcLiveAdmissionRepository::membership);
    }

    @Override
    public Optional<Receipt> lockReceipt(UUID sessionId, UUID participantId) {
        return find(MEMBERSHIP + " participant_id=UUID_TO_BIN(?) FOR UPDATE", keys(sessionId, participantId),
                JdbcLiveAdmissionRepository::membership);
    }

    @Override
    public Optional<Receipt> receiptByMembership(UUID sessionId, UUID membershipId) {
        return find(MEMBERSHIP + " id=UUID_TO_BIN(?)", keys(sessionId, membershipId),
                JdbcLiveAdmissionRepository::membership);
    }

    @Override
    public boolean endMembership(UUID sessionId, UUID membershipId, Termination termination, long roundVersion) {
        return update("""
                UPDATE live_memberships
                SET membership_version=1, terminal_kind=?, terminal_command_id=UUID_TO_BIN(?),
                    terminal_actor_id=UUID_TO_BIN(?), terminal_at=?, terminal_round_version=?
                WHERE id=UUID_TO_BIN(?) AND session_id=UUID_TO_BIN(?) AND membership_version=0
                """, statement -> {
            statement.setString(1, termination.reason().name());
            statement.setString(2, termination.commandId().toString());
            statement.setString(3, termination.actorId().toString());
            statement.setObject(4, utc(termination.endedAt()));
            statement.setLong(5, roundVersion);
            statement.setString(6, membershipId.toString());
            statement.setString(7, sessionId.toString());
        }) == 1;
    }

    static Receipt membership(ResultSet row, int index) throws SQLException {
        int version = row.getInt("membership_version");
        if (row.wasNull()) throw new LiveAdmissionException(UNAVAILABLE);
        var admittedAt = instant(row, "admitted_at");
        var termination = readTermination(row, version, admittedAt);
        var eligibility = new LiveRoundEligibility(admittedAt, row.getObject("admitted_round_version", Long.class));
        return new Receipt(id(row, "id"), id(row, "grant_id"), id(row, "command_id"), eligibility, version, termination);
    }

    private static Termination readTermination(ResultSet row, int version, Instant admittedAt) throws SQLException {
        String kind = row.getString("terminal_kind");
        String command = row.getString("terminal_command_id");
        String actor = row.getString("terminal_actor_id");
        Instant endedAt = instant(row, "terminal_at");
        if (version == Receipt.ADMITTED_VERSION && kind == null && command == null && actor == null && endedAt == null) {
            return null;
        }
        if (version != Receipt.ENDED_VERSION || kind == null || command == null || actor == null
                || endedAt == null || endedAt.isBefore(admittedAt)) {
            throw new LiveAdmissionException(UNAVAILABLE);
        }
        var reason = switch (kind) {
            case "LEFT" -> LiveMembershipEnd.LEFT;
            case "REMOVED" -> LiveMembershipEnd.REMOVED;
            default -> throw new LiveAdmissionException(UNAVAILABLE);
        };
        if (reason == LiveMembershipEnd.LEFT && !actor.equals(row.getString("participant_id"))) {
            throw new LiveAdmissionException(UNAVAILABLE);
        }
        return new Termination(UUID.fromString(command), UUID.fromString(actor), reason, endedAt);
    }

    @Override
    public int occupiedSeats(UUID sessionId) {
        return find("SELECT COUNT(*) FROM live_memberships WHERE session_id=UUID_TO_BIN(?)",
                keys(sessionId), (row, index) -> row.getInt(1)).orElseThrow();
    }

    @Override
    public void insertMembership(UUID sessionId, UUID participantId, Receipt receipt) {
        update("""
                INSERT INTO live_memberships(id, session_id, participant_id, grant_id, command_id, admitted_at, admitted_round_version)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?)
                """, statement -> {
            statement.setString(1, receipt.id().toString());
            statement.setString(2, sessionId.toString());
            statement.setString(3, participantId.toString());
            statement.setString(4, receipt.grantId().toString());
            statement.setString(5, receipt.commandId().toString());
            statement.setObject(6, utc(receipt.admittedAt()));
            statement.setObject(7, receipt.eligibility().admittedRoundVersion(), java.sql.Types.BIGINT);
        });
    }

    // Direct bindings keep membership, account and grant data out of Spring JDBC parameter TRACE.
    private static PreparedStatementSetter keys(UUID... identifiers) {
        return statement -> {
            for (int index = 0; index < identifiers.length; index++) {
                statement.setString(index + 1, identifiers[index].toString());
            }
        };
    }

    private <T> Optional<T> find(String sql, PreparedStatementSetter parameters, RowMapper<T> mapper) {
        try {
            return jdbc.query(sql, parameters, mapper).stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private int update(String sql, PreparedStatementSetter parameters) {
        try {
            return jdbc.update(sql, parameters);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private static UUID id(ResultSet row, String column) throws SQLException {
        return UUID.fromString(row.getString(column));
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var result = row.getObject(column, LocalDateTime.class);
        return result == null ? null : result.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
