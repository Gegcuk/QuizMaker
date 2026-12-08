package uk.gegc.quizmaker.features.live.infra.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.live.domain.model.LiveSessionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveTeamRoster;
import uk.gegc.quizmaker.features.live.domain.repository.LiveTeamRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static uk.gegc.quizmaker.features.live.domain.model.LiveSessionException.Reason.UNAVAILABLE;

@Repository
public class JdbcLiveTeamRepository implements LiveTeamRepository {
    private static final ObjectMapper JSON = new ObjectMapper()
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final TypeReference<Map<UUID, Integer>> ALLOCATION = new TypeReference<>() { };
    private static final String INSERT_ASSIGNMENT = """
            INSERT INTO live_team_assignments (session_id, membership_id, team_number)
            VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), ?)
            """;
    private final JdbcTemplate jdbc;

    public JdbcLiveTeamRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public LiveTeamRoster roster(UUID sessionId) {
        return safe(() -> jdbc.query("""
                SELECT r.version, r.is_locked, BIN_TO_UUID(a.membership_id) membership_id, a.team_number
                FROM live_team_rosters r LEFT JOIN live_team_assignments a ON a.session_id=r.session_id
                WHERE r.session_id=UUID_TO_BIN(?)
                """, sessionKey(sessionId), JdbcLiveTeamRepository::readRoster));
    }

    @Override
    public boolean locked(UUID sessionId) {
        return safe(() -> jdbc.query("""
                SELECT is_locked FROM live_team_rosters WHERE session_id=UUID_TO_BIN(?)
                """, sessionKey(sessionId), rows -> rows.next() && rows.getBoolean(1)));
    }

    @Override
    public List<UUID> activeMembers(UUID sessionId) {
        return safe(() -> jdbc.query("""
                SELECT BIN_TO_UUID(id) membership_id FROM live_memberships
                WHERE session_id=UUID_TO_BIN(?) AND terminal_at IS NULL
                """, sessionKey(sessionId), (row, index) -> id(row, "membership_id")));
    }

    @Override
    public Optional<SavedCommand> receipt(UUID sessionId, UUID commandId) {
        return safe(() -> jdbc.query("""
                SELECT BIN_TO_UUID(actor_id) actor_id, operation, expected_version,
                       BIN_TO_UUID(membership_id) membership_id, team_number, allocation
                FROM live_team_receipts WHERE session_id=UUID_TO_BIN(?) AND command_id=UUID_TO_BIN(?)
                """, statement -> {
            statement.setString(1, sessionId.toString());
            statement.setString(2, commandId.toString());
        }, (row, index) -> {
            var intent = new Intent(id(row, "actor_id"), Operation.valueOf(row.getString("operation")),
                    row.getLong("expected_version"), id(row, "membership_id"), row.getObject("team_number", Integer.class));
            return new SavedCommand(intent, decode(row.getString("allocation")));
        })).stream().findFirst();
    }

    @Override
    public void advance(UUID sessionId, long version, boolean locked) {
        String query = version == 1 ? """
                INSERT INTO live_team_rosters (version, is_locked, session_id) VALUES (?, ?, UUID_TO_BIN(?))
                """ : """
                UPDATE live_team_rosters SET version=?, is_locked=? WHERE session_id=UUID_TO_BIN(?) AND is_locked=FALSE
                """;
        int count = safe(() -> jdbc.update(query, statement -> {
            statement.setLong(1, version);
            statement.setBoolean(2, locked);
            statement.setString(3, sessionId.toString());
        }));
        if (count != 1) throw new LiveSessionException(UNAVAILABLE);
    }

    @Override
    public void assign(UUID sessionId, UUID memberId, int teamNumber) {
        safe(() -> jdbc.update(INSERT_ASSIGNMENT + " AS proposed ON DUPLICATE KEY UPDATE team_number=proposed.team_number",
                statement -> bindAssignment(statement, sessionId, memberId, teamNumber)));
    }

    @Override
    public void replaceAssignments(UUID sessionId, Map<UUID, Integer> assignments) {
        safe(() -> jdbc.update("DELETE FROM live_team_assignments WHERE session_id=UUID_TO_BIN(?)", sessionKey(sessionId)));
        safe(() -> jdbc.batchUpdate(INSERT_ASSIGNMENT, assignments.entrySet(), 500,
                (statement, entry) -> bindAssignment(statement, sessionId, entry.getKey(), entry.getValue())));
    }

    @Override
    public void saveReceipt(UUID sessionId, UUID commandId, SavedCommand receipt) {
        var intent = receipt.intent();
        String allocation = intent.operation() == Operation.ALLOCATE ? encode(receipt.allocation()) : null;
        safe(() -> jdbc.update("""
                INSERT INTO live_team_receipts (session_id, command_id, actor_id, operation, expected_version,
                    membership_id, team_number, allocation)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?, UUID_TO_BIN(?), ?, ?)
                """, statement -> {
            statement.setString(1, sessionId.toString());
            statement.setString(2, commandId.toString());
            statement.setString(3, intent.actorId().toString());
            statement.setString(4, intent.operation().name());
            statement.setLong(5, intent.expectedVersion());
            statement.setString(6, intent.membershipId() == null ? null : intent.membershipId().toString());
            statement.setObject(7, intent.teamNumber(), Types.SMALLINT);
            statement.setString(8, allocation);
        }));
    }

    private static LiveTeamRoster readRoster(ResultSet rows) throws SQLException {
        if (!rows.next()) return LiveTeamRoster.EMPTY;
        long version = rows.getLong("version");
        boolean locked = rows.getBoolean("is_locked");
        Map<UUID, Integer> assignments = new HashMap<>();
        do {
            UUID member = id(rows, "membership_id");
            if (member != null) assignments.put(member, rows.getInt("team_number"));
        } while (rows.next());
        return new LiveTeamRoster(version, locked, assignments);
    }

    private static void bindAssignment(PreparedStatement statement, UUID session, UUID member, int team) throws SQLException {
        statement.setString(1, session.toString());
        statement.setString(2, member.toString());
        statement.setInt(3, team);
    }

    private static PreparedStatementSetter sessionKey(UUID sessionId) {
        return statement -> statement.setString(1, sessionId.toString());
    }

    private static UUID id(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    private static String encode(Map<UUID, Integer> allocation) {
        try {
            return JSON.writeValueAsString(allocation);
        } catch (JsonProcessingException invalid) {
            throw new LiveSessionException(UNAVAILABLE);
        }
    }

    private static Map<UUID, Integer> decode(String allocation) {
        if (allocation == null) return Map.of();
        try {
            return Map.copyOf(JSON.readValue(allocation, ALLOCATION));
        } catch (JsonProcessingException | NullPointerException invalid) {
            throw new LiveSessionException(UNAVAILABLE);
        }
    }

    private static <T> T safe(Supplier<T> work) {
        try {
            return work.get();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
