package uk.gegc.quizmaker.features.user.domain.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.support.DataAccessUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.util.Optional;
import java.util.UUID;

/** Spring Data fragment. JDBC keeps raw driver errors out of Hibernate's exception logger. */
public class AuthenticatedUserIdentityQueriesImpl implements AuthenticatedUserIdentityQueries {
    private static final String ACTIVE_ID = """
            SELECT BIN_TO_UUID(user_id) FROM users WHERE username=?
              AND is_active=TRUE AND is_deleted=FALSE AND username<>'anonymous'
            """;

    private final JdbcTemplate sql;

    public AuthenticatedUserIdentityQueriesImpl(JdbcTemplate sql) {
        this.sql = sql;
    }

    @Override
    public Optional<UUID> findActiveAuthenticatedUserId(String username) {
        return read(ACTIVE_ID, username);
    }

    @Override
    public Optional<UUID> lockActiveAuthenticatedUserId(String username) {
        return read(ACTIVE_ID + " FOR SHARE", username);
    }

    private Optional<UUID> read(String statement, String username) {
        try {
            return DataAccessUtils.optionalResult(sql.query(statement,
                    (row, index) -> UUID.fromString(row.getString(1)), PrivateSqlText.of(username)));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
