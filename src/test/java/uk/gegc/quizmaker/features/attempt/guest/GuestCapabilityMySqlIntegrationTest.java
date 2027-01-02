package uk.gegc.quizmaker.features.attempt.guest;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import uk.gegc.quizmaker.shared.testing.MySqlFixtureCleanup;
import uk.gegc.quizmaker.features.attempt.api.GuestCapabilityExchangeController;
import uk.gegc.quizmaker.features.attempt.application.AttemptSubjectService;
import uk.gegc.quizmaker.features.attempt.application.AuthenticatedSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityExchange;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityExchange.Rejected;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityExchange.Transport;
import uk.gegc.quizmaker.features.attempt.application.GuestAttemptSubjectService;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityService;
import uk.gegc.quizmaker.features.attempt.application.GuestCredentialTransport;
import uk.gegc.quizmaker.features.attempt.application.GuestCredentialTransport.Presentation;
import uk.gegc.quizmaker.features.attempt.application.LegacyGuestPracticeLink;
import uk.gegc.quizmaker.features.attempt.application.ParticipantSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.ParticipantSubjectResolver.Guest;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptSubjectServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.GuestCapabilityExchangeImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.GuestAttemptSubjectServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.GuestCapabilityServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.ParticipantSubjectResolverImpl;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.*;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubject;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectLookup;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.GuestAttemptSubject;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.ParticipantResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptSubjectRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.GuestCapabilityRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcAttemptAccessRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcAttemptSubjectRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcGuestCapabilityRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcLegacyGuestPracticeLink;
import uk.gegc.quizmaker.features.auth.application.AuthRateLimitStore;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.features.auth.infra.ratelimit.MySqlAuthRateLimitStore;
import uk.gegc.quizmaker.shared.util.TrustedProxyUtil;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential.Kind.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectException.Reason.*;

@Tag("db-serial")
class GuestCapabilityMySqlIntegrationTest {
    private static final Instant INITIAL = Instant.parse("2026-12-27T12:00:00Z");
    private static String schema;
    private static JdbcTemplate admin;
    private static JdbcTemplate sql;
    private static MySqlFixtureCleanup cleanupBatch;
    private static DataSourceTransactionManager manager;
    private final TestClock clock = new TestClock();
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private Resource exam;
    private GuestCapabilityService service;
    private TransactionTemplate tx;

