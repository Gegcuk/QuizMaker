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
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveMembershipEnd;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.Mode;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.State;
import uk.gegc.quizmaker.features.live.domain.repository.LiveAdmissionRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.UNAVAILABLE;

@Repository
public class JdbcLiveAdmissionRepository implements LiveAdmissionRepository {
    static final String MEMBERSHIP_COLUMNS = """
            BIN_TO_UUID(id) id, BIN_TO_UUID(grant_id) grant_id, BIN_TO_UUID(command_id) command_id,
                   admitted_at, membership_version, terminal_kind, BIN_TO_UUID(participant_id) participant_id,
                   BIN_TO_UUID(terminal_command_id) terminal_command_id,
                   BIN_TO_UUID(terminal_actor_id) terminal_actor_id, terminal_at
            """;
    private static final String MEMBERSHIP = "SELECT " + MEMBERSHIP_COLUMNS + """
            FROM live_memberships WHERE session_id=UUID_TO_BIN(?) AND
            """;
    private final JdbcTemplate jdbc;

    public JdbcLiveAdmissionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Lobby> lockLobby(UUID sessionId, LobbyLock lock) {
        String clause = switch (lock) {
            case SHARED -> "FOR SHARE";
            case EXCLUSIVE -> "FOR UPDATE";
        };
        return find("""
                SELECT started_at, capacity, created_at, mode FROM live_sessions
                WHERE id=UUID_TO_BIN(?)
                """ + clause, (row, index) -> new Lobby(
                row.getObject("started_at") == null ? State.CREATED : State.STARTED,
                row.getInt("capacity"), instant(row, "created_at"), Mode.valueOf(row.getString("mode"))), sessionId.toString());
    }

    @Override
    public boolean insertGrantIfUnexpired(UUID id, UUID sessionId, UUID participantId, byte[] digest, Instant expiresAt) {
        var expiry = utc(expiresAt);
        return update("""
                INSERT INTO live_join_grants(id, session_id, participant_id, credential_digest, expires_at)
                SELECT UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?
                WHERE CAST(? AS DATETIME(6)) > UTC_TIMESTAMP(6)
                """, id.toString(), sessionId.toString(), participantId.toString(), digest, expiry, expiry) == 1;
    }

    @Override
    public boolean revokeGrant(UUID sessionId, UUID grantId) {
        int updated = update("""
                UPDATE live_join_grants SET revoked_at=UTC_TIMESTAMP(6)
                WHERE id=UUID_TO_BIN(?) AND session_id=UUID_TO_BIN(?) AND revoked_at IS NULL
                """, grantId.toString(), sessionId.toString());
        return updated == 1 || find("""
                SELECT 1 FROM live_join_grants WHERE id=UUID_TO_BIN(?) AND session_id=UUID_TO_BIN(?)
                """, (row, index) -> row.getInt(1), grantId.toString(), sessionId.toString()).isPresent();
    }

    @Override
    public Optional<Grant> grant(UUID sessionId, UUID participantId, byte[] digest) {
        return find("""
                SELECT BIN_TO_UUID(id) id, expires_at, revoked_at, UTC_TIMESTAMP(6) checked_at
                FROM live_join_grants
                WHERE credential_digest=? AND session_id=UUID_TO_BIN(?) AND participant_id=UUID_TO_BIN(?)
                """, (row, index) -> new Grant(id(row, "id"), instant(row, "expires_at"),
                instant(row, "revoked_at"), instant(row, "checked_at")),
                digest, sessionId.toString(), participantId.toString());
    }

    @Override
    public Optional<Receipt> receipt(UUID sessionId, UUID participantId) {
        return find(MEMBERSHIP + " participant_id=UUID_TO_BIN(?)", JdbcLiveAdmissionRepository::membership,
                sessionId.toString(), participantId.toString());
    }

    @Override
    public Optional<Receipt> lockReceipt(UUID sessionId, UUID participantId) {
        return find(MEMBERSHIP + " participant_id=UUID_TO_BIN(?) FOR UPDATE", JdbcLiveAdmissionRepository::membership,
                sessionId.toString(), participantId.toString());
    }

    @Override
    public Optional<Receipt> receiptByMembership(UUID sessionId, UUID membershipId) {
        return find(MEMBERSHIP + " id=UUID_TO_BIN(?)", JdbcLiveAdmissionRepository::membership,
                sessionId.toString(), membershipId.toString());
    }

    @Override
    public boolean endMembership(UUID sessionId, UUID membershipId, Termination termination, long roundVersion) {
        return update("""
                UPDATE live_memberships
                SET membership_version=1, terminal_kind=?, terminal_command_id=UUID_TO_BIN(?),
                    terminal_actor_id=UUID_TO_BIN(?), terminal_at=?, terminal_round_version=?
                WHERE id=UUID_TO_BIN(?) AND session_id=UUID_TO_BIN(?) AND membership_version=0
                """, termination.reason().name(), termination.commandId().toString(), termination.actorId().toString(),
                utc(termination.endedAt()), roundVersion, membershipId.toString(), sessionId.toString()) == 1;
    }

    static Receipt membership(ResultSet row, int index) throws SQLException {
        int version = row.getInt("membership_version");
        if (row.wasNull()) throw new LiveAdmissionException(UNAVAILABLE);
        var admittedAt = instant(row, "admitted_at");
        var termination = readTermination(row, version, admittedAt);
        return new Receipt(id(row, "id"), id(row, "grant_id"), id(row, "command_id"), admittedAt, version, termination);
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
                (row, index) -> row.getInt(1), sessionId.toString()).orElseThrow();
    }

    @Override
    public void insertMembership(UUID sessionId, UUID participantId, Receipt receipt) {
        update("""
                INSERT INTO live_memberships(id, session_id, participant_id, grant_id, command_id, admitted_at)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), ?)
                """, receipt.id().toString(), sessionId.toString(), participantId.toString(), receipt.grantId().toString(),
                receipt.commandId().toString(), utc(receipt.admittedAt()));
    }

    private <T> Optional<T> find(String sql, RowMapper<T> mapper, Object... args) {
        try {
            return jdbc.query(sql, mapper, args).stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private int update(String sql, Object... args) {
        try {
            return jdbc.update(sql, args);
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
