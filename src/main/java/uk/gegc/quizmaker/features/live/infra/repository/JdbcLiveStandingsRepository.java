package uk.gegc.quizmaker.features.live.infra.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.live.domain.model.LiveStanding;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundScore.OpeningWindow;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.StandingsPolicy;
import uk.gegc.quizmaker.features.live.domain.model.LiveStandingsException;
import uk.gegc.quizmaker.features.live.domain.repository.LiveStandingsRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static uk.gegc.quizmaker.features.live.domain.model.LiveStandingsException.Reason.UNAVAILABLE;
import static uk.gegc.quizmaker.features.live.infra.repository.JdbcLiveAdmissionRepository.MEMBERSHIP_COLUMNS;
import static uk.gegc.quizmaker.features.live.infra.repository.JdbcLiveRoundRepository.EVENT_VERSION;

@Repository
public class JdbcLiveStandingsRepository implements LiveStandingsRepository {
    private static final TypeReference<List<LiveStanding>> ENTRIES = new TypeReference<>() {};
    private static final String PUBLICATION = """
            SELECT publication_version, preview_version, snapshot, format_version
            FROM live_standings_publications WHERE session_id=UUID_TO_BIN(?)
            """;

    private final JdbcTemplate jdbc;
    // Retained publication decoding is independent of HTTP mapper configuration.
    private final JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    public JdbcLiveStandingsRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public StandingsPolicy policy(UUID session) {
        return query("""
                SELECT standings_policy FROM live_sessions WHERE id=UUID_TO_BIN(?)
                """, (row, index) -> StandingsPolicy.valueOf(row.getString(1)), session)
                .stream().findFirst().orElseThrow(() -> new LiveStandingsException(UNAVAILABLE));
    }

    @Override
    public List<Member> members(UUID session) {
        return query("SELECT " + MEMBERSHIP_COLUMNS + """
                , terminal_round_version FROM live_memberships WHERE session_id=UUID_TO_BIN(?)
                """, JdbcLiveStandingsRepository::member, session);
    }

    private static Member member(ResultSet row, int index) throws SQLException {
        var receipt = JdbcLiveAdmissionRepository.membership(row, index);
        var end = receipt.termination();
        Long roundVersion = row.getObject("terminal_round_version", Long.class);
        if (roundVersion != null && (end == null || roundVersion < 0)) {
            throw new LiveStandingsException(UNAVAILABLE);
        }
        return new Member(receipt.id(), receipt.eligibility(), end == null ? null : end.endedAt(), roundVersion);
    }

    @Override
    public List<Round> rounds(UUID session) {
        return query("""
                SELECT opening.round_number, opening.state_version, opening.opened_at, opening.deadline,
                       opening.event_version AS opening_format, closing.event_version AS closing_format,
                       closing.closed_at, closing.phase
                FROM live_round_transitions opening
                LEFT JOIN live_round_transitions closing
                  ON closing.session_id=opening.session_id AND closing.state_version=opening.state_version+1
                     AND closing.round_number=opening.round_number AND closing.operation<>'OPEN_NEXT'
                WHERE opening.session_id=UUID_TO_BIN(?) AND opening.operation='OPEN_NEXT'
                ORDER BY opening.state_version
                """, JdbcLiveStandingsRepository::round, session);
    }

    private static Round round(ResultSet row, int index) throws SQLException {
        Integer closingFormat = row.getObject("closing_format", Integer.class);
        // Keep an unsupported transition visible to the decoder rather than filtering it into an open round.
        if (row.getInt("opening_format") != EVENT_VERSION || closingFormat != null && closingFormat != EVENT_VERSION) {
            throw new LiveStandingsException(UNAVAILABLE);
        }
        return new Round(row.getInt("round_number"), row.getLong("state_version"),
                new OpeningWindow(instant(row, "opened_at"), instant(row, "deadline")),
                instant(row, "closed_at"), "FINISHED".equals(row.getString("phase")));
    }

