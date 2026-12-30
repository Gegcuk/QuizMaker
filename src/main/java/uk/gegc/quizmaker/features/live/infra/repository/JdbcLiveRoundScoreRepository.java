package uk.gegc.quizmaker.features.live.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.live.application.LiveRecoveryAccess;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundScore;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundScoreRepository;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

@Repository
public class JdbcLiveRoundScoreRepository implements LiveRoundScoreRepository {
    private final JdbcTemplate jdbc;
    private final LiveRecoveryAccess recovery;

    public JdbcLiveRoundScoreRepository(JdbcTemplate jdbc, LiveRecoveryAccess recovery) {
        this.recovery = recovery;
        this.jdbc = jdbc;
    }

    @Override
    public boolean lockAcceptedResponse(UUID responseId) {
        var session = safe(() -> jdbc.query("""
                SELECT BIN_TO_UUID(session_id) FROM live_round_responses WHERE id=UUID_TO_BIN(?) FOR UPDATE
                """, responseKey(responseId), (row, index) -> UUID.fromString(row.getString(1))));
        if (!session.isEmpty() && !recovery.available(session.get(0))) {
            throw new DataAccessResourceFailureException("Live recovery pending");
        }
        return !session.isEmpty();
    }

    @Override
    public Optional<LiveRoundScore> find(UUID responseId) {
        return safe(() -> jdbc.query("""
                SELECT algorithm_version, configuration_version, scoring_contract_id, scoring_contract_version,
                       earned_points, possible_points, full_window_us, tie_time_us
                FROM live_round_scores WHERE response_id=UUID_TO_BIN(?)
                """, responseKey(responseId), (row, index) -> score(responseId, row)).stream().findFirst());
    }

    @Override
    public Optional<AcceptedEvidence> acceptedEvidence(UUID responseId) {
        return safe(() -> jdbc.query("""
                SELECT BIN_TO_UUID(t.revision_id) revision_id, BIN_TO_UUID(r.item_id) item_id,
                       BIN_TO_UUID(r.question_revision_id) question_revision_id, r.binding_hash,
                       s.config_version, s.round_seconds, t.opened_at, t.deadline, r.received_at, r.normalized_response
                FROM live_round_responses r
                JOIN live_round_transitions t ON t.session_id=r.session_id AND t.state_version=r.round_version
                    AND t.round_number=r.round_number AND t.item_id=r.item_id
                JOIN live_sessions s ON s.id=t.session_id AND s.revision_id=t.revision_id
                WHERE r.id=UUID_TO_BIN(?) AND t.event_version=1 AND t.operation='OPEN_NEXT' AND s.mode='INDIVIDUAL'
                """, responseKey(responseId), (row, index) -> acceptedEvidence(row)).stream().findFirst());
    }

    @Override
    public void append(LiveRoundScore score) {
        safe(() -> jdbc.update("""
                INSERT INTO live_round_scores (response_id, algorithm_version, configuration_version, scoring_contract_id,
                    scoring_contract_version, earned_points, possible_points, full_window_us, tie_time_us)
                VALUES (UUID_TO_BIN(?), ?, ?, ?, ?, ?, ?, ?, ?)
                """, statement -> {
            // Bind directly so Spring JDBC TRACE can show the SQL without the unreleased scoring values.
            statement.setString(1, score.responseId().toString());
            statement.setInt(2, score.algorithmVersion());
            statement.setInt(3, score.configurationVersion());
            statement.setString(4, score.scoringContract().id());
            statement.setInt(5, score.scoringContract().version());
            statement.setInt(6, score.earnedPoints());
            statement.setInt(7, score.possiblePoints());
            statement.setLong(8, score.fullWindowMicros());
            statement.setLong(9, score.tieMicros());
        }));
    }

    private static PreparedStatementSetter responseKey(UUID responseId) {
        return statement -> statement.setString(1, responseId.toString());
    }

    private static LiveRoundScore score(UUID responseId, ResultSet row) throws SQLException {
        return new LiveRoundScore(responseId, row.getInt("algorithm_version"), row.getInt("configuration_version"),
                new ContractVersion(row.getString("scoring_contract_id"), row.getInt("scoring_contract_version")),
                row.getInt("earned_points"), row.getInt("possible_points"), row.getLong("full_window_us"),
                row.getLong("tie_time_us"));
    }

    private static AcceptedEvidence acceptedEvidence(ResultSet row) throws SQLException {
        return new AcceptedEvidence(UUID.fromString(row.getString("revision_id")), UUID.fromString(row.getString("item_id")),
                UUID.fromString(row.getString("question_revision_id")), row.getString("binding_hash"),
                row.getInt("config_version"), row.getInt("round_seconds"), instant(row, "opened_at"),
                instant(row, "deadline"), instant(row, "received_at"), row.getString("normalized_response"));
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        return row.getObject(column, LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }

    private static <T> T safe(Supplier<T> work) {
        try {
            return work.get();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
