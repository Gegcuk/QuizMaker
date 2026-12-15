package uk.gegc.quizmaker.features.billing.integration;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import org.flywaydb.core.Flyway;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.billing.api.dto.TransactionPageResponse;
import uk.gegc.quizmaker.features.billing.application.*;
import uk.gegc.quizmaker.features.billing.application.TranscriptionBillingService.*;
import uk.gegc.quizmaker.features.billing.application.TranscriptionOutcomeAuthority.Fact;
import uk.gegc.quizmaker.features.billing.application.TranscriptionOutcomeAuthority.Outcome;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Confirmation;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteService.Confirm;
import uk.gegc.quizmaker.features.billing.application.impl.TranscriptionBillingServiceImpl;
import uk.gegc.quizmaker.features.billing.domain.repository.TranscriptionBillingRepository;
import uk.gegc.quizmaker.features.billing.domain.repository.TranscriptionBillingRepository.Hold;
import uk.gegc.quizmaker.features.billing.infra.repository.TokenTransactionRepository;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;
import uk.gegc.quizmaker.shared.exception.ForbiddenException;
import uk.gegc.quizmaker.shared.exception.UnauthorizedException;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.doReturn;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.generate_statistics=true", "logging.level.org.hibernate.stat=WARN",
        "stripe.price-small=", "stripe.price-medium=", "stripe.price-large="})
