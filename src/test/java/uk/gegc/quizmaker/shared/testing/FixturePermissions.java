package uk.gegc.quizmaker.shared.testing;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Only for a new synthetic role, inside its caller's fixture transaction. */
public final class FixturePermissions {
    private FixturePermissions() {}

    public static void insert(JdbcTemplate jdbc, String role, String... permissions) {
        if (permissions.length == 0) return;
        // Both names are unique (V1 and V24). A missing or repeated permission must fail setup.
        int inserted = new NamedParameterJdbcTemplate(jdbc).update("""
                INSERT INTO role_permissions(role_id, permission_id)
                SELECT r.role_id, p.permission_id FROM roles r CROSS JOIN permissions p
                WHERE r.role_name=:role AND p.permission_name IN (:permissions)
                """, Map.of("role", role, "permissions", List.of(permissions)));
        assertThat(inserted).as("one grant per requested permission").isEqualTo(permissions.length);
    }
}
