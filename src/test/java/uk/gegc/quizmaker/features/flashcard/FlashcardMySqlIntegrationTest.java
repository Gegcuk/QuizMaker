package uk.gegc.quizmaker.features.flashcard;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import uk.gegc.quizmaker.features.flashcard.api.FlashcardController;
import uk.gegc.quizmaker.features.flashcard.api.FlashcardErrors;
import uk.gegc.quizmaker.features.flashcard.application.FlashcardService;
import uk.gegc.quizmaker.features.flashcard.application.impl.FlashcardServiceImpl;
import uk.gegc.quizmaker.features.flashcard.domain.Flashcards.*;
import uk.gegc.quizmaker.features.flashcard.infra.FlashcardStore;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import uk.gegc.quizmaker.features.user.domain.repository.AuthenticatedUserIdentityQueriesImpl;
import uk.gegc.quizmaker.shared.api.advice.GlobalExceptionHandler;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import javax.sql.DataSource;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static uk.gegc.quizmaker.features.flashcard.domain.Flashcards.Failure.Reason.*;

@Tag("db-serial")
@Timeout(90)
class FlashcardMySqlIntegrationTest {
    private static final String SCHEMA = "flashcard_" + id().toString().replace("-", "");
    private static final Text ORIGINAL = new Text("Where does the right ventricle pump blood?", "To the lungs.", "Pulmonary circulation");
    private static final Text CORRECTED = new Text(ORIGINAL.front(), "To the lungs via the pulmonary artery.", null);

    private static JdbcTemplate admin;
    private static DataSource source;
    private static JdbcTemplate jdbc;
    private static DataSourceTransactionManager transactions;
    private static boolean created;
    private SimpleMeterRegistry metrics;
    private FlashcardService cards;

