package uk.gegc.quizmaker.features.auth.infra.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.admin.aplication.PermissionService;
import uk.gegc.quizmaker.features.admin.aplication.RoleService;
import uk.gegc.quizmaker.features.admin.application.PolicyReconciliationService;
import uk.gegc.quizmaker.features.auth.api.dto.RegisterRequest;
import uk.gegc.quizmaker.features.auth.application.AuthService;
import uk.gegc.quizmaker.features.auth.application.AuthSessionService;
import uk.gegc.quizmaker.features.user.application.TranscriptionAccess;
import uk.gegc.quizmaker.features.user.domain.model.RoleName;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.email.EmailService;
import uk.gegc.quizmaker.shared.exception.ForbiddenException;
import uk.gegc.quizmaker.shared.exception.UnauthorizedException;
import uk.gegc.quizmaker.shared.security.AppPermissionEvaluator;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static uk.gegc.quizmaker.features.user.domain.model.PermissionName.QUIZ_CREATE;
import static uk.gegc.quizmaker.features.user.domain.model.PermissionName.TRANSCRIPTION_CREATE;

@Tag("db-serial")
@SpringBootTest(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.generate_statistics=true", "logging.level.org.hibernate.stat=WARN",
        "stripe.price-small=", "stripe.price-medium=", "stripe.price-large="})