@Tag("db-serial")
@ActiveProfiles("test")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(TranscriptionBillingMySqlIntegrationTest.Config.class)
@TestExecutionListeners(listeners = TranscriptionBillingMySqlIntegrationTest.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class TranscriptionBillingMySqlIntegrationTest {
    private static final String CATALOG = "transcription_billing_" + UUID.randomUUID().toString().replace("-", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
    private static final String ADMIN = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
    private static final String PASSWORD = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
    private static final Instant START = Instant.parse("2026-12-14T14:00:00.123456789Z");
    private static final Instant EXPIRY = START.plusSeconds(86400);
    private static final String HISTORY = "/api/v1/billing/transactions";

    @Autowired JdbcTemplate sql;
    @Autowired PlatformTransactionManager manager;
    @Autowired UserDetailsService identities;
    @Autowired TranscriptionBillingService billing;
    @Autowired TranscriptionBillingRepository reservations;
    @Autowired BillingService legacy;
    @Autowired InternalBillingService credits;
    @Autowired BillingProperties properties;
    @Autowired ReconciliationService reconciliation;
    @Autowired TokenTransactionRepository ledger;
    @Autowired Stage stage;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired EntityManagerFactory emf;
    @Autowired ApplicationContext context;
    @MockitoSpyBean(name = "clock") Clock clock;
    private Account anna;
    private Offer lecture;
    private TransactionTemplate tx;

    private static String server() {
        String port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        if (!port.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid test MySQL port");
        return "jdbc:mysql://127.0.0.1:" + port + "/";
    }

    private static JdbcTemplate observer() {
        return new JdbcTemplate(new DriverManagerDataSource(server() + CATALOG + OPTIONS, ADMIN, PASSWORD));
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
            new JdbcTemplate(new DriverManagerDataSource(server() + OPTIONS, ADMIN, PASSWORD))
                    .execute("DROP DATABASE IF EXISTS " + CATALOG);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Config {
        @Bean Stage stage(JdbcTemplate sql) { return new Stage(sql); }
    }

    record Account(UUID id, String name) { }
    record Offer(Account owner, TranscriptionQuote quote, Confirm command) { }

    /** Only the future recording workflow is simulated. Its receipt participates in the real transaction. */
    static final class Stage implements TranscriptionQuoteAuthority, TranscriptionOutcomeAuthority {
        private final JdbcTemplate sql;
        private final Map<UUID, Offer> offers = new ConcurrentHashMap<>();
        private final Map<UUID, Fact> outcomes = new ConcurrentHashMap<>();
        private boolean visible = true;

        Stage(JdbcTemplate sql) {
            this.sql = sql;
            sql.execute("""
                    CREATE TABLE fixture_stages(offer CHAR(36) PRIMARY KEY, owner_id CHAR(36) NOT NULL,
                    command_id CHAR(36), reservation CHAR(36) UNIQUE, confirmed_at VARCHAR(40),
                    UNIQUE(owner_id, command_id))
                    """);
            sql.execute("""
                    CREATE TABLE fixture_commands(owner_id CHAR(36) NOT NULL, command_id CHAR(36) NOT NULL,
                    offer CHAR(36) NOT NULL, PRIMARY KEY(owner_id, command_id))
                    """);
        }

        @Override public Optional<State> forQuote(UUID recordingId) {
            throw new AssertionError("Confirmation must never request a fresh price");
        }

        @Override public Optional<State> forConfirmation(Confirm command) {
            Offer stored = offers.get(command.offerId());
            if (!visible || stored == null || !stored.owner.name.equals(
                    SecurityContextHolder.getContext().getAuthentication().getName())) return Optional.empty();
            String owner = stored.owner.id.toString();
            String key = command.commandId().toString();
            // Claim the exact key in the stage transaction. A duplicate waits without replacing the winner.
            sql.update("""
                    INSERT INTO fixture_commands(owner_id, command_id, offer) VALUES (?, ?, ?)
                    ON DUPLICATE KEY UPDATE offer=offer
                    """, owner, key, command.offerId().toString());
            // A locking read sees the winning receipt even when this caller already has an older snapshot.
            return sql.query("""
                    SELECT s.offer, s.command_id, s.confirmed_at
                    FROM fixture_commands c JOIN fixture_stages s ON s.offer=c.offer AND s.owner_id=c.owner_id
                    WHERE c.owner_id=? AND c.command_id=? FOR UPDATE
                    """, (rs, n) -> {
                var original = offers.get(UUID.fromString(rs.getString(1)));
                var committed = rs.getString(2) == null ? null : new Confirmation(
                        UUID.fromString(rs.getString(2)), original.quote, Instant.parse(rs.getString(3)));
                return new State(stored.owner.id, stored.quote.source(), stored.quote, committed);
            }, owner, key).stream().findFirst();
        }

        @Override public Fact read(UUID reservationId) {
            Fact fact = outcomes.get(reservationId);
            if (fact == null) throw new IllegalStateException("private-stage-location");
            return fact;
        }

        void publish(Receipt receipt, Outcome outcome) {
            outcomes.put(receipt.reservationId(), new Fact(receipt.confirmation(), outcome, 7,
                    outcome == Outcome.DELIVERED ? UUID.randomUUID() : null));
        }
    }

    @BeforeEach void prepare() {
        tx = new TransactionTemplate(manager);
        stage.visible = true;
        properties.getTranscription().setTokensPerMinute("10");
        time(START.plusSeconds(900));
        anna = account(500);
        lecture = offer(anna, UUID.randomUUID(), UUID.randomUUID());
        login(anna);
    }

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    private void time(Instant now) { doReturn(now).when(clock).instant(); }

    private Account account(long initial) {
        UUID id = UUID.randomUUID();
        String name = "author" + id.toString().substring(0, 12);
        sql.update("""
                INSERT INTO users(user_id, username, email, password, is_active, email_verified)
                VALUES(UUID_TO_BIN(?), ?, ?, UUID(), TRUE, TRUE)
                """, id.toString(), name, name + "@example.test");
        assertThat(sql.update("""
                INSERT INTO user_roles(user_id,role_id) SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name='ROLE_USER'
                """, id.toString())).isOne();
        topUp(id, initial);
        return new Account(id, name);
    }

    private void topUp(UUID owner, long amount) {
        credits.creditPurchase(owner, amount, UUID.randomUUID().toString(), "offline-fixture", null);
    }

    private void login(Account account) {
        var principal = identities.loadUserByUsername(account.name);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    private Offer offer(Account account, UUID recording, UUID command) {
        var source = new TranscriptionQuote.Source(account.id, recording, UUID.randomUUID(), 1,
                new AudioDuration(87_360_000, 48_000), START, EXPIRY);
        return offer(account, source, command);
    }

    private Offer offer(Account account, TranscriptionQuote.Source source, UUID command) {
        var quote = TranscriptionQuote.issue(source, START.plusSeconds(900), 10);
        var offer = new Offer(account, quote, new Confirm(source.recordingId(), quote.offerId(), command));
        stage.offers.put(quote.offerId(), offer);
        sql.update("INSERT INTO fixture_stages(offer, owner_id) VALUES (?, ?)",
                quote.offerId().toString(), account.id.toString());
        return offer;
    }

    private Receipt confirm(Offer offer) {
        return tx.execute(status -> {
            var receipt = billing.reserve(offer.command);
            if (!receipt.replay()) {
                assertThat(sql.update("""
                        UPDATE fixture_stages SET command_id=?,reservation=?,confirmed_at=?
                        WHERE offer=? AND command_id IS NULL
                        """, offer.command.commandId().toString(), receipt.reservationId().toString(),
                        receipt.confirmation().confirmedAt().toString(), offer.quote.offerId().toString())).isOne();
            }
            return receipt;
        });
    }

    private void funds(Account owner, long available, long reserved, String... entries) {
        var fresh = observer();
        var id = owner.id.toString();
        assertThat(fresh.queryForObject("""
                SELECT COUNT(*) FROM balances WHERE user_id=UUID_TO_BIN(?) AND available_tokens=? AND reserved_tokens=?
                """, Integer.class, id, available, reserved)).isOne();
        assertThat(fresh.queryForList("""
                SELECT type FROM token_transactions WHERE user_id=UUID_TO_BIN(?) AND source='TRANSCRIPTION'
                """, String.class, id)).containsExactlyInAnyOrder(entries);
        assertThat(fresh.queryForObject("SELECT COUNT(*) FROM transcription_reservations WHERE user_id=UUID_TO_BIN(?)",
                Integer.class, id)).isEqualTo((int) java.util.Arrays.stream(entries).filter("RESERVE"::equals).count());
    }

    @Test void insufficientFundsThenTopUpAndDeliveryFreezeTheChargeAndPreserveCurrentAccessChecks() {
        var teacher = account(100);
        var offer = offer(teacher, UUID.randomUUID(), UUID.randomUUID());
        assertThatThrownBy(() -> confirm(offer)).hasMessage("DENIED");
        funds(teacher, 100, 0);
        login(teacher);
        assertThatThrownBy(() -> confirm(offer)).isInstanceOf(Rejected.class).hasMessage("INSUFFICIENT_FUNDS");
        funds(teacher, 100, 0);
        topUp(teacher.id, 400);
        Receipt first = confirm(offer);
        assertThat(first.confirmation().quote()).isEqualTo(offer.quote);
        assertThat(first.replay()).isFalse();
        funds(teacher, 196, 304, "RESERVE");
        properties.getTranscription().setTokensPerMinute("99");
        time(EXPIRY.plusSeconds(1));
        stage.publish(first, Outcome.PENDING);
        assertThat(billing.reconcile(first.reservationId()).state()).isEqualTo(State.PENDING);
        stage.publish(first, Outcome.UNKNOWN);
        assertThat(billing.reconcile(first.reservationId()).state()).isEqualTo(State.UNKNOWN);
        legacy.expireReservations();
        funds(teacher, 196, 304, "RESERVE");
        stage.publish(first, Outcome.DELIVERED);
        assertThat(billing.reconcile(first.reservationId())).isEqualTo(new Resolution(State.SETTLED, 304, false));
        assertThat(confirm(offer)).isEqualTo(new Receipt(first.reservationId(), first.confirmation(), true));
        assertThat(billing.reconcile(first.reservationId())).isEqualTo(new Resolution(State.SETTLED, 304, true));
        funds(teacher, 196, 0, "RESERVE", "COMMIT");
        assertThat(reconciliation.reconcileUser(teacher.id).hasDrift()).isFalse();
        assertThat(ledger.findByUserId(teacher.id)).filteredOn(t -> t.getType().name().equals("COMMIT"))
                .singleElement().satisfies(t -> assertThat(t.getAmountTokens()).isEqualTo(304));
        login(anna);
        assertThatThrownBy(() -> confirm(offer)).hasMessage("DENIED");
        login(teacher);
        stage.visible = false;
        assertThatThrownBy(() -> confirm(offer)).hasMessage("DENIED");
        stage.visible = true;
        assertThat(sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", teacher.id.toString())).isOne();
        assertThatThrownBy(() -> confirm(offer)).isInstanceOf(ForbiddenException.class);
        funds(teacher, 196, 0, "RESERVE", "COMMIT");
    }

    @Test void missingAuthenticationAndMissingOuterTransactionCannotCreateAHold() {
        assertThatThrownBy(() -> billing.reserve(lecture.command)).isInstanceOf(IllegalTransactionStateException.class);
        clear();
        assertThatThrownBy(() -> confirm(lecture)).isInstanceOf(UnauthorizedException.class);
        funds(anna, 500, 0);
    }

    @ParameterizedTest @ValueSource(longs = {-1, 0, 1})
    void originalDeadlineIsExclusive(long nanos) {
        time(EXPIRY.plusNanos(nanos));
        if (nanos < 0) {
            assertThat(confirm(lecture).replay()).isFalse();
            funds(anna, 196, 304, "RESERVE");
        } else {
            assertThatThrownBy(() -> confirm(lecture)).hasMessage("EXPIRED");
            funds(anna, 500, 0);
        }
    }

    @ParameterizedTest @EnumSource(value = Outcome.class, names = {"DELIVERED", "CANCELLED", "DEFINITIVE_FAILURE"})
    void duplicateConfirmationsAndWorkersSerializeWhileAnotherOwnerCommits(Outcome outcome) throws Exception {
        var teacher = account(100);
        var selected = offer(teacher, UUID.randomUUID(), UUID.randomUUID());
        login(teacher);
        assertThatThrownBy(() -> confirm(selected)).hasMessage("INSUFFICIENT_FUNDS");
        funds(teacher, 100, 0);
        topUp(teacher.id, 400);
        var boris = account(500);
        var peer = offer(boris, UUID.randomUUID(), selected.command.commandId());
        var pool = Executors.newFixedThreadPool(2);
        var first = new AtomicReference<Receipt>();
        var independent = new AtomicReference<Receipt>();
        try {
            var second = tx.execute(status -> {
                first.set(confirm(selected));
                var contender = pool.submit(() -> asAuthor(selected));
                awaitLock("fixture_commands");
                independent.set(await(pool.submit(() -> asAuthor(peer))));
                assertThat(independent.get().replay()).isFalse();
                funds(boris, 196, 304, "RESERVE");
                funds(teacher, 500, 0);
                assertThat(contender.isDone()).isFalse();
                return contender;
            });
            var paid = first.get();
            assertThat(await(second)).isEqualTo(new Receipt(paid.reservationId(), paid.confirmation(), true));
            funds(teacher, 196, 304, "RESERVE");
            properties.getTranscription().setTokensPerMinute("99");
            stage.publish(paid, Outcome.UNKNOWN);
            assertThat(billing.reconcile(paid.reservationId()).state()).isEqualTo(State.UNKNOWN);
            stage.publish(paid, outcome);
            stage.publish(independent.get(), Outcome.DELIVERED);
            boolean delivered = outcome == Outcome.DELIVERED;
            var expected = delivered ? State.SETTLED : State.RELEASED;
            var replay = tx.execute(status -> {
                var result = billing.reconcile(paid.reservationId());
                assertThat(result).isEqualTo(new Resolution(expected, delivered ? 304 : 0, false));
                var duplicate = pool.submit(() -> billing.reconcile(paid.reservationId()));
                awaitLock("balances");
                assertThat(await(pool.submit(() -> billing.reconcile(independent.get().reservationId()))).state())
                        .isEqualTo(State.SETTLED);
                funds(boris, 196, 0, "RESERVE", "COMMIT");
                funds(teacher, 196, 304, "RESERVE");
                return duplicate;
            });
            assertThat(await(replay)).isEqualTo(new Resolution(expected, delivered ? 304 : 0, true));
            // A late signal only wakes the worker. The authority still reports the original winner.
            var restarted = context.getAutowireCapableBeanFactory().createBean(TranscriptionBillingServiceImpl.class);
            assertThat(restarted.reconcile(paid.reservationId())).isEqualTo(await(replay));
            funds(teacher, delivered ? 196 : 500, 0, "RESERVE", delivered ? "COMMIT" : "RELEASE");
            assertThat(reconciliation.reconcileUser(teacher.id).hasDrift()).isFalse();
            assertThat(observer().queryForObject(
                    "SELECT outcome FROM transcription_reservations WHERE reservation_id=UUID_TO_BIN(?)",
                    String.class, paid.reservationId().toString())).isEqualTo(outcome.name());
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    private Receipt asAuthor(Offer offer) {
        try {
            login(offer.owner);
            return confirm(offer);
        } finally {
            clear();
        }
    }

    private static <T> T await(Future<T> future) {
        try {
            return future.get(15, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError(e);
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
        fail("Competing transaction did not reach the lock on " + table);
    }

    @Test void twoDifferentRecordingsCannotSpendTheSameAvailableTokens() throws Exception {
        var competing = offer(anna, UUID.randomUUID(), UUID.randomUUID());
        var pool = Executors.newSingleThreadExecutor();
        try {
            var pending = tx.execute(status -> {
                assertThat(confirm(lecture).replay()).isFalse();
                var attempt = pool.submit(() -> asAuthor(competing));
                awaitLock("balances");
                funds(anna, 500, 0);
                return attempt;
            });
            assertThatThrownBy(() -> pending.get(15, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(Rejected.class).hasRootCauseMessage("INSUFFICIENT_FUNDS");
            funds(anna, 196, 304, "RESERVE");
            topUp(anna.id, 108);
            assertThat(confirm(competing).replay()).isFalse();
            funds(anna, 0, 608, "RESERVE", "RESERVE");
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void waitingForTheBalanceCannotExtendConsent() throws Exception {
        var pool = Executors.newSingleThreadExecutor();
        try {
            var pending = tx.execute(status -> {
                sql.queryForObject("SELECT version FROM balances WHERE user_id=UUID_TO_BIN(?) FOR UPDATE",
                        Long.class, anna.id.toString());
                var attempt = pool.submit(() -> asAuthor(lecture));
                awaitLock("balances");
                time(EXPIRY);
                return attempt;
            });
            assertThatThrownBy(() -> pending.get(15, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(TranscriptionQuoteService.Rejected.class).hasRootCauseMessage("EXPIRED");
            funds(anna, 500, 0);
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest
    @CsvSource({
            "READ_COMMITTED, 500, true", "REPEATABLE_READ, 500, true",
            "READ_COMMITTED, 608, true", "REPEATABLE_READ, 608, true",
            "READ_COMMITTED, 500, false", "REPEATABLE_READ, 500, false"
    })
    void sameCommandForDifferentOffersWaitsForTheFirstDecisionBeforeCheckingFunds(
            Isolation isolation, long initial, boolean commitFirst) throws Exception {
        if (initial > 500) topUp(anna.id, initial - 500);
        var other = offer(anna, UUID.randomUUID(), lecture.command.commandId());
        raceConfirmations(other, isolation, initial, commitFirst, "fixture_commands");
    }

    @Test void differentCommandsForOneOfferStillSerializeOnTheStage() throws Exception {
        var changed = new Confirm(lecture.command.recordingId(), lecture.command.offerId(), UUID.randomUUID());
        raceConfirmations(new Offer(anna, lecture.quote, changed), Isolation.REPEATABLE_READ, 500, true, "fixture_stages");
    }

    private void raceConfirmations(Offer other, Isolation isolation, long initial, boolean commitFirst,
                                   String lockTable) throws Exception {
        tx.setIsolationLevel(isolation.value());
        record Race(Receipt first, Future<Receipt> second) { }
        var pool = Executors.newSingleThreadExecutor();
        try {
            var race = tx.execute(status -> {
                var first = confirm(lecture);
                assertThat(first.replay()).isFalse();
                var second = pool.submit(() -> tx.execute(inner -> {
                    assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class))
                            .isEqualTo(isolation.name().replace('_', '-'));
                    return asAuthor(other);
                }));
                awaitLock(lockTable);
                funds(anna, initial, 0);
                if (!commitFirst) status.setRollbackOnly();
                return new Race(first, second);
            });

            Receipt winner;
            if (commitFirst) {
                var rejected = Assertions.assertThrows(ExecutionException.class,
                        () -> race.second().get(15, TimeUnit.SECONDS));
                assertThat(rejected.getCause()).isInstanceOfSatisfying(TranscriptionQuoteService.Rejected.class,
                        error -> assertThat(error.reason()).isEqualTo(TranscriptionQuoteService.Failure.CONFLICT));
                winner = race.first();
                assertQuoteConflict(other);
            } else {
                winner = await(race.second());
                assertThat(winner.replay()).isFalse();
                assertThat(winner.reservationId()).isNotEqualTo(race.first().reservationId());
                assertQuoteConflict(lecture);
            }
            var selected = commitFirst ? lecture : other;
            assertThat(winner.confirmation().quote()).isEqualTo(selected.quote);
            assertThat(confirm(selected)).isEqualTo(new Receipt(winner.reservationId(), winner.confirmation(), true));
            assertThat(observer().queryForObject("""
                    SELECT reservation FROM fixture_stages WHERE owner_id=? AND command_id=?
                    """, String.class, anna.id.toString(), lecture.command.commandId().toString()))
                    .isEqualTo(winner.reservationId().toString());
            funds(anna, initial - 304, 304, "RESERVE");
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void oldRepeatableReadSnapshotCannotHideACommittedCommandForAnotherOffer() {
        var other = offer(anna, UUID.randomUUID(), lecture.command.commandId());
        var writer = new TransactionTemplate(manager);
        writer.setPropagationBehaviorName("PROPAGATION_REQUIRES_NEW");
        tx.setIsolationLevel(Isolation.REPEATABLE_READ.value());
        tx.executeWithoutResult(status -> {
            String query = "SELECT command_id FROM fixture_stages WHERE offer=?";
            String offerId = lecture.quote.offerId().toString();
            assertThat(sql.queryForObject(query, String.class, offerId)).isNull();
            writer.executeWithoutResult(inner -> assertThat(confirm(lecture).replay()).isFalse());
            funds(anna, 196, 304, "RESERVE");
            assertThat(sql.queryForObject(query, String.class, offerId)).isNull();
            assertQuoteConflict(other);
            status.setRollbackOnly();
        });
        assertQuoteConflict(other);
        assertThat(confirm(lecture).replay()).isTrue();
        funds(anna, 196, 304, "RESERVE");
    }

    @Test void aCommandReusedForAnotherRecordingConflictsBeforeAndAfterTopUpForTheSameOwnerOnly() {
        var first = confirm(lecture);
        var conflict = offer(anna, UUID.randomUUID(), lecture.command.commandId());
        funds(anna, 196, 304, "RESERVE");
        assertQuoteConflict(conflict);
        funds(anna, 196, 304, "RESERVE");
        topUp(anna.id, 108);
        funds(anna, 304, 304, "RESERVE");
        assertQuoteConflict(conflict);
        assertThat(confirm(lecture)).isEqualTo(new Receipt(first.reservationId(), first.confirmation(), true));
        funds(anna, 304, 304, "RESERVE");

        var boris = account(500);
        login(boris);
        assertThat(confirm(offer(boris, UUID.randomUUID(), lecture.command.commandId())).replay()).isFalse();
        funds(boris, 196, 304, "RESERVE");
    }

    private void assertQuoteConflict(Offer offer) {
        assertThatExceptionOfType(TranscriptionQuoteService.Rejected.class)
                .isThrownBy(() -> confirm(offer))
                .extracting(TranscriptionQuoteService.Rejected::reason)
                .isEqualTo(TranscriptionQuoteService.Failure.CONFLICT);
    }

    @Test void reservationStorageIndependentlyRejectsDuplicateOwnerCommandAndOwnerOffer() {
        var first = confirm(lecture);
        var saved = first.confirmation();
        var other = offer(anna, UUID.randomUUID(), saved.commandId());
        // Exercise each database constraint directly, independently of the stage's earlier conflict check.
        assertStorageConflict(new Confirmation(saved.commandId(), other.quote, saved.confirmedAt()));
        assertStorageConflict(new Confirmation(UUID.randomUUID(), saved.quote(), saved.confirmedAt()));
        assertThat(confirm(lecture)).isEqualTo(new Receipt(first.reservationId(), saved, true));
        funds(anna, 196, 304, "RESERVE");
    }

    private void assertStorageConflict(Confirmation confirmation) {
        var duplicate = new Hold(UUID.randomUUID(), confirmation, null);
        assertThatExceptionOfType(Rejected.class).isThrownBy(() -> tx.executeWithoutResult(status -> {
            reservations.lockFunds(anna.id).orElseThrow();
            reservations.create(duplicate);
        })).withNoCause().extracting(Rejected::reason).isEqualTo(Failure.CONFLICT);
    }

    @Test void aReusedCommandOrOldOutcomeCannotAffectANewlyConfirmedOperation() {
        var old = confirm(lecture);
        var changed = new Confirm(lecture.command.recordingId(), lecture.command.offerId(), UUID.randomUUID());
        assertQuoteConflict(new Offer(anna, lecture.quote, changed));
        stage.publish(old, Outcome.DEFINITIVE_FAILURE);
        assertThat(billing.reconcile(old.reservationId()).state()).isEqualTo(State.RELEASED);
        var conflict = offer(anna, UUID.randomUUID(), lecture.command.commandId());
        assertQuoteConflict(conflict);
        funds(anna, 500, 0, "RESERVE", "RELEASE");

        var replacement = offer(anna, lecture.quote.source(), UUID.randomUUID());
        var current = confirm(replacement);
        assertThat(current.reservationId()).isNotEqualTo(old.reservationId());
        assertThat(billing.reconcile(old.reservationId()).replay()).isTrue();
        stage.publish(old, Outcome.DELIVERED);
        assertThatThrownBy(() -> billing.reconcile(old.reservationId())).hasMessage("CONFLICT");
        stage.outcomes.put(current.reservationId(), stage.outcomes.get(old.reservationId()));
        assertThatThrownBy(() -> billing.reconcile(current.reservationId())).hasMessage("CONFLICT");
        funds(anna, 196, 304, "RESERVE", "RELEASE", "RESERVE");
        stage.publish(current, Outcome.DELIVERED);
        assertThat(billing.reconcile(current.reservationId()).committedTokens()).isEqualTo(304);
        funds(anna, 196, 0, "RESERVE", "RELEASE", "RESERVE", "COMMIT");
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void retryAfterLostAcknowledgementConvergesWhetherOrNotTheCallerCommitted(boolean committed) {
        var attempted = new AtomicReference<Receipt>();
        tx.executeWithoutResult(status -> {
            attempted.set(confirm(lecture));
            assertThat(countMovement(attempted.get(), "RESERVE")).isOne();
            if (!committed) status.setRollbackOnly();
        });
        if (committed) funds(anna, 196, 304, "RESERVE");
        else funds(anna, 500, 0);
        // Discard the first result and replay the original command and body in a fresh transaction.
        var recovered = confirm(lecture);
        assertThat(recovered.replay()).isEqualTo(committed);
        if (committed) assertThat(recovered.reservationId()).isEqualTo(attempted.get().reservationId());
        funds(anna, 196, 304, "RESERVE");

        stage.publish(recovered, Outcome.DELIVERED);
        tx.executeWithoutResult(status -> {
            billing.reconcile(recovered.reservationId());
            assertThat(countMovement(recovered, "COMMIT")).isOne();
            if (!committed) status.setRollbackOnly();
        });
        if (committed) funds(anna, 196, 0, "RESERVE", "COMMIT");
        else funds(anna, 196, 304, "RESERVE");
        assertThat(billing.reconcile(recovered.reservationId())).isEqualTo(new Resolution(State.SETTLED, 304, committed));
        funds(anna, 196, 0, "RESERVE", "COMMIT");
    }

    private int countMovement(Receipt receipt, String type) {
        return sql.queryForObject("SELECT COUNT(*) FROM token_transactions WHERE ref_id=? AND type=?",
                Integer.class, receipt.reservationId().toString(), type);
    }

    @ParameterizedTest @ValueSource(strings = {"RESERVE", "COMMIT", "RELEASE"})
    void aCaughtFailureAfterLedgerInsertionRollsBackTheWholeOperation(String movement) {
        var first = movement.equals("RESERVE") ? null : confirm(lecture);
        if (first != null) stage.publish(first, movement.equals("COMMIT") ? Outcome.DELIVERED : Outcome.CANCELLED);
        sql.execute("""
                CREATE TRIGGER fail_transcription AFTER INSERT ON token_transactions FOR EACH ROW
                BEGIN
                    IF NEW.source='TRANSCRIPTION' THEN
                        SET @reached_ledger_write = NEW.type;
                        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'synthetic-private-driver-data';
                    END IF;
                END
                """);
        var reached = new AtomicBoolean();
        try {
            assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                sql.execute("SET @reached_ledger_write = NULL");
                assertThatThrownBy(() -> {
                    if (first == null) billing.reserve(lecture.command);
                    else billing.reconcile(first.reservationId());
                }).isInstanceOf(DataAccessException.class).hasNoCause()
                        .hasMessageNotContaining("synthetic-private-driver-data");
                assertThat(sql.queryForObject("SELECT @reached_ledger_write", String.class)).isEqualTo(movement);
                reached.set(true);
                assertThat(status.isRollbackOnly()).isTrue();
            })).isInstanceOf(UnexpectedRollbackException.class);
            assertThat(reached).isTrue();
        } finally {
            sql.execute("DROP TRIGGER fail_transcription");
        }
        if (first == null) {
            funds(anna, 500, 0);
            assertThat(confirm(lecture).replay()).isFalse();
            funds(anna, 196, 304, "RESERVE");
        } else {
            funds(anna, 196, 304, "RESERVE");
            assertThat(billing.reconcile(first.reservationId()).replay()).isFalse();
            funds(anna, movement.equals("COMMIT") ? 196 : 500, 0, "RESERVE", movement);
        }
    }

    @Test void unavailableAuthorityCannotAuthorizeMovement() {
        var paid = confirm(lecture);
        assertThatThrownBy(() -> billing.reconcile(paid.reservationId())).isInstanceOf(Rejected.class)
                .hasMessage("UNAVAILABLE").hasNoCause();
        funds(anna, 196, 304, "RESERVE");
    }

    @ParameterizedTest
    @CsvSource({
            "UNKNOWN_VERSION, DELIVERED", "UNKNOWN_VERSION, CANCELLED",
            "TRAILING_JSON, DELIVERED", "TRAILING_JSON, CANCELLED",
            "DUPLICATE_VERSION, DELIVERED", "DUPLICATE_VERSION, CANCELLED",
            "DUPLICATE_COMMAND, DELIVERED", "DUPLICATE_COMMAND, CANCELLED"
    })
    void invalidEvidenceBlocksReplayAndMovementUntilTheOriginalIsRestored(String fault, Outcome outcome) {
        var first = confirm(lecture);
        stage.publish(first, outcome);
        var id = first.reservationId();
        byte[] original = observer().queryForObject("""
                SELECT confirmation_v1 FROM transcription_reservations WHERE reservation_id=UUID_TO_BIN(?)
                """, byte[].class, id.toString());
        String json = new String(original, StandardCharsets.UTF_8);
        // Keep the valid value last. Parsing into a JSON tree first would discard the duplicate.
        String damaged = switch (fault) {
            case "UNKNOWN_VERSION" -> json.replace("\"version\":1", "\"version\":99");
            case "TRAILING_JSON" -> json + "{}";
            case "DUPLICATE_VERSION" -> json.replace("\"version\":1", "\"version\":99,\"version\":1");
            case "DUPLICATE_COMMAND" -> json.replace("\"commandId\":",
                    "\"commandId\":\"" + UUID.randomUUID() + "\",\"commandId\":");
            default -> throw new AssertionError(fault);
        };
        assertThat(damaged.equals(json)).isFalse();
        replaceConfirmation(id, damaged.getBytes(StandardCharsets.UTF_8));
        Assertions.assertAll(
                () -> assertThatExceptionOfType(Rejected.class).isThrownBy(() -> confirm(lecture))
                        .withNoCause().extracting(Rejected::reason).isEqualTo(Failure.INVALID_EVIDENCE),
                () -> assertThatExceptionOfType(Rejected.class).isThrownBy(() -> billing.reconcile(id))
                        .withNoCause().extracting(Rejected::reason).isEqualTo(Failure.INVALID_EVIDENCE));
        funds(anna, 196, 304, "RESERVE");
        assertThat(observer().queryForObject("""
                SELECT COUNT(*) FROM transcription_reservations
                WHERE reservation_id=UUID_TO_BIN(?) AND outcome IS NULL
                """, Integer.class, id.toString())).isOne();

        replaceConfirmation(id, original);
        assertThat(confirm(lecture)).isEqualTo(new Receipt(id, first.confirmation(), true));
        boolean delivered = outcome == Outcome.DELIVERED;
        var state = delivered ? State.SETTLED : State.RELEASED;
        long charged = delivered ? 304 : 0;
        assertThat(billing.reconcile(id)).isEqualTo(new Resolution(state, charged, false));
        assertThat(billing.reconcile(id)).isEqualTo(new Resolution(state, charged, true));
        funds(anna, delivered ? 196 : 500, 0, "RESERVE", delivered ? "COMMIT" : "RELEASE");
    }

    private void replaceConfirmation(UUID id, byte[] evidence) {
        assertThat(sql.update("""
                UPDATE transcription_reservations SET confirmation_v1=? WHERE reservation_id=UUID_TO_BIN(?)
                """, evidence, id.toString())).isOne();
    }

    @Test void additiveUpgradePreservesExistingLedgerOrdinalsAndAcceptsBothWriters() {
        String schema = CATALOG + "_old";
        var admin = observer();
        admin.execute("CREATE DATABASE " + schema);
        try {
            var source = new DriverManagerDataSource(server() + schema + OPTIONS, ADMIN, PASSWORD);
            Flyway.configure().dataSource(source).target("184").load().migrate();
            var db = new JdbcTemplate(source);
            var id = UUID.randomUUID().toString();
            db.update("""
                    INSERT INTO users(user_id, username, email, password, is_active, email_verified)
                    VALUES(UUID_TO_BIN(?), 'migration_user', 'migration@example.test', UUID(), TRUE, TRUE)
                    """, id);
            String insert = """
                    INSERT INTO token_transactions(id,user_id,type,source,amount_tokens)
                    VALUES(UUID_TO_BIN(UUID()),UUID_TO_BIN(?),?,?,?)
                    """;
            db.update(insert, id, "PURCHASE", "STRIPE", 500);
            db.update(insert, id, "COMMIT", "QUIZ_GENERATION", 45);
            Flyway.configure().dataSource(source).target("185").load().migrate();
            db.update(insert, id, "ADJUSTMENT", "ADMIN", 30);
            db.update(insert, id, "COMMIT", "TRANSCRIPTION", 304);
            assertThat(db.queryForList("""
                    SELECT CONCAT(source,':',source+0,':',amount_tokens)
                    FROM token_transactions WHERE user_id=UUID_TO_BIN(?)
                    """, String.class, id)).containsExactlyInAnyOrder(
                    "STRIPE:4:500", "QUIZ_GENERATION:1:45", "ADMIN:3:30", "TRANSCRIPTION:5:304");
            assertThat(db.queryForObject("SELECT COUNT(*) FROM transcription_reservations", Integer.class)).isZero();
        } finally {
            admin.execute("DROP DATABASE " + schema);
        }
    }

    @Test void jdbcTraceReachesTheActualLedgerWriteAndReplayWithoutPrivateStageDetails() {
        var receipt = confirm(lecture);
        stage.publish(receipt, Outcome.DELIVERED);
        var log = (Logger) LoggerFactory.getLogger("org.springframework.jdbc.core");
        var events = new ListAppender<ILoggingEvent>();
        var previous = log.getLevel();
        events.start();
        log.addAppender(events);
        log.setLevel(Level.TRACE);
        try {
            sql.queryForObject("SELECT ?", String.class, "trace-control");
            assertThat(billing.reconcile(receipt.reservationId()).replay()).isFalse();
            assertThat(billing.reconcile(receipt.reservationId()).replay()).isTrue();
        } finally {
            log.setLevel(previous);
            log.detachAppender(events);
            events.stop();
        }
        var messages = events.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(messages).anyMatch(m -> m.contains("trace-control"))
                .anyMatch(m -> m.contains("INSERT INTO token_transactions"))
                .anyMatch(m -> m.contains("FROM transcription_reservations"));
        assertThat(String.join("\n", messages)).doesNotContain(lecture.command.commandId().toString(),
                lecture.quote.offerId().toString(), lecture.command.recordingId().toString(),
                stage.outcomes.get(receipt.reservationId()).transcriptId().toString(),
                receipt.reservationId().toString(), anna.id.toString());
        funds(anna, 196, 0, "RESERVE", "COMMIT");
    }

    @Test void historyOnlyExposesTheAccountLedgerAndItsOpaqueBillingReference() throws Exception {
        var first = confirm(lecture);
        stage.publish(first, Outcome.DELIVERED);
        billing.reconcile(first.reservationId());
        var stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        var history = mvc.perform(get(HISTORY).with(user(identities.loadUserByUsername(anna.name)))
                        .param("source", "TRANSCRIPTION").param("size", "2"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(stats.getEntityFetchCount()).isZero();
        assertThat(stats.getCollectionFetchCount()).isZero();
        assertThat(history).doesNotContain(lecture.command.commandId().toString(), lecture.command.recordingId().toString(),
                lecture.quote.offerId().toString(), lecture.quote.source().sourceRevisionId().toString(),
                stage.outcomes.get(first.reservationId()).transcriptId().toString());
        var page = mapper.readTree(history);
        assertThat(page.path("totalElements").asInt()).isEqualTo(2);
        assertThat(page.path("content")).hasSize(2).allSatisfy(row -> {
            assertThat(row.path("refId").asText()).isEqualTo(first.reservationId().toString());
            assertThat(row.path("source").asText()).isEqualTo("TRANSCRIPTION");
            assertThat(row.path("userId").asText()).isEqualTo(anna.id.toString());
        });
        var other = account(100);
        var empty = mvc.perform(get(HISTORY).with(user(identities.loadUserByUsername(other.name)))
                        .param("source", "TRANSCRIPTION"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(mapper.readTree(empty).path("content")).isEmpty();
    }

    @Test void publicHistorySchemaRetainsExistingSourcesAndDocumentsTheNewFilter() throws Exception {
        assertThat(document("/api/v1/api-summary").path("groups").findValuesAsText("specUrl"))
                .contains("/v3/api-docs/billing");
        for (String url : new String[]{"/v3/api-docs/billing", "/v3/api-docs"}) {
            var spec = document(url);
            var get = spec.path("paths").path(HISTORY).path("get");
            assertThat(get.at("/security/0").has("bearerAuth")).isTrue();
            assertThat(get.path("parameters")).anySatisfy(p -> {
                assertThat(p.path("name").asText()).isEqualTo("source");
                assertThat(p.at("/schema/enum")).extracting(JsonNode::asText)
                        .contains("TRANSCRIPTION", "QUIZ_GENERATION", "STRIPE", "ADMIN", "AI_CHECK");
            });
            var ok = get.at("/responses/200/content/application~1json");
            assertThat(ok.at("/schema/$ref").asText()).isEqualTo("#/components/schemas/TransactionPageResponse");
            assertThat(spec.at("/components/schemas/TransactionPageResponse/properties/content/items/$ref").asText())
                    .isEqualTo("#/components/schemas/TransactionDto");
            assertThat(spec.at("/components/schemas/TransactionDto/properties/source/enum"))
                    .extracting(JsonNode::asText).contains("TRANSCRIPTION");
            assertThat(mapper.treeToValue(ok.path("example"), TransactionPageResponse.class).content())
                    .singleElement().satisfies(row -> assertThat(row.amountTokens()).isEqualTo(304));
        }
    }

    private JsonNode document(String path) throws Exception {
        return mapper.readTree(mvc.perform(get(path)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
    }
}