    @BeforeAll
    static void database() {
        String port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        if (!port.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid test MySQL port");
        String base = "jdbc:mysql://127.0.0.1:" + port + "/";
        String options = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectTimeout=5000&socketTimeout=15000";
        String user = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
        String password = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
        admin = new JdbcTemplate(new DriverManagerDataSource(base + options, user, password));
        admin.execute("CREATE DATABASE " + SCHEMA + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        created = true;
        source = new DriverManagerDataSource(base + SCHEMA + options, user, password);
        jdbc = new JdbcTemplate(source);
        transactions = new DataSourceTransactionManager(source);
        Flyway.configure().dataSource(source).load().migrate();
        for (String actor : List.of("anna", "boris")) {
            jdbc.update("""
                    INSERT INTO users (user_id,username,email,password,is_active,is_deleted,email_verified,
                      created_at,password_changed_at,version)
                    VALUES (UUID_TO_BIN(?),?,?,'not-a-login',TRUE,FALSE,TRUE,'2026-01-01','2026-01-01',0)
                    """, id().toString(), actor, actor + "@example.invalid");
        }
    }

    @AfterAll
    static void dropDatabase() {
        if (created) admin.execute("DROP DATABASE " + SCHEMA);
    }

    @BeforeEach
    void openService() {
        login("anna");
        metrics = new SimpleMeterRegistry();
        cards = service(new FlashcardStore(jdbc));
    }

    @AfterEach
    void clear() {
        for (String table : List.of("flashcard_command", "flashcard_attachment", "flashcard_revision", "flashcard", "flashcard_deck")) {
            jdbc.update("DELETE FROM " + table);
        }
        SecurityContextHolder.clearContext();
        metrics.close();
    }

    @Test
    void versionsAttachmentsArchiveAndReplayRemainIndependent() {
        UUID create = id();
        var anatomy = cards.createDeck(create, "Anatomy");
        var revision = cards.createCard(id(), anatomy.deckId(), 1, ORIGINAL);
        var shortList = cards.createDeck(id(), "Quick review");
        var attachment = cards.attach(id(), shortList.deckId(), 1, revision.cardId());
        UUID edit = id();

        assertThat(cards.editCard(edit, revision.cardId(), 1, CORRECTED).cardVersion()).isEqualTo(2);
        var restarted = service(new FlashcardStore(jdbc));
        assertThat(restarted.card(revision.cardId(), 1L).back()).isEqualTo(ORIGINAL.back());
        assertThat(restarted.entries(shortList.deckId(), null, null, 10).items().get(0).card().back())
                .isEqualTo(CORRECTED.back());
        assertThat(restarted.editCard(edit, revision.cardId(), 1, CORRECTED).cardVersion()).isEqualTo(2);
        fails(CONFLICT, () -> restarted.editCard(edit, revision.cardId(), 1, ORIGINAL));
        fails(CONFLICT, () -> cards.attach(id(), shortList.deckId(), 2, revision.cardId()));

        cards.detach(id(), anatomy.deckId(), 2, revision.cardId());
        cards.archive(id(), anatomy.deckId(), 3);
        assertThat(cards.createDeck(create, "Anatomy")).isEqualTo(anatomy);
        assertThat(cards.decks(false, null, 20).items()).extracting(Deck::deckId).containsExactly(shortList.deckId());
        assertThat(cards.decks(true, null, 20).items()).extracting(Deck::deckId).containsExactly(anatomy.deckId());
        assertThat(cards.entries(shortList.deckId(), null, null, 20).deckVersion()).isEqualTo(attachment.deckVersion());
        assertThat(cards.entries(anatomy.deckId(), null, null, 20).items()).isEmpty();
        assertThat(cards.deck(anatomy.deckId()).archived()).isTrue();
        fails(CONFLICT, () -> cards.renameDeck(id(), anatomy.deckId(), 4, "Closed anatomy"));
        assertThat(count("flashcard_revision")).isEqualTo(2);
        assertThat(count("flashcard_attachment")).isEqualTo(1);
    }

    @Test
    void authorizedNonOwnerCannotReadAttachOrChangeAnotherOwnersCards() {
        var anna = cards.createDeck(id(), "Anna");
        var card = cards.createCard(id(), anna.deckId(), 1, ORIGINAL);
        login("boris");
        var boris = cards.createDeck(id(), "Boris");
        assertThat(cards.decks(false, null, 20).items()).extracting(Deck::deckId).containsExactly(boris.deckId());
        assertThat(cards.cards(null, 20).items()).isEmpty();
        fails(MISSING, () -> cards.deck(anna.deckId()));
        fails(MISSING, () -> cards.deck(id()));
        fails(MISSING, () -> cards.entries(anna.deckId(), null, null, 20));
        fails(MISSING, () -> cards.card(card.cardId(), 1L));
        fails(MISSING, () -> cards.editCard(id(), card.cardId(), 1, CORRECTED));
        fails(MISSING, () -> cards.attach(id(), boris.deckId(), 1, card.cardId()));
        assertThat(cards.entries(boris.deckId(), null, null, 20).items()).isEmpty();
        assertThat(count("flashcard_command")).isEqualTo(3);
        assertThat(count("flashcard_revision")).isEqualTo(1);
    }

    @Test
    void orderUsesBoundedReadsAndRejectsStaleContinuation() {
        UUID deck = cards.createDeck(id(), "Order").deckId();
        var a = cards.createCard(id(), deck, 1, ORIGINAL);
        var b = cards.createCard(id(), deck, 2, CORRECTED);
        var c = cards.createCard(id(), deck, 3, ORIGINAL);
        UUID otherDeck = cards.createDeck(id(), "Independent").deckId();
        cards.attach(id(), otherDeck, 1, a.cardId());

        AtomicInteger selects = new AtomicInteger();
        JdbcTemplate counted = new JdbcTemplate(source) {
            @Override
            public <T> List<T> query(String statement, PreparedStatementSetter setter, RowMapper<T> mapper) {
                selects.incrementAndGet();
                return super.query(statement, setter, mapper);
            }
        };
        var reader = service(new FlashcardStore(counted));
        assertThat(reader.entries(otherDeck, null, null, 5).items()).hasSize(1);
        assertThat(selects.getAndSet(0)).isEqualTo(2);
        assertThat(reader.entries(deck, null, null, 5).items()).hasSize(3);
        assertThat(selects.get()).isEqualTo(2);

        var first = cards.entries(deck, null, null, 2);
        assertThat(first.nextPosition()).isEqualTo(2);
        assertThat(cards.entries(deck, first.nextPosition(), first.deckVersion(), 2).items())
                .extracting(entry -> entry.card().cardId()).containsExactly(c.cardId());
        cards.move(id(), deck, 4, c.cardId(), 1);
        fails(CONFLICT, () -> cards.entries(deck, first.nextPosition(), first.deckVersion(), 2));
        assertOrder(deck, c.cardId(), a.cardId(), b.cardId());
        cards.move(id(), deck, 5, c.cardId(), 3);
        assertOrder(deck, a.cardId(), b.cardId(), c.cardId());
        cards.detach(id(), deck, 6, b.cardId());
        assertOrder(deck, a.cardId(), c.cardId());
    }

    @Test
    void failureAfterWritingRevisionRollsBackAndTheOriginalCommandCanBeRetried() {
        UUID deck = cards.createDeck(id(), "Revision fault").deckId();
        UUID card = cards.createCard(id(), deck, 1, ORIGINAL).cardId();
        UUID edit = id();
        AtomicBoolean reached = new AtomicBoolean();
        var broken = service(new FlashcardStore(jdbc) {
            @Override
            public void advanceCard(UUID attempted, long version) {
                assertThat(attempted).isEqualTo(card);
                assertThat(count("flashcard_revision")).isEqualTo(2);
                reached.set(true);
                throw new DataAccessResourceFailureException("private driver detail");
            }
        });
        fails(UNAVAILABLE, () -> broken.editCard(edit, card, 1, CORRECTED));
        assertThat(reached).isTrue();
        assertThat(count("flashcard_revision")).isEqualTo(1);
        assertThat(count("flashcard_command")).isEqualTo(2);
        assertThat(cards.card(card, null).back()).isEqualTo(ORIGINAL.back());
        assertThat(cards.editCard(edit, card, 1, CORRECTED).cardVersion()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void completionFailureReturns503AndAnExactHttpRetryConverges(boolean committed) throws Exception {
        String path = "/api/v1/flashcards/decks";
        UUID command = id();
        String body = new ObjectMapper().writeValueAsString(java.util.Map.of("commandId", command, "title", "Anatomy"));
        AtomicBoolean reached = new AtomicBoolean();
        PlatformTransactionManager completionFault = new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return transactions.getTransaction(definition);
            }

            @Override
            public void commit(TransactionStatus status) {
                assertThat(count("flashcard_deck")).isOne();
                assertThat(count("flashcard_command")).isOne();
                reached.set(true);
                if (committed) transactions.commit(status);
                else transactions.rollback(status);
                throw SafeDataAccess.sanitize(new DataAccessResourceFailureException("simulated private driver diagnostic"));
            }

            @Override
            public void rollback(TransactionStatus status) {
                transactions.rollback(status);
            }
        };
        var fault = MockMvcBuilders.standaloneSetup(new FlashcardController(service(new FlashcardStore(jdbc), completionFault)))
                .setControllerAdvice(new FlashcardErrors(), new GlobalExceptionHandler()).build();
        fault.perform(post(path).contentType("application/json").content(body))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.detail").value("Flashcard data is temporarily unavailable."));
        assertThat(reached).isTrue();
        assertThat(count("flashcard_deck")).isEqualTo(committed ? 1 : 0);
        assertThat(count("flashcard_command")).isEqualTo(committed ? 1 : 0);
        assertThat(metric("success")).isZero();
        assertThat(metric("unavailable")).isOne();

        String original = committed ? jdbc.queryForObject("SELECT BIN_TO_UUID(deck_id) FROM flashcard_command", String.class) : null;
        var retry = MockMvcBuilders.standaloneSetup(new FlashcardController(service(new FlashcardStore(jdbc))))
                .setControllerAdvice(new FlashcardErrors()).build();
        var acknowledgement = retry.perform(post(path).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.commandId").value(command.toString()))
                .andReturn().getResponse().getContentAsString();
        String deck = new ObjectMapper().readTree(acknowledgement).path("deckId").asText();
        assertThat(count("flashcard_deck")).isOne();
        assertThat(count("flashcard_command")).isOne();
        assertThat(deck).isEqualTo(jdbc.queryForObject("SELECT BIN_TO_UUID(deck_id) FROM flashcard_command", String.class));
        if (committed) assertThat(deck).isEqualTo(original);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void joinedCommandRecordsTheOuterTransactionOutcome(boolean committed) {
        TransactionTemplate outer = new TransactionTemplate(transactions);
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        outer.executeWithoutResult(status -> {
            cards.createDeck(id(), "Anatomy");
            assertThat(count("flashcard_deck")).isOne();
            assertThat(count("flashcard_command")).isOne();
            assertThat(metric("success")).isZero();
            assertThat(metric("rolled_back")).isZero();
            if (!committed) status.setRollbackOnly();
        });
        assertThat(count("flashcard_deck")).isEqualTo(committed ? 1 : 0);
        assertThat(count("flashcard_command")).isEqualTo(committed ? 1 : 0);
        assertThat(metric("success")).isEqualTo(committed ? 1 : 0);
        assertThat(metric("rolled_back")).isEqualTo(committed ? 0 : 1);
    }

    private long metric(String outcome) {
        var timer = metrics.find("quizmaker.flashcards.operation").tags("operation", "create_deck", "outcome", outcome).timer();
        return timer == null ? 0 : timer.count();
    }

    @Test
    void contendingMovesSerializeWhileAnotherDeckCommits() throws Exception {
        UUID deck = cards.createDeck(id(), "Primary").deckId();
        UUID first = cards.createCard(id(), deck, 1, ORIGINAL).cardId();
        UUID second = cards.createCard(id(), deck, 2, ORIGINAL).cardId();
        UUID third = cards.createCard(id(), deck, 3, CORRECTED).cardId();
        UUID peer = cards.createDeck(id(), "Peer").deckId();
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var held = service(new FlashcardStore(jdbc) {
            @Override public void complete(UUID owner, Receipt receipt) {
                super.complete(owner, receipt);
                reached.countDown();
                await(release);
            }
        });
        var workers = Executors.newFixedThreadPool(2);
        try {
            var winner = workers.submit(() -> { login("anna"); return held.move(id(), deck, 4, third, 1); });
            await(reached);
            var loser = workers.submit(() -> { login("anna"); fails(CONFLICT, () -> cards.move(id(), deck, 4, first, 3)); });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            String query = """
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    JOIN performance_schema.data_locks holder ON holder.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID
                    WHERE l.OBJECT_SCHEMA=? AND l.OBJECT_NAME='flashcard_deck' AND l.LOCK_TYPE='RECORD'
                      AND SUBSTRING_INDEX(l.LOCK_MODE, ',', 1)='X'
                      AND SUBSTRING_INDEX(holder.LOCK_MODE, ',', 1)='X'
                    """;
            while (jdbc.queryForObject(query, Integer.class, SCHEMA) == 0) {
                assertThat(loser.isDone()).as("contender completed before the deck lock was observed").isFalse();
                assertThat(System.nanoTime()).isLessThan(deadline);
                Thread.sleep(15);
            }
            assertThat(cards.renameDeck(id(), peer, 1, "Peer committed").deckVersion()).isEqualTo(2);
            assertThat(cards.deck(peer).title()).isEqualTo("Peer committed");
            assertThat(cards.deck(deck).version()).isEqualTo(4);
            release.countDown();
            assertThat(winner.get(10, TimeUnit.SECONDS).deckVersion()).isEqualTo(5);
            loser.get(10, TimeUnit.SECONDS);
            assertThat(cards.deck(deck).version()).isEqualTo(5);
            assertOrder(deck, third, first, second);
            assertThat(count("flashcard_command")).isEqualTo(7);
        } finally {
            release.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
        }
    }

    private void assertOrder(UUID deck, UUID... expected) {
        var entries = cards.entries(deck, null, null, 20).items();
        assertThat(entries).extracting(entry -> entry.card().cardId()).containsExactly(expected);
        assertThat(entries).extracting(Entry::position).containsExactlyElementsOf(
                java.util.stream.IntStream.rangeClosed(1, expected.length).boxed().toList());
    }

    private FlashcardService service(FlashcardStore store) {
        return service(store, transactions);
    }

    private FlashcardService service(FlashcardStore store, PlatformTransactionManager manager) {
        var identities = new AuthenticatedUserIdentityQueriesImpl(jdbc);
        var users = new AuthenticatedUserLookup() {
            public Optional<UUID> findActiveUserId(String username) { return identities.findActiveAuthenticatedUserId(username); }
            public Optional<UUID> lockActiveUserId(String username) { return identities.lockActiveAuthenticatedUserId(username); }
        };
        return new FlashcardServiceImpl(store, users, new ObjectMapper(), metrics, manager);
    }

    private static int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private static void login(String name) {
        var principal = User.withUsername(name).password("unused").roles("USER").build();
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    private static void fails(Failure.Reason reason, Runnable operation) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(Failure.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(12, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    private static UUID id() { return UUID.randomUUID(); }
}