@ActiveProfiles("test")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = TranscriptionAccessMySqlIntegrationTest.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class TranscriptionAccessMySqlIntegrationTest {
    private static final String CATALOG = "transcription_access_" + UUID.randomUUID().toString().replace("-", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
    private static final String ADMIN = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
    private static final String PASSWORD = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
    private static final String GRANT = TRANSCRIPTION_CREATE.name();

    @Autowired JdbcTemplate sql;
    @Autowired PlatformTransactionManager manager;
    @Autowired TranscriptionAccess access;
    @Autowired UserRepository users;
    @Autowired AppPermissionEvaluator evaluator;
    @Autowired AuthService auth;
    @Autowired AuthSessionService sessions;
    @Autowired UserDetailsService identities;
    @Autowired RoleService roles;
    @Autowired PermissionService permissions;
    @Autowired PolicyReconciliationService policy;
    @Autowired EntityManagerFactory emf;
    @Autowired EntityManager em;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @MockitoBean EmailService mail;
    @MockitoSpyBean CustomOAuth2UserService oauth;

    private static String server() {
        String port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        if (!port.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid test MySQL port");
        return "jdbc:mysql://127.0.0.1:" + port + "/";
    }

    private static JdbcTemplate admin() {
        return new JdbcTemplate(new DriverManagerDataSource(server() + OPTIONS, ADMIN, PASSWORD));
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> server() + CATALOG + OPTIONS + "&createDatabaseIfNotExist=true");
        properties.add("spring.datasource.username", () -> ADMIN);
        properties.add("spring.datasource.password", () -> PASSWORD);
    }

    public static class Cleanup extends AbstractTestExecutionListener {
        @Override public int getOrder() { return 1000; }
        @Override public void afterTestClass(TestContext ignored) {
            admin().execute("DROP DATABASE IF EXISTS " + CATALOG);
        }
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest(name = "Upgrade preserves earlier grants, colliding custom permission = {0}")
    @ValueSource(booleans = {false, true})
    void upgradeAddsOnlyTheNewGrantOrRejectsAnExistingCustomName(boolean collision) {
        String schema = CATALOG + "_old";
        var observer = admin();
        observer.execute("CREATE DATABASE " + schema + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        try {
            var source = new DriverManagerDataSource(server() + schema + OPTIONS, ADMIN, PASSWORD);
            var before = new JdbcTemplate(source);
            Flyway.configure().dataSource(source).target("183").load().migrate();
            before.update("INSERT INTO roles(role_name) VALUES ('CUSTOM_READER')");
            before.update("""
                    INSERT INTO role_permissions SELECT r.role_id, p.permission_id FROM roles r, permissions p
                    WHERE r.role_name='CUSTOM_READER' AND p.permission_name='QUIZ_READ'
                    """);
            account(before, "upgrade_student", "ROLE_USER");
            account(before, "upgrade_author", "ROLE_QUIZ_CREATOR");
            account(before, "upgrade_custom", "CUSTOM_READER");
            if (collision) {
                before.update("INSERT INTO permissions(permission_name,resource,action) VALUES (?,'custom','read')", GRANT);
                before.update("""
                        INSERT INTO role_permissions SELECT r.role_id, p.permission_id FROM roles r, permissions p
                        WHERE r.role_name='CUSTOM_READER' AND p.permission_name=?
                        """, GRANT);
            }
            var oldRoles = memberships(before);
            var oldGrants = effectiveGrants(before);
            assertThat(oldGrants).contains("upgrade_author:QUIZ_CREATE", "upgrade_custom:QUIZ_READ")
                    .doesNotContain("upgrade_student:QUIZ_CREATE");
            var upgrade = Flyway.configure().dataSource(source).target("184").load();
            var after = new JdbcTemplate(source);
            if (collision) {
                assertThatThrownBy(upgrade::migrate).isInstanceOf(FlywayException.class)
                        .hasStackTraceContaining("Duplicate entry").hasStackTraceContaining(GRANT);
                assertThat(memberships(after)).isEqualTo(oldRoles);
                assertThat(effectiveGrants(after)).containsExactlyInAnyOrderElementsOf(oldGrants);
                assertThat(after.queryForObject("SELECT resource FROM permissions WHERE permission_name=?",
                        String.class, GRANT)).isEqualTo("custom");
                return;
            }
            assertThat(upgrade.migrate().migrationsExecuted).isOne();
            assertThat(upgrade.migrate().migrationsExecuted).isZero();
            assertThat(memberships(after)).isEqualTo(oldRoles);
            var expected = new java.util.ArrayList<>(oldGrants);
            expected.add("upgrade_student:" + GRANT);
            expected.add("upgrade_author:" + GRANT);
            assertThat(effectiveGrants(after)).containsExactlyInAnyOrderElementsOf(expected);
            checkDefaults(after);
        } finally {
            observer.execute("DROP DATABASE " + schema);
        }
    }

    private static List<String> memberships(JdbcTemplate jdbc) {
        return jdbc.queryForList("""
                SELECT CONCAT(BIN_TO_UUID(user_id), ':', role_id) FROM user_roles ORDER BY user_id, role_id
                """, String.class);
    }

    private static List<String> effectiveGrants(JdbcTemplate jdbc) {
        return jdbc.queryForList("""
                SELECT CONCAT(u.username, ':', p.permission_name)
                FROM users u JOIN user_roles ur USING(user_id)
                JOIN role_permissions rp USING(role_id) JOIN permissions p USING(permission_id)
                """, String.class);
    }

    private static void checkDefaults(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForList("""
                SELECT r.role_name FROM roles r JOIN role_permissions rp USING(role_id)
                JOIN permissions p USING(permission_id)
                WHERE p.permission_name=? AND p.resource=? AND p.action=?
                """, String.class, GRANT, TRANSCRIPTION_CREATE.getResource(), TRANSCRIPTION_CREATE.getAction()))
                .containsExactlyInAnyOrder("ROLE_USER", "ROLE_QUIZ_CREATOR", "ROLE_MODERATOR", "ROLE_ADMIN", "ROLE_SUPER_ADMIN");
    }

    private static UUID account(JdbcTemplate jdbc, String username, String role) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(user_id, username, email, password, is_active, email_verified)
                VALUES(UUID_TO_BIN(?), ?, ?, UUID(), TRUE, TRUE)
                """, id.toString(), username, username + "@example.test");
        assertThat(jdbc.update("""
                INSERT INTO user_roles(user_id,role_id) SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name=?
                """, id.toString(), role)).isOne();
        return id;
    }

    private Authentication login(String username) {
        var principal = identities.loadUserByUsername(username);
        var authentication = UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities());
        SecurityContextHolder.getContext().setAuthentication(authentication);
        return authentication;
    }

    private UUID authorize() {
        return new TransactionTemplate(manager).execute(status -> access.requireCreator());
    }

    @Test
    void defaultsApplyToBothRegistrationPathsAndDoNotDependOnQuizCreation() {
        checkDefaults(sql);
        var registered = auth.register(new RegisterRequest("registered", "registered@example.test",
                "Aa!" + UUID.randomUUID()));
        assertThat(registered.roles()).containsExactlyInAnyOrder(RoleName.ROLE_USER, RoleName.ROLE_QUIZ_CREATOR);
        login(registered.username());
        assertThat(authorize()).isEqualTo(registered.id());
        assertThat(evaluator.hasPermission(QUIZ_CREATE)).isTrue();
        clearAuthentication();

        var client = ClientRegistration.withRegistrationId("google")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .clientId("fixture").redirectUri("https://example.test/callback")
                .authorizationUri("https://example.test/authorize").tokenUri("https://example.test/token")
                .userInfoUri("https://example.test/userinfo").userNameAttributeName("sub").build();
        var now = Instant.now();
        var request = new OAuth2UserRequest(client, new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER,
                UUID.randomUUID().toString(), now, now.plusSeconds(600)));
        var profile = new DefaultOAuth2User(List.of(), Map.of("sub", "fixture-provider-id",
                "email", "oauthstudent@example.test", "name", "OAuth Student"), "sub");
        doReturn(profile).when(oauth).callSuperLoadUser(request);
        var created = (CustomOAuth2User) oauth.loadUser(request);
        assertThat(created.getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .contains(GRANT, "ROLE_USER", "ROLE_QUIZ_CREATOR", "QUIZ_CREATE");
        login(created.getUsername());
        assertThat(authorize()).isEqualTo(created.getUserId());
        assertThat(evaluator.hasPermission(QUIZ_CREATE)).isTrue();

        // Both paths create authors today. Exercise a real role removal to get a student.
        clearAuthentication();
        roles.removeRoleFromUser(registered.id(), roles.getRoleByName(RoleName.ROLE_QUIZ_CREATOR).getRoleId());
        login(registered.username());
        assertThat(authorize()).isEqualTo(registered.id());
        assertThat(evaluator.hasPermission(QUIZ_CREATE)).isFalse();
    }

    @Test
    void deniesAnonymousQuizOnlyAndInactiveAccountsEvenWithMisleadingAuthorities() {
        assertThatThrownBy(this::authorize).isInstanceOf(UnauthorizedException.class);
        assertThatThrownBy(access::requireCreator).isInstanceOf(IllegalTransactionStateException.class);
        sql.update("INSERT INTO roles(role_name) VALUES (?)", GRANT);
        sql.update("""
                INSERT INTO role_permissions SELECT r.role_id,p.permission_id FROM roles r, permissions p
                WHERE r.role_name=? AND p.permission_name='QUIZ_CREATE'
                """, GRANT);
        var custom = account(sql, "quiz_only", GRANT);
        var fakeRole = login("quiz_only");
        assertThat(fakeRole.getAuthorities()).extracting(GrantedAuthority::getAuthority).contains(GRANT);
        assertThat(evaluator.hasPermission(QUIZ_CREATE)).isTrue();
        assertThat(evaluator.hasPermission(TRANSCRIPTION_CREATE)).isFalse();
        assertThatThrownBy(this::authorize).isInstanceOf(ForbiddenException.class);
        var roleId = sql.queryForObject("SELECT role_id FROM roles WHERE role_name=?", Long.class, GRANT);
        var permissionId = permissions.getPermissionByName(GRANT).getPermissionId();
        try {
            permissions.assignPermissionToRole(roleId, permissionId);
            assertThat(policy.reconcileAll().errors()).isEmpty();
            assertThat(authorize()).isEqualTo(custom);
        } finally {
            permissions.removePermissionFromRole(roleId, permissionId);
        }
        assertThatThrownBy(this::authorize).isInstanceOf(ForbiddenException.class);
        var id = account(sql, "inactive", "ROLE_USER");
        login("inactive");
        assertThat(authorize()).isEqualTo(id);
        sql.update("UPDATE users SET is_active=FALSE WHERE user_id=UUID_TO_BIN(?)", id.toString());
        assertThatThrownBy(this::authorize).isInstanceOf(ForbiddenException.class);
        sql.update("UPDATE users SET is_active=TRUE,is_deleted=TRUE WHERE user_id=UUID_TO_BIN(?)", id.toString());
        assertThatThrownBy(this::authorize).isInstanceOf(ForbiddenException.class);
    }

    @Test
    void inconsistentPermissionMetadataFailsClosedAndCallerRollbackRestoresAccess() {
        UUID actor = account(sql, "metadata", "ROLE_USER");
        login("metadata");
        assertThat(authorize()).isEqualTo(actor);
        assertThatThrownBy(() -> new TransactionTemplate(manager).executeWithoutResult(status -> {
            assertThat(sql.update("UPDATE permissions SET action='read' WHERE permission_name=?", GRANT)).isOne();
            access.requireCreator();
        })).isInstanceOf(ForbiddenException.class);
        assertThat(authorize()).isEqualTo(actor);
    }

    @Test
    void sameTransactionRevocationDeniesAccessAndRollsBackWithoutCallerFlush() {
        var id = account(sql, "revoked_in_tx", "ROLE_USER");
        var role = roles.getRoleByName(RoleName.ROLE_USER).getRoleId();
        var permission = permissions.getPermissionByName(GRANT).getPermissionId();
        login("revoked_in_tx");
        assertThat(authorize()).isEqualTo(id);

        var failure = catchThrowable(() -> new TransactionTemplate(manager).executeWithoutResult(status -> {
            permissions.removePermissionFromRole(role, permission);
            try {
                var actor = access.requireCreator();
                assertThat(sql.update("UPDATE users SET display_name='Admitted' WHERE user_id=UUID_TO_BIN(?)",
                        actor.toString())).isOne();
            } catch (ForbiddenException denied) {
                assertThat(assigned(role, permission)).isZero();
                throw denied;
            }
        }));

        assertSoftly(check -> {
            check.assertThat(failure).isInstanceOf(ForbiddenException.class);
            check.assertThat(assigned(role, permission)).isOne();
            check.assertThat(sql.queryForObject("""
                    SELECT COUNT(*) FROM users WHERE user_id=UUID_TO_BIN(?) AND display_name='Admitted'
                    """, Integer.class, id.toString())).isZero();
        });
        assertThat(authorize()).isEqualTo(id);
    }

    @Test
    void sameTransactionGrantIsVisibleWithoutCallerFlushAndStillRollsBack() {
        sql.update("INSERT INTO roles(role_name) VALUES ('TEMPORARY_READER')");
        var role = sql.queryForObject("SELECT role_id FROM roles WHERE role_name='TEMPORARY_READER'", Long.class);
        var permission = permissions.getPermissionByName(GRANT).getPermissionId();
        var id = account(sql, "granted_in_tx", "TEMPORARY_READER");
        login("granted_in_tx");
        assertThatThrownBy(this::authorize).isInstanceOf(ForbiddenException.class);

        new TransactionTemplate(manager).executeWithoutResult(status -> {
            permissions.assignPermissionToRole(role, permission);
            assertThat(access.requireCreator()).isEqualTo(id);
            assertThat(assigned(role, permission)).isOne();
            status.setRollbackOnly();
        });
        assertThat(assigned(role, permission)).isZero();
        assertThatThrownBy(this::authorize).isInstanceOf(ForbiddenException.class);
    }

    @Test
    void sameTransactionDeactivationIsVisibleBeforeTheAccountLock() {
        var id = account(sql, "deactivated_in_tx", "ROLE_USER");
        login("deactivated_in_tx");
        assertThat(authorize()).isEqualTo(id);
        assertThatThrownBy(() -> new TransactionTemplate(manager).executeWithoutResult(status -> {
            users.findById(id).orElseThrow().setActive(false);
            access.requireCreator();
        })).isInstanceOf(ForbiddenException.class);
        assertThat(authorize()).isEqualTo(id);
    }

    @Test
    void pendingRoleRevocationWinsAgainstAnOlderSessionAndRepeatableReadSnapshot() throws Exception {
        var id = account(sql, "pending", "ROLE_USER");
        var stale = login("pending");
        assertThat(authorize()).isEqualTo(id);
        var role = roles.getRoleByName(RoleName.ROLE_USER).getRoleId();
        var permission = permissions.getPermissionByName(GRANT).getPermissionId();
        var pool = Executors.newSingleThreadExecutor();
        try {
            var reader = new TransactionTemplate(manager).execute(status -> {
                permissions.removePermissionFromRole(role, permission);
                em.flush();
                assertThat(assigned(role, permission)).isZero();
                var pending = pool.submit(() -> {
                    SecurityContextHolder.getContext().setAuthentication(stale);
                    var snapshot = new TransactionTemplate(manager);
                    snapshot.setIsolationLevel(TransactionTemplate.ISOLATION_REPEATABLE_READ);
                    try {
                        assertThatThrownBy(() -> snapshot.executeWithoutResult(ignored -> {
                            assertThat(assigned(role, permission)).isOne();
                            access.requireCreator();
                        })).isInstanceOf(ForbiddenException.class);
                    } finally {
                        clearAuthentication();
                    }
                });
                awaitLock("role_permissions");
                return pending;
            });
            reader.get(15, TimeUnit.SECONDS);
            assertThat(assigned(role, permission)).isZero();
            assertThatThrownBy(this::authorize).isInstanceOf(ForbiddenException.class);
        } finally {
            pool.shutdownNow();
            permissions.assignPermissionToRole(role, permission);
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    private int assigned(long role, long permission) {
        return sql.queryForObject("SELECT COUNT(*) FROM role_permissions WHERE role_id=? AND permission_id=?",
                Integer.class, role, permission);
    }

    @Test
    void revocationSurvivesBootstrapAndReconciliationAndAnExistingSessionCanSeeRegrant() {
        var id = account(sql, "student", "ROLE_USER");
        var author = account(sql, "author", "ROLE_QUIZ_CREATOR");
        var dual = account(sql, "dual", "ROLE_USER");
        sql.update("INSERT INTO user_roles SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name='ROLE_QUIZ_CREATOR'",
                dual.toString());
        var userRole = roles.getRoleByName(RoleName.ROLE_USER).getRoleId();
        var permission = permissions.getPermissionByName(GRANT).getPermissionId();
        var token = sessions.issueTokensForUser(users.findById(id).orElseThrow()).accessToken();
        var original = sessions.authenticateAccessToken(token);
        SecurityContextHolder.getContext().setAuthentication(original);
        assertThat(authorize()).isEqualTo(id);
        assertThat(evaluator.hasPermission(QUIZ_CREATE)).isFalse();
        try {
            permissions.removePermissionFromRole(userRole, permission);
            assertThat(original.getAuthorities()).extracting(GrantedAuthority::getAuthority).contains(GRANT);
            assertThatThrownBy(this::authorize).isInstanceOf(ForbiddenException.class);
            roles.initializeDefaultRolesAndPermissions();
            assertThat(policy.reconcileRole("ROLE_USER").rolePermissionMappingsUpdated()).isZero();
            assertThat(policy.reconcileAll().errors()).isEmpty();
            assertThat(policy.getPolicyDiff().rolePermissionMismatches()).doesNotContainKey("ROLE_USER");
            var refreshed = sessions.authenticateAccessToken(token);
            assertThat(refreshed.getAuthorities()).extracting(GrantedAuthority::getAuthority).doesNotContain(GRANT);
            SecurityContextHolder.getContext().setAuthentication(refreshed);
            assertThatThrownBy(this::authorize).isInstanceOf(ForbiddenException.class);
            login("author");
            assertThat(authorize()).isEqualTo(author);
            assertThat(evaluator.hasPermission(QUIZ_CREATE)).isTrue();
            login("dual");
            assertThat(authorize()).isEqualTo(dual);
        } finally {
            permissions.assignPermissionToRole(userRole, permission);
        }
        permissions.assignPermissionToRole(userRole, permission);
        checkDefaults(sql);
        SecurityContextHolder.getContext().setAuthentication(sessions.authenticateAccessToken(token));
        assertThat(authorize()).isEqualTo(id);
        assertThat(evaluator.hasPermission(QUIZ_CREATE)).isFalse();
    }

    @Test
    void recordingReaderHoldsQuizEligibilityThroughTheReadAndRefreshesItOnReconnect() throws Exception {
        var actor = account(sql, "recording_reader", "ROLE_QUIZ_CREATOR");
        var role = roles.getRoleByName(RoleName.ROLE_QUIZ_CREATOR).getRoleId();
        var permission = permissions.getPermissionByName(QUIZ_CREATE.name()).getPermissionId();
        login("recording_reader");
        var pool = Executors.newSingleThreadExecutor();
        var tx = new TransactionTemplate(manager);
        try {
            var revoke = tx.execute(status -> {
                assertThat(access.requireReader()).isEqualTo(new TranscriptionAccess.Reader(actor, true));
                var pending = pool.submit(() -> sql.update(
                        "DELETE FROM role_permissions WHERE role_id=? AND permission_id=?", role, permission));
                awaitLock("role_permissions");
                assertThat(pending.isDone()).isFalse();
                return pending;
            });
            assertThat(revoke.get(15, TimeUnit.SECONDS)).isOne();
            assertThat(assigned(role, permission)).isZero();
            var refreshed = tx.execute(status -> access.requireReader());
            assertThat(refreshed).isEqualTo(new TranscriptionAccess.Reader(actor, false));
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
            permissions.assignPermissionToRole(role, permission);
        }
    }

    @Test
    void sharedGrantProtectsTheCallingTransactionWithoutBlockingAnIndependentMember() throws Exception {
        UUID anna = account(sql, "anna", "ROLE_USER");
        UUID boris = account(sql, "boris", "ROLE_USER");
        login("anna");
        var pool = Executors.newFixedThreadPool(2);
        var tx = new TransactionTemplate(manager);
        try {
            var revoke = tx.execute(status -> {
                assertThat(access.requireCreator()).isEqualTo(anna);
                var pending = pool.submit(() -> sql.update(
                        "DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", anna.toString()));
                awaitLock("user_roles");
                var peer = pool.submit(() -> {
                    try {
                        login("boris");
                        return tx.execute(other -> {
                            assertThat(access.requireCreator()).isEqualTo(boris);
                            return sql.update("UPDATE users SET display_name='Committed' WHERE user_id=UUID_TO_BIN(?)",
                                    boris.toString());
                        });
                    } finally {
                        clearAuthentication();
                    }
                });
                try {
                    assertThat(peer.get(15, TimeUnit.SECONDS)).isOne();
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
                assertThat(admin().queryForObject("SELECT display_name FROM " + CATALOG + ".users WHERE username='boris'",
                        String.class)).isEqualTo("Committed");
                assertThat(pending.isDone()).isFalse();
                return pending;
            });
            assertThat(revoke.get(15, TimeUnit.SECONDS)).isOne();
            assertThatThrownBy(this::authorize).isInstanceOf(ForbiddenException.class);
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    private void awaitLock(String table) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        while (System.nanoTime() < deadline) {
            int waiting = sql.queryForObject("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    JOIN performance_schema.threads t ON t.THREAD_ID=w.BLOCKING_THREAD_ID
                    WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME=?
                      AND t.PROCESSLIST_ID=CONNECTION_ID()
                    """, Integer.class, table);
            if (waiting > 0) return;
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
        }
        fail("The competing transaction did not reach the caller's lock on " + table);
    }

    @Test
    void roleCatalogRemainsStringBasedAndBoundedAcrossMultipleRolesAndMembers() throws Exception {
        account(sql, "reader_one", "ROLE_USER");
        account(sql, "reader_two", "ROLE_USER");
        var statistics = emf.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        var catalog = roles.getAllRoles();
        assertThat(catalog).filteredOn(r -> r.roleName().equals("ROLE_USER")).singleElement().satisfies(r -> {
            assertThat(r.userCount()).isGreaterThanOrEqualTo(2);
            assertThat(r.permissions()).contains(GRANT).doesNotContain("QUIZ_CREATE");
        });
        assertThat(catalog.stream().filter(r -> r.permissions().contains(GRANT))).hasSize(5);
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(2);
        assertThat(statistics.getCollectionFetchCount()).isZero();
        statistics.clear();
        assertThat(policy.getPolicyDiff().rolePermissionMismatches()).isEmpty();
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(2);
        assertThat(statistics.getCollectionFetchCount()).isZero();

        var response = mvc.perform(get("/v3/api-docs/admin")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        var spec = mapper.readTree(response);
        assertThat(spec.at("/paths/~1api~1v1~1admin~1roles/get/responses/200").isObject()).isTrue();
        var names = spec.at("/components/schemas/RoleDto/properties/permissions");
        assertThat(names.path("description").asText()).contains(GRANT);
        assertThat(names.at("/items/type").asText()).isEqualTo("string");
        assertThat(names.at("/items/enum").isMissingNode()).isTrue();
    }
}