    @BeforeAll static void setup() {
        var port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        if (!port.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid local test port");
        var base = "jdbc:mysql://127.0.0.1:" + port + "/";
        var options = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
        var user = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
        var password = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
        admin = new JdbcTemplate(new DriverManagerDataSource(base + options, user, password));
        schema = "quizmaker_611_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE " + schema);
        var dataSource = new DriverManagerDataSource(base + schema + options, user, password);
        sql = new JdbcTemplate(dataSource);
        cleanupBatch = new MySqlFixtureCleanup(dataSource);
        manager = new DataSourceTransactionManager(dataSource);
        // Preserve a representative pre-migration legacy source and a durable caller effect.
        sql.execute("""
                CREATE TABLE share_links (
                    id BINARY(16) PRIMARY KEY, quiz_id BINARY(16) NOT NULL, scope VARCHAR(30) NOT NULL,
                    one_time BOOLEAN NOT NULL, revoked_at TIMESTAMP NULL, expires_at TIMESTAMP NULL
                ) ENGINE=InnoDB
                """);
        sql.execute("INSERT INTO share_links VALUES (UUID_TO_BIN(UUID()), UUID_TO_BIN(UUID()), 'QUIZ_VIEW', TRUE, NULL, NULL)");
        sql.execute("CREATE TABLE caller_effect (id BINARY(16) PRIMARY KEY)");
        sql.execute("""
                CREATE TABLE users (user_id BINARY(16) PRIMARY KEY, username VARCHAR(50) NOT NULL,
                    is_active BOOLEAN NOT NULL, is_deleted BOOLEAN NOT NULL) ENGINE=InnoDB
                """);
        Flyway.configure().dataSource(dataSource).table("flyway_subject_fixture_history").locations("classpath:db/migration")
                .baselineOnMigrate(true).baselineVersion("85").target("86").load().migrate();
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .baselineOnMigrate(true).baselineVersion("225").target("226").load().migrate();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM share_links", Integer.class)).isEqualTo(1);
        assertThat(count("guest_entry_capabilities")).isZero();
        assertThat(count("guest_access_capabilities")).isZero();
        upgradeV226(dataSource);
        assertThat(Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .target("228").load().migrate().migrationsExecuted).isOne();
        sql.update("DELETE FROM share_links");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V77__create_shared_auth_rate_limits.sql"),
                new ClassPathResource("db/migration/V234__guest_retention_and_recovery.sql"))
                .execute(dataSource);
        assertThat(sql.queryForList("SELECT kind FROM guest_security_event", String.class))
                .containsExactlyInAnyOrder("INVITED", "CONSUMED", "EXCHANGED", "ISSUED", "FIRST_USE");
        assertThat(sql.queryForObject("SELECT recorded_at FROM guest_security_event WHERE kind='FIRST_USE'",
                LocalDateTime.class)).isEqualTo(LocalDateTime.parse("2026-12-27T12:01:00"));
        sql.update("DELETE FROM guest_security_event");
        sql.update("DELETE FROM guest_access_capabilities");
        sql.update("DELETE FROM guest_entry_capabilities");
    }

    private static void upgradeV226(DriverManagerDataSource dataSource) {
        String entry = UUID.randomUUID().toString();
        String link = UUID.randomUUID().toString();
        String quiz = UUID.randomUUID().toString();
        String revision = UUID.randomUUID().toString();
        String root = UUID.randomUUID().toString();
        String subject = UUID.randomUUID().toString();
        String credential = UUID.randomUUID().toString();
        sql.update("""
                INSERT INTO guest_entry_capabilities
                    (id, fingerprint, schema_version, family, resource_id, publication_id, legacy_link_id,
                     mode, issued_at, expires_at, exchanged_at)
                VALUES (UUID_TO_BIN(?), RANDOM_BYTES(32), 1, 'PRACTICE', UUID_TO_BIN(?), UUID_TO_BIN(?),
                        UUID_TO_BIN(?), 'PRACTICE_ONE_TIME', '2026-12-27 12:00:00',
                        '2026-12-27 13:00:00', '2026-12-27 12:00:00')
                """, entry, quiz, revision, link);
        sql.update("""
                INSERT INTO guest_access_capabilities
                    (id, fingerprint, schema_version, entry_id, root_id, subject_id, family, resource_id,
                     publication_id, scope, target_id, issued_at, expires_at, exchange_id, predecessor_id, first_used_at)
                VALUES (UUID_TO_BIN(?), RANDOM_BYTES(32), 1, UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?),
                        'PRACTICE', UUID_TO_BIN(?), UUID_TO_BIN(?), 'START', UUID_TO_BIN(?),
                        '2026-12-27 12:00:00', '2026-12-27 13:00:00', UUID_TO_BIN(UUID()), NULL, NULL),
                       (UUID_TO_BIN(?), RANDOM_BYTES(32), 1, UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?),
                        'PRACTICE', UUID_TO_BIN(?), UUID_TO_BIN(?), 'START', UUID_TO_BIN(?),
                        '2026-12-27 12:00:30', '2026-12-27 13:00:00', NULL, UUID_TO_BIN(?), '2026-12-27 12:01:00')
                """, root, entry, root, subject, quiz, revision, quiz,
                credential, entry, root, subject, quiz, revision, quiz, root);

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .baselineOnMigrate(true).baselineVersion("225").target("227").load().migrate();
        assertThat(sql.queryForObject("""
                SELECT first_used_at FROM guest_access_capabilities WHERE id=UUID_TO_BIN(?)
                """, LocalDateTime.class, root)).isEqualTo(LocalDateTime.parse("2026-12-27T12:01:00"));
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM guest_entry_capabilities WHERE id=UUID_TO_BIN(?) AND legacy_link_id=UUID_TO_BIN(?)
                    AND fingerprint IS NULL AND exchanged_at IS NOT NULL
                """, Integer.class, entry, link)).isEqualTo(1);
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM guest_access_capabilities WHERE entry_id=UUID_TO_BIN(?)
                    AND root_id=UUID_TO_BIN(?) AND (exchange_id IS NOT NULL OR predecessor_id=UUID_TO_BIN(?))
                """, Integer.class, entry, root, root)).isEqualTo(2);
    }

    @AfterAll static void cleanup() {
        if (admin != null && schema != null) admin.execute("DROP DATABASE IF EXISTS " + schema);
    }

    @BeforeEach void initialize() {
        service = newService();
        tx = AttemptTransactions.readCommitted(manager);
        exam = new Resource(Family.EXAM, UUID.randomUUID(), UUID.randomUUID());
    }

    @AfterEach void reset() {
        if (sql != null) {
            sql.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
                try (var ddl = connection.createStatement()) {
                    ddl.execute("DROP TRIGGER IF EXISTS reject_exchange");
                    ddl.execute("DROP TRIGGER IF EXISTS reject_guest_subject");
                }
                return null;
            });
            cleanupBatch.execute(java.util.List.of("DELETE FROM attempt_participant_subject", "DELETE FROM users",
                    "DELETE FROM guest_access_capabilities", "DELETE FROM guest_entry_capabilities",
                    "DELETE FROM guest_security_event", "DELETE FROM caller_effect", "DELETE FROM share_links",
                    "DELETE FROM auth_rate_limits"));
        }
        metrics.close();
    }

    @ParameterizedTest
    @CsvSource({"EXAM,NATIVE", "PRACTICE,WEB"})
    void publicExchangeResolvesTheSameGuestAfterACommittedResponseIsLost(Family family, Transport transport) {
        var resource = new Resource(family, UUID.randomUUID(), UUID.randomUUID());
        var entry = issue(resource, family == Family.EXAM ? EntryMode.EXAM_PERSONAL : EntryMode.PRACTICE_ONE_TIME);
        var command = exchangeCommand(entry.credential(), resource, transport, "192.0.2.1");
        var first = publicExchange().exchange(command);
        var firstPresentation = present(first.credential(), transport);
        var firstSubject = participantSubjects().resolveGuestStart(resource, firstPresentation);

        var replayed = publicExchange().exchange(command);
        assertThat(replayed.credential().fingerprint(ACCESS)).isEqualTo(first.credential().fingerprint(ACCESS));
        assertThat(replayed.expiresAt()).isEqualTo(first.expiresAt());
        assertThat(participantSubjects().resolveGuestStart(resource, present(replayed.credential(), transport)))
                .isEqualTo(firstSubject);

        var otherTransport = transport == Transport.WEB ? Transport.NATIVE : Transport.WEB;
        rejectExchange(Rejected.Reason.DENIED, () -> publicExchange().exchange(new GuestCapabilityExchange.Command(
                resource, command.invitation(), command.exchangeId(), otherTransport, "192.0.2.1", false)));
        service.rotate(Target.start(resource), firstPresentation, GuestCredential.generate(ACCESS));
        rejectExchange(Rejected.Reason.DENIED, () -> publicExchange().exchange(command));
        assertThat(count("guest_access_capabilities")).isEqualTo(2); // Original plus the genuine rotation.
        assertThat(count("attempt_participant_subject")).isZero();
        assertThat(count("users")).isZero();
    }

    @Test void publicExchangeChecksAuthorityAndPreservesIssuedAccessDuringLimiterOutage() {
        var entry = issue(exam, EntryMode.EXAM_PERSONAL);
        var command = exchangeCommand(entry.credential(), exam, Transport.NATIVE, "192.0.2.1");
        var wrongPublication = new Resource(Family.EXAM, exam.id(), UUID.randomUUID());
        rejectExchange(Rejected.Reason.DENIED, () -> publicExchange().exchange(
                exchangeCommand(GuestCredential.generate(ENTRY), exam, Transport.NATIVE, "192.0.2.1")));
        rejectExchange(Rejected.Reason.DENIED, () -> publicExchange().exchange(
                exchangeCommand(entry.credential(), wrongPublication, Transport.NATIVE, "192.0.2.1")));
        rejectExchange(Rejected.Reason.DENIED, () -> publicExchange().exchange(new GuestCapabilityExchange.Command(
                exam, command.invitation(), UUID.randomUUID(), Transport.NATIVE, "192.0.2.1", true)));
        assertThat(count("guest_access_capabilities")).isZero();

        var issued = publicExchange().exchange(command);
        var unavailable = publicExchange((quotas, consume) -> { throw new IllegalStateException("private fixture"); });
        var other = issue(exam, EntryMode.EXAM_PERSONAL);
        rejectExchange(Rejected.Reason.UNAVAILABLE, () -> unavailable.exchange(
                exchangeCommand(other.credential(), exam, Transport.NATIVE, "192.0.2.1")));
        assertThat(participantSubjects().resolveGuestStart(exam, present(issued.credential(), Transport.NATIVE))
                .target()).isEqualTo(Target.start(exam));
        assertThat(count("guest_access_capabilities")).isOne();
        service.revokeEntry(exam, other.entry().id());
        rejectExchange(Rejected.Reason.DENIED, () -> publicExchange().exchange(
                exchangeCommand(other.credential(), exam, Transport.NATIVE, "192.0.2.1")));
        clock.set(issued.expiresAt());
        rejectExchange(Rejected.Reason.DENIED, () -> publicExchange().exchange(command));
    }

    @ParameterizedTest
    @CsvSource({"WEB,60000,60", "WEB,500,1", "NATIVE,60000,0"})
    void actualHttpCredentialResolvesOnMySqlWithoutLeakingSqlParameters(
            Transport transport, long remainingMillis, int expectedMaxAge) throws Exception {
        var entry = issue(exam, EntryMode.EXAM_PERSONAL);
        clock.set(entry.entry().expiresAt().minusMillis(remainingMillis));
        var body = new ObjectMapper().writeValueAsString(Map.of("family", exam.family(), "resourceId", exam.id(),
                "publicationId", exam.publication(), "transport", transport,
                "invitation", entry.credential().valueForTransport()));
        var mvc = MockMvcBuilders.standaloneSetup(
                new GuestCapabilityExchangeController(publicExchange(), new TrustedProxyUtil(), clock)).build();
        var parameters = (Logger) LoggerFactory.getLogger("org.springframework.jdbc.core.StatementCreatorUtils");
        var statements = (Logger) LoggerFactory.getLogger(JdbcTemplate.class);
        var parameterLevel = parameters.getLevel();
        var statementLevel = statements.getLevel();
        var log = new ListAppender<ILoggingEvent>();
        log.start();
        parameters.addAppender(log);
        statements.addAppender(log);
        parameters.setLevel(Level.TRACE);
        statements.setLevel(Level.DEBUG);
        try {
            var response = mvc.perform(post(GuestCapabilityExchangeController.PATH).secure(true)
                            .header(GuestCapabilityExchangeController.IDEMPOTENCY_KEY, UUID.randomUUID())
                            .contentType("application/json").content(body))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.transport").value(transport.name()))
                    .andReturn().getResponse();
            String value;
            if (transport == Transport.WEB) {
                var cookie = response.getCookie(GuestCapabilityExchangeController.ACCESS_COOKIE);
                assertThat(cookie).isNotNull();
                assertThat(cookie.getMaxAge()).isEqualTo(expectedMaxAge);
                value = cookie.getValue();
            } else {
                value = new ObjectMapper().readTree(response.getContentAsString()).path("credential").asText();
            }
            var credential = GuestCredential.parse(ACCESS, value);
            var resolved = participantSubjects().resolveGuestStart(exam, present(credential, transport));
            assertThat(resolved.target()).isEqualTo(Target.start(exam));
            clock.set(entry.entry().expiresAt());
            denyParticipant(() -> participantSubjects().resolveGuestStart(exam, present(credential, transport)));
            assertThat(count("guest_access_capabilities")).isOne();
            assertThat(count("attempt_participant_subject")).isZero();
            var logged = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
            assertThat(logged).contains("auth_rate_limits", "guest_access_capabilities", "[private SQL text]")
                    .doesNotContain(value, entry.credential().valueForTransport(), credential.fingerprint(ACCESS).hex(),
                            resolved.subject().id().toString(), exam.id().toString(), exam.publication().toString());
        } finally {
            parameters.detachAppender(log);
            statements.detachAppender(log);
            parameters.setLevel(parameterLevel);
            statements.setLevel(statementLevel);
            log.stop();
        }
    }

    @Test void exchangeSuccessMetricFollowsTheOwningCommitAndIgnoresRolledBackWork() {
        var exchange = publicExchange();
        var entry = issue(exam, EntryMode.EXAM_PERSONAL);
        var command = exchangeCommand(entry.credential(), exam, Transport.NATIVE, "192.0.2.1");
        var successful = metrics.timer("quizmaker.attempt.guest.exchange", "outcome", "exchanged");

        tx.executeWithoutResult(status -> {
            exchange.exchange(command);
            assertThat(count("guest_access_capabilities")).isOne();
            assertThat(successful.count()).isZero();
            status.setRollbackOnly();
        });
        assertThat(count("guest_access_capabilities")).isZero();
        assertThat(successful.count()).isZero();

        tx.executeWithoutResult(status -> {
            exchange.exchange(command);
            assertThat(count("guest_access_capabilities")).isOne();
            assertThat(successful.count()).isZero();
        });
        assertThat(count("guest_access_capabilities")).isOne();
        assertThat(successful.count()).isOne();
    }

    @Test void publicExchangeUsesBothRollingLimitsAndSharesTheLastIpSlot() throws Exception {
        var exchange = publicExchange();
        var shared = issue(exam, EntryMode.EXAM_SHARED);
        for (int student = 1; student <= 5; student++) {
            exchange.exchange(exchangeCommand(shared.credential(), exam, Transport.NATIVE, "198.51.100." + student));
        }
        assertRateDenied(() -> exchange.exchange(
                exchangeCommand(shared.credential(), exam, Transport.NATIVE, "198.51.100.6")), 60);

        var classroomIp = "192.0.2.25";
        for (int student = 0; student < 29; student++) {
            exchange.exchange(exchangeCommand(issue(exam, EntryMode.EXAM_PERSONAL).credential(),
                    exam, Transport.WEB, classroomIp));
        }
        var one = exchangeCommand(issue(exam, EntryMode.EXAM_PERSONAL).credential(), exam, Transport.WEB, classroomIp);
        var two = exchangeCommand(issue(exam, EntryMode.EXAM_PERSONAL).credential(), exam, Transport.WEB, classroomIp);
        var barrier = new CyclicBarrier(2);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var a = workers.submit(() -> exchangeAtBarrier(exchange, one, barrier));
            var b = workers.submit(() -> exchangeAtBarrier(publicExchange(), two, barrier));
            assertThat(java.util.List.of(a.get(10, SECONDS), b.get(10, SECONDS))).containsExactlyInAnyOrder(0L, 60L);
            assertThat(count("guest_access_capabilities")).isEqualTo(35);
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(10, SECONDS)).isTrue();
        }

        clock.set(INITIAL.plusSeconds(59).plusMillis(200));
        assertRateDenied(() -> exchange.exchange(exchangeCommand(shared.credential(), exam, Transport.NATIVE,
                "198.51.100.6")), 1);
        clock.set(INITIAL.plusSeconds(60));
        exchange.exchange(exchangeCommand(shared.credential(), exam, Transport.NATIVE, "198.51.100.6"));
    }

    @Test void reachedWriteFailureAndCompetingExchangeLeaveOneCommittedPublicCredential() throws Exception {
        var exchange = publicExchange();
        var entry = issue(exam, EntryMode.EXAM_PERSONAL);
        var one = exchangeCommand(entry.credential(), exam, Transport.WEB, "192.0.2.1");
        var two = exchangeCommand(entry.credential(), exam, Transport.NATIVE, "192.0.2.2");
        sql.execute("""
                CREATE TRIGGER reject_exchange BEFORE UPDATE ON guest_entry_capabilities FOR EACH ROW
                BEGIN
                  IF EXISTS (SELECT 1 FROM guest_access_capabilities WHERE entry_id=OLD.id) THEN
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'reached private fixture';
                  END IF;
                END
                """);
        rejectExchange(Rejected.Reason.UNAVAILABLE, () -> exchange.exchange(one));
        assertThat(count("guest_access_capabilities")).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM guest_entry_capabilities WHERE exchanged_at IS NOT NULL",
                Integer.class)).isZero();
        sql.execute("DROP TRIGGER reject_exchange");

        var workers = Executors.newSingleThreadExecutor();
        try {
            var waiting = tx.execute(status -> {
                exchange.exchange(one);
                var contender = workers.submit(() -> rejectExchange(Rejected.Reason.DENIED,
                        () -> publicExchange().exchange(two)));
                checked(() -> awaitWaiter("guest_entry_capabilities", contender));
                return contender;
            });
            waiting.get(10, SECONDS);
            var replayed = publicExchange().exchange(one);
            assertThat(participantSubjects().resolveGuestStart(exam, present(replayed.credential(), Transport.WEB))
                    .target()).isEqualTo(Target.start(exam));
            assertThat(count("guest_access_capabilities")).isOne();
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(10, SECONDS)).isTrue();
        }
    }

    private static long exchangeAtBarrier(GuestCapabilityExchange exchange, GuestCapabilityExchange.Command command,
                                          CyclicBarrier barrier) throws Exception {
        barrier.await(10, SECONDS);
        try {
            exchange.exchange(command);
            return 0;
        } catch (Rejected failure) {
            assertThat(failure.reason()).isEqualTo(Rejected.Reason.RATE_LIMITED);
            return failure.retryAfterSeconds();
        }
    }

    private static GuestCapabilityExchange.Command exchangeCommand(GuestCredential entry, Resource resource,
                                                                  Transport transport, String ip) {
        return new GuestCapabilityExchange.Command(resource, entry.valueForTransport(), UUID.randomUUID(),
                transport, ip, false);
    }

    private static GuestCredentialTransport present(GuestCredential credential, Transport transport) {
        return transport == Transport.WEB ? web(credential)
                : () -> new Presentation(null, credential.valueForTransport(), false);
    }

    private static void assertRateDenied(Runnable work, long delay) {
        assertThatThrownBy(work::run).isInstanceOfSatisfying(Rejected.class, failure -> {
            assertThat(failure.reason()).isEqualTo(Rejected.Reason.RATE_LIMITED);
            assertThat(failure.retryAfterSeconds()).isEqualTo(delay);
        }).hasNoCause();
    }

    private static void rejectExchange(Rejected.Reason reason, Runnable work) {
        assertThatThrownBy(work::run).isInstanceOfSatisfying(Rejected.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason)).hasNoCause();
    }

    private GuestCapabilityExchange publicExchange() {
        var settings = new AuthRateLimitProperties();
        return publicExchange(new MySqlAuthRateLimitStore(sql, new ObjectMapper(), manager, settings, clock));
    }

    private GuestCapabilityExchange publicExchange(AuthRateLimitStore limiter) {
        var capabilities = newService();
        var resolver = participantSubjects(capabilities, attemptSubjects());
        var settings = new AuthRateLimitProperties();
        settings.setKeySecret("fixture".repeat(8));
        return new GuestCapabilityExchangeImpl(capabilities, resolver, limiter, settings, manager, metrics);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void resolvesIssuedStartCredentialInBothTransportsWithoutCreatingOrUsingABinding(boolean practice) {
        var resource = practice ? new Resource(Family.PRACTICE, UUID.randomUUID(), UUID.randomUUID()) : exam;
        var entry = issue(resource, practice ? EntryMode.PRACTICE_SHARED : EntryMode.EXAM_SHARED);
        var access = GuestCredential.generate(ACCESS);
        var grant = service.exchange(resource, entry.credential(), UUID.randomUUID(), access);
        var resolver = participantSubjects();
        var expected = new Guest(grant.subject(), Target.start(resource));

        assertThat(resolver.resolveGuestStart(resource, web(access))).isEqualTo(expected);
        assertThat(resolver.resolveGuestStart(resource, () -> new Presentation(null, access.valueForTransport(), false)))
                .isEqualTo(expected);
        denyParticipant(() -> resolver.resolveGuestStart(resource, web(entry.credential())));
        denyParticipant(() -> resolver.resolveGuestStart(resource,
                () -> new Presentation(access.valueForTransport(), access.valueForTransport(), false)));
        denyParticipant(() -> resolver.resolveGuestStart(resource, () -> new Presentation(null, null, false)));
        denyParticipant(() -> resolver.resolveGuestStart(resource, () -> new Presentation("malformed", null, false)));
        denyParticipant(() -> resolver.resolveGuestStart(resource,
                () -> new Presentation(access.fingerprint(ACCESS).hex(), null, false)));
        var otherPublication = new Resource(resource.family(), resource.id(), UUID.randomUUID());
        denyParticipant(() -> resolver.resolveGuestStart(otherPublication, web(access)));
        denyParticipant(() -> resolver.resolveGuestStart(resource, web(GuestCredential.generate(ACCESS))));
        assertThat(resolver.resolveGuestStart(resource, web(access))).isEqualTo(expected);
        clock.set(grant.expiresAt());
        denyParticipant(() -> resolver.resolveGuestStart(resource, web(access)));

        assertThat(firstUse(grant)).isNull();
        assertThat(count("attempt_participant_subject")).isZero();
        assertThat(count("guest_access_capabilities")).isOne();
        assertThat(count("users")).isZero();
    }

    @Test void checksTheBoundGuestAndCurrentOperationOnEveryResolution() {
        var entry = issue(exam, EntryMode.EXAM_SHARED);
        var firstAdmission = GuestCredential.generate(ACCESS);
        var secondAdmission = GuestCredential.generate(ACCESS);
        var firstGrant = service.exchange(exam, entry.credential(), UUID.randomUUID(), firstAdmission);
        var secondGrant = service.exchange(exam, entry.credential(), UUID.randomUUID(), secondAdmission);
        var firstAttempt = UUID.randomUUID();
        var secondAttempt = UUID.randomUUID();
        var bindings = guestSubjects(service);
        tx.execute(status -> bindings.bindOrReplay(firstAttempt, exam, web(firstAdmission)));
        tx.execute(status -> bindings.bindOrReplay(secondAttempt, exam, web(secondAdmission)));

        var execution = new Target(exam, Scope.EXECUTE, firstAttempt);
        var result = new Target(exam, Scope.RESULT, UUID.randomUUID());
        var executionCredential = GuestCredential.generate(ACCESS);
        var resultCredential = GuestCredential.generate(ACCESS);
        var wrongGuestCredential = GuestCredential.generate(ACCESS);
        var unboundCredential = GuestCredential.generate(ACCESS);
        var unbound = new Target(exam, Scope.EXECUTE, UUID.randomUUID());
        var deadline = entry.entry().expiresAt().plusSeconds(60);
        var executionGrant = service.issueAccess(firstGrant.id(), firstGrant.subject(), execution, deadline,
                executionCredential);
        var resultGrant = service.issueAccess(firstGrant.id(), firstGrant.subject(), result, deadline, resultCredential);
        service.issueAccess(secondGrant.id(), secondGrant.subject(), execution, deadline, wrongGuestCredential);
        service.issueAccess(firstGrant.id(), firstGrant.subject(), unbound, deadline, unboundCredential);
        var resolver = participantSubjects();

        assertThat(resolver.resolveAttempt(firstAttempt, execution, web(executionCredential)))
                .isEqualTo(new Guest(firstGrant.subject(), execution));
        denyParticipant(() -> resolver.resolveAttempt(secondAttempt,
                new Target(exam, Scope.EXECUTE, secondAttempt), web(executionCredential)));
        denyParticipant(() -> resolver.resolveAttempt(firstAttempt, execution, web(firstAdmission)));
        denyParticipant(() -> resolver.resolveAttempt(firstAttempt, execution, web(wrongGuestCredential)));
        denyParticipant(() -> resolver.resolveAttempt(unbound.id(), unbound, web(unboundCredential)));
        denyParticipant(() -> resolver.resolveAttempt(firstAttempt, result, web(executionCredential)));
        assertThat(resolver.resolveAttempt(firstAttempt, result, web(resultCredential)))
                .isEqualTo(new Guest(firstGrant.subject(), result));
        denyParticipant(() -> resolver.resolveAttempt(secondAttempt, result, web(resultCredential)));

        var rotated = GuestCredential.generate(ACCESS);
        var rotatedGrant = service.rotate(execution, web(executionCredential), rotated);
        denyParticipant(() -> resolver.resolveAttempt(firstAttempt, execution, web(executionCredential)));
        service.revokeEntry(exam, entry.entry().id());
        denyParticipant(() -> resolver.resolveGuestStart(exam, web(firstAdmission)));
        assertThat(resolver.resolveAttempt(firstAttempt, execution, web(rotated)))
                .isEqualTo(new Guest(firstGrant.subject(), execution));
        service.revokeAccess(execution, executionGrant.id());
        denyParticipant(() -> resolver.resolveAttempt(firstAttempt, execution, web(rotated)));
        assertThat(resolver.resolveAttempt(firstAttempt, result, web(resultCredential)))
                .isEqualTo(new Guest(firstGrant.subject(), result));

        assertThat(count("attempt_participant_subject")).isEqualTo(2);
        assertThat(count("guest_access_capabilities")).isEqualTo(7);
        assertThat(firstUse(executionGrant)).isNull();
        assertThat(firstUse(rotatedGrant)).isNull();
        assertThat(firstUse(resultGrant)).isNull();
    }

    @ParameterizedTest
    @CsvSource({
            "READ_COMMITTED,false,",
            "READ_COMMITTED,true,READ_ONLY",
            "REPEATABLE_READ,false,INCOMPATIBLE_ISOLATION",
            "DEFAULT,false,INCOMPATIBLE_ISOLATION"
    })
    void guestResolutionRequiresWritableReadCommittedBeforeCapabilityOrBindingReads(
            String isolation, boolean readOnly, AttemptTransactionException.Reason rejected) {
        var entry = issue(exam, EntryMode.EXAM_SHARED);
        var admission = GuestCredential.generate(ACCESS);
        var grant = service.exchange(exam, entry.credential(), UUID.randomUUID(), admission);
        var attempt = UUID.randomUUID();
        var bindings = guestSubjects(service);
        tx.executeWithoutResult(status -> bindings.bindOrReplay(attempt, exam, web(admission)));
        var target = new Target(exam, Scope.REVIEW, UUID.randomUUID());
        var review = GuestCredential.generate(ACCESS);
        var reviewGrant = service.issueAccess(grant.id(), grant.subject(), target, INITIAL.plusSeconds(60), review);
        var observedCapabilities = spy(service);
        var observedSubjects = spy(attemptSubjects());
        var resolver = participantSubjects(observedCapabilities, observedSubjects);
        var outer = new TransactionTemplate(manager);
        outer.setIsolationLevelName("ISOLATION_" + isolation);
        outer.setReadOnly(readOnly);

        outer.executeWithoutResult(status -> {
            assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class))
                    .isEqualTo(isolation.equals("READ_COMMITTED") ? "READ-COMMITTED" : "REPEATABLE-READ");
            if (rejected == null) {
                assertThat(resolver.resolveGuestStart(exam, web(admission)))
                        .isEqualTo(new Guest(grant.subject(), Target.start(exam)));
                assertThat(resolver.resolveAttempt(attempt, target, web(review)))
                        .isEqualTo(new Guest(grant.subject(), target));
                verify(observedCapabilities).resolve(eq(Target.start(exam)), any());
                verify(observedCapabilities).resolve(eq(target), any());
                verify(observedSubjects).read(attempt);
            } else {
                rejectTransaction(rejected, () -> resolver.resolveGuestStart(exam, web(admission)));
                rejectTransaction(rejected, () -> resolver.resolveAttempt(attempt, target, web(review)));
                verifyNoInteractions(observedCapabilities, observedSubjects);
                assertThat(status.isRollbackOnly()).isFalse();
            }
        });

        assertThat(firstUse(reviewGrant)).isNull();
        assertThat(count("attempt_participant_subject")).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void attemptGuestEvidenceSeparatesInvitedLearnersAndReplaysAfterCredentialRotation(boolean practice) {
        var resource = practice ? new Resource(Family.PRACTICE, UUID.randomUUID(), UUID.randomUUID()) : exam;
        var entry = issue(resource, practice ? EntryMode.PRACTICE_SHARED : EntryMode.EXAM_SHARED);
        var firstCredential = GuestCredential.generate(ACCESS);
        var secondCredential = GuestCredential.generate(ACCESS);
        var first = service.exchange(resource, entry.credential(), UUID.randomUUID(), firstCredential);
        var second = service.exchange(resource, entry.credential(), UUID.randomUUID(), secondCredential);
        var bindings = guestSubjects(service);
        var firstAttempt = UUID.randomUUID();
        var secondAttempt = UUID.randomUUID();
        var firstBinding = tx.execute(status -> bindings.bindOrReplay(firstAttempt, resource, web(firstCredential)));
        var secondBinding = tx.execute(status -> bindings.bindOrReplay(secondAttempt, resource, web(secondCredential)));
        assertThat(firstBinding).isEqualTo(new GuestAttemptSubject(firstAttempt, 1, first.subject(),
                entry.entry().id(), resource, entry.entry().expiresAt()));
        assertThat(secondBinding.guest()).isEqualTo(second.subject()).isNotEqualTo(firstBinding.guest());
        assertThat(count("attempt_participant_subject")).isEqualTo(2);
        assertThat(count("users")).isZero();

        var replacement = GuestCredential.generate(ACCESS);
        service.rotate(first.target(), web(firstCredential), replacement);
        var restarted = guestSubjects(newService());
        rejectSubject(SUBJECT_UNAVAILABLE,
                () -> tx.execute(status -> restarted.bindOrReplay(firstAttempt, resource, web(firstCredential))));
        var replay = tx.execute(status -> restarted.bindOrReplay(firstAttempt, resource, web(replacement)));
        assertThat(replay).isEqualTo(firstBinding);
        assertThat(attemptSubjects().read(firstAttempt)).isEqualTo(new AttemptSubjectLookup.GuestBound(firstBinding));
        assertThat(attemptSubjects().read(secondAttempt)).isEqualTo(new AttemptSubjectLookup.GuestBound(secondBinding));
        assertThat(sql.queryForMap("""
                EXPLAIN SELECT guest_subject_id FROM attempt_participant_subject WHERE attempt_id=UUID_TO_BIN(?)
                """, firstAttempt.toString())).containsEntry("key", "PRIMARY").containsEntry("type", "const");
    }

    @Test void guestBindingRequiresAnOnlineStartCredentialForTheExactPublicationAndOwningTransaction() {
        var entry = issue(exam, EntryMode.EXAM_PERSONAL);
        var credential = GuestCredential.generate(ACCESS);
        var grant = service.exchange(exam, entry.credential(), UUID.randomUUID(), credential);
        var bindings = guestSubjects(service);
        var attempt = UUID.randomUUID();
        var changedPublication = new Resource(exam.family(), exam.id(), UUID.randomUUID());
        rejectSubject(PERSISTENCE_UNAVAILABLE, () -> bindings.bindOrReplay(attempt, exam, web(credential)));
        rejectSubject(SUBJECT_UNAVAILABLE,
                () -> tx.execute(status -> bindings.bindOrReplay(attempt, changedPublication, web(credential))));
        rejectSubject(SUBJECT_UNAVAILABLE,
                () -> tx.execute(status -> bindings.bindOrReplay(attempt, exam, web(entry.credential()))));
        rejectSubject(SUBJECT_UNAVAILABLE, () -> tx.execute(status -> bindings.bindOrReplay(attempt, exam,
                () -> new Presentation(credential.valueForTransport(), null, true))));
        assertThat(firstUse(grant)).isNull();
        assertThat(count("attempt_participant_subject")).isZero();

        var accepted = tx.execute(status -> bindings.bindOrReplay(attempt, exam, web(credential)));
        var execution = GuestCredential.generate(ACCESS);
        service.issueAccess(grant.id(), grant.subject(), new Target(exam, Scope.EXECUTE, attempt),
                INITIAL.plusSeconds(3000), execution);
        rejectSubject(SUBJECT_UNAVAILABLE,
                () -> tx.execute(status -> bindings.bindOrReplay(attempt, exam, web(execution))));
        clock.set(grant.expiresAt());
        rejectSubject(SUBJECT_UNAVAILABLE,
                () -> tx.execute(status -> bindings.bindOrReplay(attempt, exam, web(credential))));
        assertThat(attemptSubjects().read(attempt)).isEqualTo(new AttemptSubjectLookup.GuestBound(accepted));
        assertThat(count("attempt_participant_subject")).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void guestBindingSerializesExactReplayAndConflictingFirstWriters(boolean sameGuest) throws Exception {
        var entry = issue(exam, EntryMode.EXAM_SHARED);
        var first = GuestCredential.generate(ACCESS);
        var second = sameGuest ? first : GuestCredential.generate(ACCESS);
        var firstGrant = service.exchange(exam, entry.credential(), UUID.randomUUID(), first);
        var secondGrant = sameGuest ? firstGrant : service.exchange(exam, entry.credential(), UUID.randomUUID(), second);
        var attempt = UUID.randomUUID();
        var bindings = guestSubjects(service);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var contender = tx.execute(status -> {
                bindings.bindOrReplay(attempt, exam, web(first));
                var pending = pool.submit(() -> {
                    if (sameGuest) return tx.execute(other -> bindings.bindOrReplay(attempt, exam, web(second)));
                    rejectSubject(SUBJECT_CONFLICT,
                            () -> tx.execute(other -> bindings.bindOrReplay(attempt, exam, web(second))));
                    return null;
                });
                checked(() -> awaitWaiter(sameGuest ? "guest_access_capabilities" : "attempt_participant_subject", pending));
                return pending;
            });
            var retained = new GuestAttemptSubject(attempt, 1, firstGrant.subject(), firstGrant.entryId(), exam, firstGrant.expiresAt());
            assertThat(contender.get(10, SECONDS)).isEqualTo(sameGuest ? retained : null);
            assertThat(attemptSubjects().read(attempt)).isEqualTo(new AttemptSubjectLookup.GuestBound(retained));
            assertThat(firstUse(secondGrant)).isEqualTo(sameGuest ? INITIAL : null);
            assertThat(count("attempt_participant_subject")).isOne();
            assertThat(bindingCount("created")).isEqualTo(1);
            assertThat(bindingCount("replayed")).isEqualTo(sameGuest ? 1 : 0);
            assertThat(bindingCount("subject_conflict")).isEqualTo(sameGuest ? 0 : 1);
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, SECONDS)).isTrue();
        }
    }

    @Test void neitherSubtypeCanOverwriteTheOtherOrGrantGuestAccessAsAUser() {
        var user = UUID.randomUUID();
        sql.update("INSERT INTO users VALUES (UUID_TO_BIN(?),'registered',TRUE,FALSE)", user.toString());
        var entry = issue(exam, EntryMode.EXAM_SHARED);
        var credential = GuestCredential.generate(ACCESS);
        var grant = service.exchange(exam, entry.credential(), UUID.randomUUID(), credential);
        var authenticated = AttemptSubject.authenticated(UUID.randomUUID(), user);
        var subjects = attemptSubjects();
        var guests = guestSubjects(service);
        subjects.bindOrReplay(user, authenticated);
        rejectSubject(SUBJECT_CONFLICT, () -> tx.execute(status ->
                guests.bindOrReplay(authenticated.attemptId(), exam, web(credential))));
        assertThat(firstUse(grant)).isNull();
        assertThat(subjects.read(authenticated.attemptId())).isEqualTo(new AttemptSubjectLookup.Bound(authenticated));

        var guestAttempt = UUID.randomUUID();
        tx.execute(status -> guests.bindOrReplay(guestAttempt, exam, web(credential)));
        rejectSubject(SUBJECT_CONFLICT, () -> subjects.bindOrReplay(user, AttemptSubject.authenticated(guestAttempt, user)));
        var access = new JdbcAttemptAccessRepository(new NamedParameterJdbcTemplate(sql));
        var restricted = tx.execute(status -> access.lockEvidence(guestAttempt, user));
        assertThat(restricted).isEmpty();
        rejectInvalidIdentityShape(() -> sql.update("""
                UPDATE attempt_participant_subject SET user_id=UUID_TO_BIN(?) WHERE attempt_id=UUID_TO_BIN(?)
                """, user.toString(), guestAttempt.toString()));
        rejectInvalidIdentityShape(() -> sql.update("""
                UPDATE attempt_participant_subject SET guest_resource_family=NULL WHERE attempt_id=UUID_TO_BIN(?)
                """, guestAttempt.toString()));
        assertThat(count("attempt_participant_subject")).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void guestAndUserFirstWritersUseOneAttemptSlot(boolean guestFirst) throws Exception {
        var user = UUID.randomUUID();
        sql.update("INSERT INTO users VALUES (UUID_TO_BIN(?),'registered',TRUE,FALSE)", user.toString());
        var entry = issue(exam, EntryMode.EXAM_SHARED);
        var credential = GuestCredential.generate(ACCESS);
        var grant = service.exchange(exam, entry.credential(), UUID.randomUUID(), credential);
        var attempt = UUID.randomUUID();
        var users = attemptSubjects();
        var guests = guestSubjects(service);
        var userSubject = AttemptSubject.authenticated(attempt, user);
        Runnable guestWrite = () -> guests.bindOrReplay(attempt, exam, web(credential));
        Runnable userWrite = () -> users.bindOrReplay(user, userSubject);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var contender = tx.execute(status -> {
                (guestFirst ? guestWrite : userWrite).run();
                var pending = pool.submit(() -> rejectSubject(SUBJECT_CONFLICT, () ->
                        tx.executeWithoutResult(other -> (guestFirst ? userWrite : guestWrite).run())));
                checked(() -> awaitWaiter("attempt_participant_subject", pending));
                return pending;
            });
            contender.get(10, SECONDS);
            var expected = guestFirst
                    ? new AttemptSubjectLookup.GuestBound(new GuestAttemptSubject(attempt, 1, grant.subject(), grant.entryId(), exam, grant.expiresAt()))
                    : new AttemptSubjectLookup.Bound(userSubject);
            assertThat(users.read(attempt)).isEqualTo(expected);
            assertThat(firstUse(grant)).isEqualTo(guestFirst ? INITIAL : null);
            assertThat(count("attempt_participant_subject")).isOne();
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, SECONDS)).isTrue();
        }
    }

    @Test void reachedGuestInsertFailureAndCallerRollbackLeaveNeitherSubjectNorFirstUse() {
        var entry = issue(exam, EntryMode.EXAM_SHARED);
        var credential = GuestCredential.generate(ACCESS);
        var grant = service.exchange(exam, entry.credential(), UUID.randomUUID(), credential);
        var attempt = UUID.randomUUID();
        var guestSubjects = guestSubjects(service);
        sql.execute("""
                CREATE TRIGGER reject_guest_subject AFTER INSERT ON attempt_participant_subject FOR EACH ROW
                BEGIN
                    SET @guest_subject_insert_reached = (NEW.subject_type = 'CAPABILITY_GUEST');
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'private fixture diagnostic';
                END
                """);
        rejectSubject(PERSISTENCE_UNAVAILABLE, () -> tx.execute(status -> {
            try {
                return guestSubjects.bindOrReplay(attempt, exam, web(credential));
            } catch (AttemptSubjectException failure) {
                assertThat(sql.queryForObject("SELECT @guest_subject_insert_reached", Integer.class)).isOne();
                assertThat(status.isRollbackOnly()).isTrue();
                throw failure;
            }
        }));
        assertThat(firstUse(grant)).isNull();
        assertThat(attemptSubjects().read(attempt)).isInstanceOf(AttemptSubjectLookup.LegacyOrUnbound.class);
        sql.execute("DROP TRIGGER reject_guest_subject");
        tx.executeWithoutResult(status -> {
            guestSubjects.bindOrReplay(attempt, exam, web(credential));
            assertThat(firstUse(grant)).isEqualTo(INITIAL);
            assertThat(count("attempt_participant_subject")).isOne();
            status.setRollbackOnly();
        });
        assertThat(firstUse(grant)).isNull();
        assertThat(count("attempt_participant_subject")).isZero();
        var retried = tx.execute(status -> guestSubjects(newService()).bindOrReplay(attempt, exam, web(credential)));
        assertThat(retried).isNotNull();
        assertThat(firstUse(grant)).isEqualTo(INITIAL);
        assertThat(count("attempt_participant_subject")).isOne();
    }

    @Test void guestBindingCountersDistinguishCreationAndReplayAfterTheOwnerCommits() {
        var entry = issue(exam, EntryMode.EXAM_SHARED);
        var credential = GuestCredential.generate(ACCESS);
        service.exchange(exam, entry.credential(), UUID.randomUUID(), credential);
        var bindings = guestSubjects(service);
        var attempt = UUID.randomUUID();

        tx.executeWithoutResult(status -> {
            bindings.bindOrReplay(attempt, exam, web(credential));
            assertThat(bindingCount("created")).isZero();
            status.setRollbackOnly();
        });
        assertThat(count("attempt_participant_subject")).isZero();
        assertThat(bindingCount("created")).isZero();
        assertThat(bindingCount("replayed")).isZero();

        var created = tx.execute(status -> {
            var binding = bindings.bindOrReplay(attempt, exam, web(credential));
            assertThat(bindingCount("created")).isZero();
            return binding;
        });
        assertThat(bindingCount("created")).isEqualTo(1);
        assertThat(bindingCount("replayed")).isZero();

        tx.executeWithoutResult(status -> {
            assertThat(bindings.bindOrReplay(attempt, exam, web(credential))).isEqualTo(created);
            status.setRollbackOnly();
        });
        assertThat(bindingCount("replayed")).isZero();

        tx.executeWithoutResult(status -> {
            assertThat(bindings.bindOrReplay(attempt, exam, web(credential))).isEqualTo(created);
            assertThat(bindingCount("replayed")).isZero();
        });
        assertThat(count("attempt_participant_subject")).isOne();
        assertThat(bindingCount("created")).isEqualTo(1);
        assertThat(bindingCount("replayed")).isEqualTo(1);
    }

    @Test void onlyTheWaitingGuestIsCountedAsCreatedAfterTheFirstWriterRollsBack() throws Exception {
        var entry = issue(exam, EntryMode.EXAM_SHARED);
        var first = GuestCredential.generate(ACCESS);
        var second = GuestCredential.generate(ACCESS);
        var firstGrant = service.exchange(exam, entry.credential(), UUID.randomUUID(), first);
        var secondGrant = service.exchange(exam, entry.credential(), UUID.randomUUID(), second);
        var attempt = UUID.randomUUID();
        var bindings = guestSubjects(service);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var contender = tx.execute(status -> {
                bindings.bindOrReplay(attempt, exam, web(first));
                var pending = pool.submit(() -> tx.execute(other -> bindings.bindOrReplay(attempt, exam, web(second))));
                checked(() -> awaitWaiter("attempt_participant_subject", pending));
                assertThat(bindingCount("created")).isZero();
                status.setRollbackOnly();
                return pending;
            });
            var winner = contender.get(10, SECONDS);
            assertThat(winner.guest()).isEqualTo(secondGrant.subject());
            assertThat(attemptSubjects().read(attempt)).isEqualTo(new AttemptSubjectLookup.GuestBound(winner));
            assertThat(firstUse(firstGrant)).isNull();
            assertThat(firstUse(secondGrant)).isEqualTo(INITIAL);
            assertThat(bindingCount("created")).isEqualTo(1);
            assertThat(bindingCount("replayed")).isZero();
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, SECONDS)).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rollbackToEarlierSavepointDiscardsGuestBindingMetricEvenWhenTheOwnerCommits(boolean replay) {
        var entry = issue(exam, EntryMode.EXAM_SHARED);
        var credential = GuestCredential.generate(ACCESS);
        var grant = service.exchange(exam, entry.credential(), UUID.randomUUID(), credential);
        var bindings = guestSubjects(service);
        var attempt = UUID.randomUUID();
        if (replay) tx.execute(status -> bindings.bindOrReplay(attempt, exam, web(credential)));

        tx.executeWithoutResult(status -> {
            var savepoint = status.createSavepoint();
            var binding = bindings.bindOrReplay(attempt, exam, web(credential));
            assertThat(binding.guest()).isEqualTo(grant.subject());
            assertThat(count("attempt_participant_subject")).isOne();
            assertThat(firstUse(grant)).isEqualTo(INITIAL);
            status.rollbackToSavepoint(savepoint);
            status.releaseSavepoint(savepoint);
            assertThat(recordStart(grant)).isOne();
        });

        assertThat(count("caller_effect")).isOne();
        assertThat(count("attempt_participant_subject")).isEqualTo(replay ? 1 : 0);
        assertThat(firstUse(grant)).isEqualTo(replay ? INITIAL : null);
        assertThat(bindingCount("created")).isEqualTo(replay ? 1 : 0);
        assertThat(bindingCount("replayed")).isZero();
    }

    @Test void rollbackToLaterSavepointsKeepsEarlierMetricsAndCountsACommittedRetryOnce() {
        var entry = issue(exam, EntryMode.EXAM_SHARED);
        var credential = GuestCredential.generate(ACCESS);
        var grant = service.exchange(exam, entry.credential(), UUID.randomUUID(), credential);
        var bindings = guestSubjects(service);
        var attempt = UUID.randomUUID();

        tx.executeWithoutResult(status -> {
            var created = bindings.bindOrReplay(attempt, exam, web(credential));
            var first = status.createSavepoint();
            assertThat(bindings.bindOrReplay(attempt, exam, web(credential))).isEqualTo(created);
            status.rollbackToSavepoint(first);
            status.releaseSavepoint(first);

            assertThat(bindings.bindOrReplay(attempt, exam, web(credential))).isEqualTo(created);
            var second = status.createSavepoint();
            assertThat(bindings.bindOrReplay(attempt, exam, web(credential))).isEqualTo(created);
            status.rollbackToSavepoint(second);
            status.releaseSavepoint(second);
        });

        assertThat(count("attempt_participant_subject")).isOne();
        assertThat(firstUse(grant)).isEqualTo(INITIAL);
        assertThat(bindingCount("created")).isEqualTo(1);
        assertThat(bindingCount("replayed")).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"exam", "practice", "legacy"})
    void guestSubjectDiagnosticsRedactIdentifiersIncludingTheLegacyLink(String entryKind) {
        var resource = entryKind.equals("exam") ? exam : new Resource(Family.PRACTICE, UUID.randomUUID(), UUID.randomUUID());
        var credential = GuestCredential.generate(ACCESS);
        UUID link;
        Grant grant;
        if (entryKind.equals("legacy")) {
            link = legacyLink(resource, false);
            service.issueLegacyEntry(resource, link, INITIAL.plusSeconds(600));
            grant = service.exchangeLegacy(resource, link, UUID.randomUUID(), credential);
        } else {
            link = null;
            var entry = issue(resource, resource.family() == Family.EXAM ? EntryMode.EXAM_SHARED : EntryMode.PRACTICE_SHARED);
            grant = service.exchange(resource, entry.credential(), UUID.randomUUID(), credential);
        }
        var attempt = UUID.randomUUID();
        var logger = (Logger) LoggerFactory.getLogger("org.springframework.jdbc.core.StatementCreatorUtils");
        var sqlLogger = (Logger) LoggerFactory.getLogger(JdbcTemplate.class);
        var originalLevel = logger.getLevel();
        var originalSqlLevel = sqlLogger.getLevel();
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        sqlLogger.addAppender(appender);
        logger.setLevel(Level.TRACE);
        sqlLogger.setLevel(Level.DEBUG);
        try {
            var resolved = participantSubjects().resolveGuestStart(resource, web(credential));
            var binding = tx.execute(status -> guestSubjects(service).bindOrReplay(attempt, resource, web(credential)));
            var read = attemptSubjects().read(attempt);
            var messages = String.join("\n", appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
            assertThat(messages).contains("[private SQL text]").doesNotContain(credential.valueForTransport(),
                    credential.fingerprint(ACCESS).hex(),
                    attempt.toString(), grant.id().toString(), grant.entryId().toString(),
                    grant.subject().id().toString(), resource.id().toString(), resource.publication().toString());
            if (link != null) {
                assertThat(messages).contains("SELECT one_time, expires_at FROM share_links").doesNotContain(link.toString());
            }
            assertThat(read.toString()).contains(binding.toString()).doesNotContain(attempt.toString());
            assertThat(resolved.toString()).doesNotContain(credential.valueForTransport(), grant.subject().id().toString(),
                    resource.id().toString(), resource.publication().toString());
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(originalLevel);
            sqlLogger.detachAppender(appender);
            sqlLogger.setLevel(originalSqlLevel);
            appender.stop();
        }
    }

    private double bindingCount(String outcome) {
        var counter = metrics.find("quizmaker.attempt.guest.subject.bindings").tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test void sharedEntryProducesIndependentGuestsAndLostResponseReplaysIntoFreshService() {
        var entry = issue(exam, EntryMode.EXAM_SHARED);
        var one = GuestCredential.generate(ACCESS);
        var two = GuestCredential.generate(ACCESS);
        var exchange = UUID.randomUUID();
        var first = service.exchange(exam, entry.credential(), exchange, one);
        var second = service.exchange(exam, entry.credential(), UUID.randomUUID(), two);
        assertThat(first.subject()).isNotEqualTo(second.subject());
        assertThat(newService().exchange(exam, entry.credential(), exchange, one)).isEqualTo(first);
        deny(() -> newService().exchange(exam, entry.credential(), exchange, two));
        assertThat(count("guest_access_capabilities")).isEqualTo(2);
        assertThat(metrics.get("quizmaker.attempt.guest.receipt.replays").tag("operation", "exchange").counter().count())
                .isEqualTo(1);
        assertThat(service.resolve(Target.start(exam), web(two))).isEqualTo(second);
        assertThat(service.resolve(Target.start(exam), () -> new Presentation(null, one.valueForTransport(), false)))
                .isEqualTo(first);
        assertThat(sql.queryForList("SELECT LOWER(HEX(fingerprint)) FROM guest_access_capabilities", String.class))
                .containsExactlyInAnyOrder(one.fingerprint(ACCESS).hex(), two.fingerprint(ACCESS).hex());
        var plan = sql.queryForMap("EXPLAIN SELECT id FROM guest_access_capabilities WHERE fingerprint=UNHEX(?)",
                one.fingerprint(ACCESS).hex());
        assertThat(plan.get("key")).isEqualTo("fingerprint");
        assertThat(((Number) plan.get("rows")).intValue()).isEqualTo(1);
    }

    @Test void rejectsCrossPublicationScopeTargetUnknownMixedAndExpiredWithOneSafeOutcome() {
        var entry = issue(exam, EntryMode.EXAM_PERSONAL);
        var access = GuestCredential.generate(ACCESS);
        service.exchange(exam, entry.credential(), UUID.randomUUID(), access);
        var otherPublication = new Resource(Family.EXAM, exam.id(), UUID.randomUUID());
        deny(() -> service.resolve(Target.start(otherPublication), web(access)));
        deny(() -> service.resolve(new Target(exam, Scope.RESULT, UUID.randomUUID()), web(access)));
        deny(() -> service.resolve(Target.start(exam), web(GuestCredential.generate(ACCESS))));
        deny(() -> service.resolve(Target.start(exam), () -> new Presentation(access.valueForTransport(), null, true)));
        deny(() -> service.resolve(Target.start(exam), () -> new Presentation(access.fingerprint(ACCESS).hex(), null, false)));
        assertThat(service.resolve(Target.start(exam), web(access)).target()).isEqualTo(Target.start(exam));
        assertThatThrownBy(() -> service.resolve(Target.start(exam), () -> {
            throw new IllegalStateException("synthetic transport failure");
        })).isInstanceOf(GuestAccessException.class).hasMessage("UNAVAILABLE").hasNoCause();
        clock.set(entry.entry().expiresAt());
        deny(() -> service.resolve(Target.start(exam), web(access)));
        deny(() -> service.exchange(exam, entry.credential(), UUID.randomUUID(), GuestCredential.generate(ACCESS)));
    }

    @Test void startDoesNotConferAttemptOrResultAccessAndLinkRevocationOnlyStopsAdmission() {
        var entry = issue(exam, EntryMode.EXAM_SHARED);
        var access = GuestCredential.generate(ACCESS);
        var grant = service.exchange(exam, entry.credential(), UUID.randomUUID(), access);
        var attempt = new Target(exam, Scope.EXECUTE, UUID.randomUUID());
        var result = new Target(exam, Scope.RESULT, UUID.randomUUID());
        var execute = GuestCredential.generate(ACCESS);
        var readResult = GuestCredential.generate(ACCESS);
        deny(() -> service.issueAccess(grant.id(), grant.subject(), attempt, INITIAL.plusSeconds(60), execute));
        service.withAccess(Target.start(exam), web(access), resolved -> {
            sql.update("INSERT INTO caller_effect VALUES (UUID_TO_BIN(?))", attempt.id().toString());
            return service.issueAccess(resolved.id(), resolved.subject(), attempt, INITIAL.plusSeconds(60), execute);
        });
        deny(() -> service.issueAccess(grant.id(), new Subject(UUID.randomUUID()), result, INITIAL.plusSeconds(3600), readResult));
        service.revokeEntry(exam, entry.entry().id());
        deny(() -> service.resolve(Target.start(exam), web(access)));
        assertThat(service.resolve(attempt, web(execute)).subject()).isEqualTo(grant.subject());
        deny(() -> service.resolve(result, web(execute)));
        service.issueAccess(grant.id(), grant.subject(), result, INITIAL.plusSeconds(3600), readResult);
        service.revokeAccess(attempt, service.resolve(attempt, web(execute)).id());
        deny(() -> service.resolve(attempt, web(execute)));
        assertThat(service.resolve(result, web(readResult)).subject()).isEqualTo(grant.subject());
        assertThat(count("caller_effect")).isEqualTo(1);
    }

    @Test void rotationKeepsScopeAndExpiryAndWithdrawalOfAnOriginalIdClosesItsSuccessor() {
        var entry = issue(exam, EntryMode.EXAM_PERSONAL);
        var access = GuestCredential.generate(ACCESS);
        var exchange = UUID.randomUUID();
        var first = service.exchange(exam, entry.credential(), exchange, access);
        var replacement = GuestCredential.generate(ACCESS);
        var rotated = service.rotate(first.target(), web(access), replacement);
        assertThat(rotated.id()).isNotEqualTo(first.id());
        assertThat(rotated.subject()).isEqualTo(first.subject());
        assertThat(rotated.expiresAt()).isEqualTo(first.expiresAt());
        deny(() -> service.resolve(first.target(), web(access)));
        assertThat(newService().rotate(first.target(), web(access), replacement)).isEqualTo(rotated);
        assertThat(service.exchange(exam, entry.credential(), exchange, access)).isEqualTo(first);
        deny(() -> service.rotate(first.target(), web(access), GuestCredential.generate(ACCESS)));
        assertThat(service.resolve(first.target(), web(replacement))).isEqualTo(rotated);
        service.revokeAccess(first.target(), first.id());
        service.revokeAccess(first.target(), rotated.id());
        deny(() -> service.resolve(first.target(), web(replacement)));
        deny(() -> service.rotate(first.target(), web(access), replacement));
    }

    @Test void checksInvitationAndPracticeLimitsAtServerClockBoundaries() {
        var prepared = GuestCredential.generate(ENTRY);
        var thirty = INITIAL.plus(Duration.ofDays(30));
        deny(() -> service.issueEntry(exam, EntryMode.EXAM_PERSONAL, thirty.plusSeconds(1), thirty.plusSeconds(1), prepared));
        deny(() -> service.issueEntry(exam, EntryMode.EXAM_PERSONAL, thirty, thirty.minusSeconds(1), prepared));
        assertThat(service.issueEntry(exam, EntryMode.EXAM_PERSONAL, thirty, thirty, prepared).expiresAt()).isEqualTo(thirty);

        var practice = new Resource(Family.PRACTICE, UUID.randomUUID(), UUID.randomUUID());
        var link = issue(practice, EntryMode.PRACTICE_SHARED);
        var access = GuestCredential.generate(ACCESS);
        var start = service.exchange(practice, link.credential(), UUID.randomUUID(), access);
        service.withAccess(start.target(), web(access), grant -> grant);
        var target = new Target(practice, Scope.EXECUTE, UUID.randomUUID());
        var candidate = GuestCredential.generate(ACCESS);
        var seven = INITIAL.plus(Duration.ofDays(7));
        deny(() -> service.issueAccess(start.id(), start.subject(), target, seven.plusSeconds(1), candidate));
        var issued = service.issueAccess(start.id(), start.subject(), target, seven, candidate);
        clock.set(seven.minusNanos(1000));
        assertThat(service.resolve(target, web(candidate))).isEqualTo(issued);
        clock.set(seven);
        deny(() -> service.resolve(target, web(candidate)));
    }

    @Test void rotationAndRolledBackUseCannotRenewThePracticeWindow() {
        var practice = new Resource(Family.PRACTICE, UUID.randomUUID(), UUID.randomUUID());
        var link = issue(practice, EntryMode.PRACTICE_SHARED);
        var original = GuestCredential.generate(ACCESS);
        var initial = service.exchange(practice, link.credential(), UUID.randomUUID(), original);
        var target = new Target(practice, Scope.EXECUTE, UUID.randomUUID());
        var execution = GuestCredential.generate(ACCESS);
        var originalCandidate = INITIAL.plusSeconds(1);
        clock.set(originalCandidate);
        assertThatThrownBy(() -> service.withAccess(initial.target(), web(original), accepted -> {
            sql.update("INSERT INTO caller_effect VALUES (UUID_TO_BIN(?))", target.id().toString());
            throw new IllegalStateException("rollback first use");
        })).hasMessage("rollback first use");
        assertThat(count("caller_effect")).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM guest_access_capabilities WHERE first_used_at IS NOT NULL",
                Integer.class)).isZero();

        var firstCommit = INITIAL.plusSeconds(2);
        clock.set(firstCommit);
        service.withAccess(initial.target(), web(original), accepted -> accepted);
        var sevenDayLimit = firstCommit.plus(Duration.ofDays(7));
        deny(() -> service.issueAccess(initial.id(), initial.subject(), target, sevenDayLimit.plusSeconds(1), execution));

        var rotated = GuestCredential.generate(ACCESS);
        clock.set(INITIAL.plusSeconds(60));
        service.rotate(initial.target(), web(original), rotated);
        service.withAccess(initial.target(), web(rotated), accepted -> accepted);
        var latest = GuestCredential.generate(ACCESS);
        clock.set(INITIAL.plusSeconds(120));
        var descendant = service.rotate(initial.target(), web(rotated), latest);
        service.withAccess(initial.target(), web(latest), accepted -> accepted);
        deny(() -> service.issueAccess(descendant.id(), descendant.subject(), target, sevenDayLimit.plusSeconds(1), execution));
        var result = service.issueAccess(descendant.id(), descendant.subject(), target, sevenDayLimit, execution);
        assertThat(result.expiresAt()).isEqualTo(sevenDayLimit);
        assertThat(service.issueAccess(initial.id(), initial.subject(), target, sevenDayLimit, execution)).isEqualTo(result);
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM guest_access_capabilities
                WHERE root_id=UUID_TO_BIN(?) AND first_used_at IS NOT NULL AND id<>root_id
                """, Integer.class, initial.id().toString())).isZero();
    }

    @Test void reusableLegacyLinkRecoversAfterRestartWithoutAnEntryBearerAndRechecksAuthority() {
        var practice = new Resource(Family.PRACTICE, UUID.randomUUID(), UUID.randomUUID());
        var id = legacyLink(practice, false);
        var expires = INITIAL.plusSeconds(600);
        deny(() -> service.issueLegacyEntry(exam, id, expires));
        var wrongQuiz = new Resource(Family.PRACTICE, UUID.randomUUID(), practice.publication());
        deny(() -> service.issueLegacyEntry(wrongQuiz, id, expires));
        var link = service.issueLegacyEntry(practice, id, expires);
        assertThat(link.mode()).isEqualTo(EntryMode.PRACTICE_SHARED);
        assertThat(link.legacyLinkId()).isEqualTo(id);
        var key = UUID.randomUUID();
        var access = GuestCredential.generate(ACCESS);
        var grant = service.exchangeLegacy(practice, id, key, access);

        var restarted = newService();
        assertThat(restarted.issueLegacyEntry(practice, id, expires)).isEqualTo(link);
        assertThatThrownBy(() -> restarted.issueLegacyEntry(practice, id, expires.plusSeconds(1))).hasMessage("CONFLICT");
        assertThat(restarted.exchangeLegacy(practice, id, key, access)).isEqualTo(grant);
        deny(() -> restarted.exchangeLegacy(practice, id, key, GuestCredential.generate(ACCESS)));
        deny(() -> restarted.exchangeLegacy(wrongQuiz, id, UUID.randomUUID(), GuestCredential.generate(ACCESS)));
        var next = GuestCredential.generate(ACCESS);
        var second = restarted.exchangeLegacy(practice, id, UUID.randomUUID(), next);
        assertThat(second.subject()).isNotEqualTo(grant.subject());
        assertThat(restarted.resolve(second.target(), web(next))).isEqualTo(second);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM guest_entry_capabilities WHERE fingerprint IS NULL",
                Integer.class)).isEqualTo(1);
        sql.update("UPDATE share_links SET revoked_at=UTC_TIMESTAMP() WHERE id=UUID_TO_BIN(?)", id.toString());
        deny(() -> restarted.resolve(grant.target(), web(access)));
        deny(() -> restarted.exchangeLegacy(practice, id, key, access));
        deny(() -> restarted.exchangeLegacy(practice, id, UUID.randomUUID(), GuestCredential.generate(ACCESS)));
        assertThat(count("share_links")).isEqualTo(1);
    }

    @Test void oneTimeLegacyLinkKeepsTheSameConsumptionAndReceiptAfterRestart() {
        var practice = new Resource(Family.PRACTICE, UUID.randomUUID(), UUID.randomUUID());
        var id = legacyLink(practice, true);
        var expires = INITIAL.plusSeconds(600);
        var link = service.issueLegacyEntry(practice, id, expires);
        assertThat(link.mode()).isEqualTo(EntryMode.PRACTICE_ONE_TIME);
        var candidate = GuestCredential.generate(ACCESS);
        var key = UUID.randomUUID();
        var first = service.exchangeLegacy(practice, id, key, candidate);
        var restarted = newService();
        assertThat(restarted.issueLegacyEntry(practice, id, expires)).isEqualTo(link);
        assertThat(restarted.exchangeLegacy(practice, id, key, candidate)).isEqualTo(first);
        deny(() -> restarted.exchangeLegacy(practice, id, UUID.randomUUID(), GuestCredential.generate(ACCESS)));
        assertThat(count("guest_access_capabilities")).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void parallelLegacyAdaptationAndExchangeCommitInTheirCallerTransactions(boolean mappingExists) throws Exception {
        var practice = new Resource(Family.PRACTICE, UUID.randomUUID(), UUID.randomUUID());
        var link = legacyLink(practice, false);
        var expires = INITIAL.plusSeconds(600);
        if (mappingExists) service.issueLegacyEntry(practice, link, expires);

        record Exchanges(Grant first, Future<Grant> second) { }
        var firstKey = UUID.randomUUID();
        var secondKey = UUID.randomUUID();
        var firstAccess = GuestCredential.generate(ACCESS);
        var secondAccess = GuestCredential.generate(ACCESS);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var result = tx.execute(status -> {
                var entry = service.issueLegacyEntry(practice, link, expires);
                var second = pool.submit(() -> tx.execute(peer -> {
                    assertThat(service.issueLegacyEntry(practice, link, expires)).isEqualTo(entry);
                    return service.exchangeLegacy(practice, link, secondKey, secondAccess);
                }));

                // The peer reaches a real entry row lock before the first transaction exchanges.
                checked(() -> awaitWaiter("guest_entry_capabilities", second));
                var first = service.exchangeLegacy(practice, link, firstKey, firstAccess);
                return new Exchanges(first, second);
            });
            var second = result.second().get(10, SECONDS);
            assertThat(second.entryId()).isEqualTo(result.first().entryId());
            assertThat(second.subject()).isNotEqualTo(result.first().subject());
            assertThat(service.exchangeLegacy(practice, link, firstKey, firstAccess)).isEqualTo(result.first());
            assertThat(service.exchangeLegacy(practice, link, secondKey, secondAccess)).isEqualTo(second);
            assertThat(count("guest_entry_capabilities")).isOne();
            assertThat(count("guest_access_capabilities")).isEqualTo(2);
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, SECONDS)).isTrue();
        }
    }

    private static UUID legacyLink(Resource practice, boolean oneTime) {
        var id = UUID.randomUUID();
        sql.update("INSERT INTO share_links VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), 'QUIZ_VIEW', ?, NULL, NULL)",
                id.toString(), practice.id().toString(), oneTime);
        return id;
    }

    @Test void failureAfterCredentialInsertRollsBackTheWholeExchangeAndCanBeRetried() {
        var entry = issue(exam, EntryMode.EXAM_PERSONAL);
        var next = GuestCredential.generate(ACCESS);
        var exchange = UUID.randomUUID();
        sql.execute("""
                CREATE TRIGGER reject_exchange BEFORE UPDATE ON guest_entry_capabilities FOR EACH ROW
                BEGIN
                  IF EXISTS (SELECT 1 FROM guest_access_capabilities WHERE entry_id=OLD.id) THEN
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'reached private fixture';
                  END IF;
                END
                """);
        assertThatThrownBy(() -> service.exchange(exam, entry.credential(), exchange, next))
                .isInstanceOf(GuestAccessException.class).hasMessage("UNAVAILABLE").hasNoCause();
        assertThat(count("guest_access_capabilities")).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM guest_entry_capabilities WHERE exchanged_at IS NOT NULL",
                Integer.class)).isZero();
        sql.execute("DROP TRIGGER reject_exchange");
        var retry = newService().exchange(exam, entry.credential(), exchange, next);
        assertThat(newService().exchange(exam, entry.credential(), exchange, next)).isEqualTo(retry);
    }

    @Test void collisionCannotConsumeAnIndependentInvitationAndUseRollbackLeavesNoEvidence() {
        var a = issue(exam, EntryMode.EXAM_PERSONAL);
        var b = issue(exam, EntryMode.EXAM_PERSONAL);
        var same = GuestCredential.generate(ACCESS);
        var first = service.exchange(exam, a.credential(), UUID.randomUUID(), same);
        var key = UUID.randomUUID();
        assertThatThrownBy(() -> service.exchange(exam, b.credential(), key, same))
                .isInstanceOf(GuestAccessException.class).hasMessage("CONFLICT").hasNoCause();
        assertThat(count("guest_access_capabilities")).isEqualTo(1);
        var different = GuestCredential.generate(ACCESS);
        assertThat(service.exchange(exam, b.credential(), key, different).subject()).isNotEqualTo(first.subject());
        assertThatThrownBy(() -> service.withAccess(first.target(), web(same), used -> {
            sql.update("INSERT INTO caller_effect VALUES (UUID_TO_BIN(?))", used.id().toString());
            throw new IllegalStateException("synthetic caller rollback");
        })).hasMessage("synthetic caller rollback");
        assertThat(count("caller_effect")).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM guest_access_capabilities WHERE first_used_at IS NOT NULL",
                Integer.class)).isZero();
        assertThat(service.resolve(first.target(), web(same))).isEqualTo(first);
    }

    @Test void twoExchangesOfOneInvitationSerializeWhileAnotherEntryCommits() throws Exception {
        var one = issue(exam, EntryMode.EXAM_PERSONAL);
        var other = issue(exam, EntryMode.EXAM_PERSONAL);
        var pool = Executors.newFixedThreadPool(2);
        var first = GuestCredential.generate(ACCESS);
        try {
            var waiting = tx.execute(status -> {
                var grant = service.exchange(exam, one.credential(), UUID.randomUUID(), first);
                var contender = pool.submit(() -> deny(() ->
                        service.exchange(exam, one.credential(), UUID.randomUUID(), GuestCredential.generate(ACCESS))));
                checked(() -> {
                    awaitWaiter("guest_entry_capabilities", contender);
                    var independent = pool.submit(() ->
                            service.exchange(exam, other.credential(), UUID.randomUUID(), GuestCredential.generate(ACCESS)));
                    assertThat(independent.get(10, SECONDS).subject()).isNotEqualTo(grant.subject());
                });
                return contender;
            });
            waiting.get(10, SECONDS);
            assertThat(count("guest_access_capabilities")).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void independentGuestsCanStartFromTheSameQrWhileTheFirstTransactionIsOpen() {
        var entry = issue(exam, EntryMode.EXAM_SHARED);
        var a = GuestCredential.generate(ACCESS);
        var b = GuestCredential.generate(ACCESS);
        var first = service.exchange(exam, entry.credential(), UUID.randomUUID(), a);
        var second = service.exchange(exam, entry.credential(), UUID.randomUUID(), b);
        var pool = Executors.newSingleThreadExecutor();
        try {
            tx.executeWithoutResult(status -> {
                service.withAccess(first.target(), web(a), GuestCapabilityMySqlIntegrationTest::recordStart);
                var other = pool.submit(() ->
                        service.withAccess(second.target(), web(b), GuestCapabilityMySqlIntegrationTest::recordStart));
                checked(() -> assertThat(other.get(10, SECONDS)).isEqualTo(1));
                // The worker returned after committing while the first guest still holds the shared entry lock.
                assertThat(count("caller_effect")).isEqualTo(2);
            });
            assertThat(count("caller_effect")).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
    }

    private static int recordStart(Grant grant) {
        return sql.update("INSERT INTO caller_effect VALUES (UUID_TO_BIN(?))", grant.id().toString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void authorizationAndRevocationSerializeThroughActualCallerCommit(boolean useFirst) throws Exception {
        var entry = issue(exam, EntryMode.EXAM_SHARED);
        var access = GuestCredential.generate(ACCESS);
        var grant = service.exchange(exam, entry.credential(), UUID.randomUUID(), access);
        var pool = Executors.newSingleThreadExecutor();
        Runnable protectedWork = () -> service.withAccess(grant.target(), web(access), authorized ->
                sql.update("INSERT INTO caller_effect VALUES (UUID_TO_BIN(?))", authorized.id().toString()));
        Runnable revoke = () -> service.revokeEntry(exam, entry.entry().id());
        try {
            var waiting = tx.execute(status -> {
                if (useFirst) protectedWork.run(); else revoke.run();
                var contender = pool.submit(useFirst ? revoke : () -> deny(protectedWork));
                checked(() -> awaitWaiter("guest_entry_capabilities", contender));
                return contender;
            });
            waiting.get(10, SECONDS);
            assertThat(count("caller_effect")).isEqualTo(useFirst ? 1 : 0);
            deny(() -> service.resolve(grant.target(), web(access)));
        } finally {
            pool.shutdownNow();
        }
    }

    private GuestCapabilityService newService() {
        var repo = transactional(new JdbcGuestCapabilityRepository(sql), GuestCapabilityRepository.class);
        var legacy = transactional(new JdbcLegacyGuestPracticeLink(sql, clock), LegacyGuestPracticeLink.class);
        return new GuestCapabilityServiceImpl(repo, legacy, clock, manager, metrics);
    }

    private GuestAttemptSubjectService guestSubjects(GuestCapabilityService capabilities) {
        return new GuestAttemptSubjectServiceImpl(capabilities, subjectRepository(), manager, metrics);
    }

    private AttemptSubjectServiceImpl attemptSubjects() {
        return new AttemptSubjectServiceImpl(subjectRepository(), manager, metrics);
    }

    private ParticipantSubjectResolver participantSubjects() {
        return participantSubjects(service, attemptSubjects());
    }

    private ParticipantSubjectResolver participantSubjects(GuestCapabilityService capabilities, AttemptSubjectService subjects) {
        return new ParticipantSubjectResolverImpl(capabilities, subjects,
                mock(AuthenticatedSubjectResolver.class, invocation -> {
                    throw new AssertionError("Guest evidence must not use authenticated resolution");
                }), manager, metrics);
    }

    private AttemptSubjectRepository subjectRepository() {
        var repository = new JdbcAttemptSubjectRepository(new NamedParameterJdbcTemplate(sql));
        return transactional(repository, AttemptSubjectRepository.class);
    }

    private static Instant firstUse(Grant grant) {
        return sql.queryForObject("""
                SELECT first_used_at FROM guest_access_capabilities WHERE id=UUID_TO_BIN(?)
                """, (row, index) -> {
                    var time = row.getObject("first_used_at", LocalDateTime.class);
                    return time == null ? null : time.toInstant(ZoneOffset.UTC);
                }, grant.id().toString());
    }

    private static void rejectSubject(AttemptSubjectException.Reason reason, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AttemptSubjectException.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason)).hasNoCause();
    }

    private static void rejectInvalidIdentityShape(Runnable action) {
        assertThatExceptionOfType(DataAccessException.class).isThrownBy(action::run).satisfies(failure ->
                assertThat(failure.getMostSpecificCause()).isInstanceOfSatisfying(SQLException.class,
                        sqlFailure -> assertThat(sqlFailure.getErrorCode()).isEqualTo(3819)));
    }

    private static <T> T transactional(Object target, Class<T> contract) {
        var proxy = new ProxyFactory(target);
        proxy.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
        return contract.cast(proxy.getProxy());
    }

    private record IssuedEntry(Entry entry, GuestCredential credential) { }

    private IssuedEntry issue(Resource resource, EntryMode mode) {
        var credential = GuestCredential.generate(ENTRY);
        var expiry = INITIAL.plus(Duration.ofHours(1));
        return new IssuedEntry(service.issueEntry(resource, mode, expiry, expiry, credential), credential);
    }

    private static GuestCredentialTransport web(GuestCredential access) {
        return () -> new Presentation(access.valueForTransport(), null, false);
    }

    private static void deny(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOf(GuestAccessException.class).hasMessage("DENIED").hasNoCause();
    }

    private static void denyParticipant(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ParticipantResolutionException.class,
                failure -> assertThat(failure.reason()).isEqualTo(ParticipantResolutionException.Reason.DENIED))
                .hasMessage("Participant unavailable").hasNoCause();
    }

    private static void rejectTransaction(AttemptTransactionException.Reason reason, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AttemptTransactionException.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason)).hasNoCause();
    }

    private static int count(String table) {
        return sql.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private static void awaitWaiter(String table, Future<?> waiter) throws Exception {
        var deadline = System.nanoTime() + SECONDS.toNanos(10);
        do {
            if (waiter.isDone()) {
                waiter.get();
                fail("Expected the second transaction to reach a MySQL row lock");
            }
            var waiting = admin.queryForObject("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    WHERE l.OBJECT_SCHEMA=? AND l.OBJECT_NAME=?
                    """, Integer.class, schema, table);
            if (waiting != null && waiting > 0) return;
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        fail("Expected MySQL row-lock wait");
    }

    private static void checked(Checked action) {
        try {
            action.run();
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    @FunctionalInterface
    private interface Checked { void run() throws Exception; }

    private static final class TestClock extends Clock {
        private volatile Instant current = INITIAL;
        void set(Instant instant) { current = instant; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(current, zone); }
        @Override public Instant instant() { return current; }
    }
}