    @Override
    public List<Response> responses(UUID session) {
        // One statement observes the base score and newest confirmed revision together.
        return query("""
                SELECT BIN_TO_UUID(r.membership_id), r.round_number, r.round_version, r.received_at,
                       s.algorithm_version, s.configuration_version, s.earned_points, s.possible_points,
                       s.full_window_us, s.tie_time_us, c.source_version, c.earned_points AS revised_points,
                       CASE WHEN s.response_id IS NULL
                            THEN GREATEST(TIMESTAMPDIFF(MICROSECOND, r.received_at, UTC_TIMESTAMP(6)), 0)
                            ELSE 0 END AS pending_age_us
                FROM live_round_responses r
                LEFT JOIN live_round_scores s ON s.response_id=r.id
                LEFT JOIN live_standings_score_revisions c ON c.response_id=s.response_id
                    AND c.source_version=(SELECT MAX(latest.source_version)
                                          FROM live_standings_score_revisions latest WHERE latest.response_id=s.response_id)
                WHERE r.session_id=UUID_TO_BIN(?)
                """, (row, index) -> new Response(UUID.fromString(row.getString(1)), row.getInt(2), row.getLong(3),
                instant(row, "received_at"), row.getObject("algorithm_version") == null ? null :
                new Fact(row.getInt("algorithm_version"), row.getInt("configuration_version"),
                        row.getInt("earned_points"), row.getInt("possible_points"),
                        row.getLong("full_window_us"), row.getLong("tie_time_us")),
                row.getObject("source_version") == null ? null :
                        new Revision(row.getLong("source_version"), row.getObject("revised_points", Integer.class)),
                row.getLong("pending_age_us")), session);
    }

    @Override
    public boolean hasScore(UUID session, UUID response) {
        return !query("""
                SELECT 1 FROM live_round_responses r JOIN live_round_scores s ON s.response_id=r.id
                WHERE r.session_id=UUID_TO_BIN(?) AND r.id=UUID_TO_BIN(?)
                """, (row, index) -> 1, session, response).isEmpty();
    }

    @Override
    public Optional<Revision> revision(UUID response, long version) {
        return safe(() -> jdbc.query("""
                SELECT source_version, earned_points FROM live_standings_score_revisions
                WHERE response_id=UUID_TO_BIN(?) AND source_version=?
                """, statement -> {
            statement.setString(1, response.toString());
            statement.setLong(2, version);
        }, (row, index) -> new Revision(row.getLong(1), row.getObject(2, Integer.class))))
                .stream().findFirst();
    }

    @Override
    public void appendRevision(UUID response, Revision revision) {
        safe(() -> jdbc.update("""
                INSERT INTO live_standings_score_revisions(response_id, source_version, earned_points)
                VALUES (UUID_TO_BIN(?), ?, ?)
                """, statement -> {
            statement.setString(1, response.toString());
            statement.setLong(2, revision.version());
            statement.setObject(3, revision.points(), Types.TINYINT);
        }));
    }

    @Override
    public Optional<Publication> publication(UUID session, UUID command) {
        return query(PUBLICATION + " AND command_id=UUID_TO_BIN(?)", this::publication, session, command)
                .stream().findFirst();
    }

    @Override
    public Optional<Publication> latestPublication(UUID session) {
        return query(PUBLICATION + " ORDER BY publication_version DESC LIMIT 1", this::publication, session)
                .stream().findFirst();
    }

    @Override
    public void publish(UUID session, UUID command, Publication publication) {
        safe(() -> jdbc.update("""
                INSERT INTO live_standings_publications(session_id, publication_version, command_id, preview_version, snapshot)
                VALUES (UUID_TO_BIN(?), ?, UUID_TO_BIN(?), ?, ?)
                """, statement -> {
            statement.setString(1, session.toString());
            statement.setLong(2, publication.sequence());
            statement.setString(3, command.toString());
            statement.setString(4, publication.previewVersion());
            statement.setString(5, serialize(publication.rows()));
        }));
    }

    private Publication publication(ResultSet row, int rowNumber) throws SQLException {
        try {
            if (row.getInt("format_version") != 1) throw new LiveStandingsException(UNAVAILABLE);
            List<LiveStanding> entries = json.readValue(row.getString("snapshot"), ENTRIES);
            for (int index = 0; index < entries.size(); index++) {
                if (entries.get(index) == null || entries.get(index).rank() != index + 1) {
                    throw new LiveStandingsException(UNAVAILABLE);
                }
            }
            return new Publication(row.getLong("publication_version"), row.getString("preview_version"), entries);
        } catch (JsonProcessingException failure) {
            throw new LiveStandingsException(UNAVAILABLE);
        }
    }

    private String serialize(List<LiveStanding> rows) {
        try {
            return json.writeValueAsString(rows);
        } catch (JsonProcessingException failure) {
            throw new LiveStandingsException(UNAVAILABLE);
        }
    }

    private <T> List<T> query(String sql, RowMapper<T> mapper, UUID... keys) {
        return safe(() -> jdbc.query(sql, statement -> {
            for (int index = 0; index < keys.length; index++) {
                statement.setString(index + 1, keys[index].toString());
            }
        }, mapper));
    }

    private static Instant instant(ResultSet row, String name) throws SQLException {
        LocalDateTime time = row.getObject(name, LocalDateTime.class);
        return time == null ? null : time.toInstant(ZoneOffset.UTC);
    }

    private static <T> T safe(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
