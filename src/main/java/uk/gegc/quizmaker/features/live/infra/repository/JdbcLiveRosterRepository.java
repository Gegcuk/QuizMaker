package uk.gegc.quizmaker.features.live.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.Mode;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRosterRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import java.util.List;
import java.util.UUID;

@Repository
public class JdbcLiveRosterRepository implements LiveRosterRepository {
    private static final String INDIVIDUAL = """
            SELECT BIN_TO_UUID(m.id) member_id, NULL team_number
            FROM live_memberships m WHERE m.session_id=UUID_TO_BIN(?) AND m.terminal_at IS NULL LIMIT 501
            """;
    private static final String TEAM = """
            SELECT BIN_TO_UUID(m.id) member_id, a.team_number
            FROM live_memberships m
            LEFT JOIN live_team_assignments a ON a.session_id=m.session_id AND a.membership_id=m.id
            WHERE m.session_id=UUID_TO_BIN(?) AND m.terminal_at IS NULL LIMIT 501
            """;

    private final JdbcTemplate jdbc;

    public JdbcLiveRosterRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Member> activeMembers(UUID session, Mode mode) {
        try {
            return jdbc.query(mode == Mode.TEAM ? TEAM : INDIVIDUAL, statement -> statement.setString(1, session.toString()),
                    (row, index) -> new Member(UUID.fromString(row.getString("member_id")),
                            row.getObject("team_number", Integer.class)));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
