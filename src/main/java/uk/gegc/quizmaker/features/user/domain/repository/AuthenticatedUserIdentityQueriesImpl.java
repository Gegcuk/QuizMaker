package uk.gegc.quizmaker.features.user.domain.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.support.DataAccessUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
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

    @Override
    public boolean lockActiveRecordingOwner(UUID storedOwner) {
        return read("""
                SELECT BIN_TO_UUID(user_id) FROM users WHERE user_id=UUID_TO_BIN(?)
                AND is_active=TRUE AND is_deleted=FALSE AND username<>'anonymous' FOR SHARE
                """, storedOwner.toString()).isPresent();
    }

    @Override
    public boolean lockPermissionGrant(UUID userId, PermissionName permission) {
        try {
            // Restrict the join to this user's roles. Do not lock other members of a shared role.
            return !sql.query("""
                    SELECT 1 FROM permissions p
                    STRAIGHT_JOIN user_roles ur ON ur.user_id = UUID_TO_BIN(?)
                    STRAIGHT_JOIN role_permissions rp ON rp.role_id = ur.role_id AND rp.permission_id = p.permission_id
                    WHERE p.permission_name = ? AND CAST(p.permission_name AS BINARY) = ?
                      AND CAST(p.resource AS BINARY) = ? AND CAST(p.action AS BINARY) = ?
                    LIMIT 1 FOR SHARE
                    """, (row, index) -> true, PrivateSqlText.of(userId.toString()), permission.name(),
                    permission.name(), permission.getResource(), permission.getAction()).isEmpty();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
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
