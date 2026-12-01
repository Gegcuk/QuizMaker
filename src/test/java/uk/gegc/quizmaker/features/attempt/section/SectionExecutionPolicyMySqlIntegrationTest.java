package uk.gegc.quizmaker.features.attempt.section;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.AttemptPolicyResolver;
import uk.gegc.quizmaker.features.attempt.application.SectionExecutionPolicyService;
import uk.gegc.quizmaker.features.attempt.application.SectionExecutionPolicyService.*;
import uk.gegc.quizmaker.features.attempt.application.impl.SectionExecutionPolicyServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.DisableBreak;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.LimitBreak;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.SectionOverride;
import uk.gegc.quizmaker.features.attempt.domain.repository.SectionExecutionPolicyRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcSectionExecutionPolicyRepository;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionSection;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizPublicationRepository;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizRevisionRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.TimeoutScope.CLOSE_SECTION;
import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy.ClockActivation.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.section.SectionExecutionPolicyTest.*;

@Tag("db-serial")
@Isolated
class SectionExecutionPolicyMySqlIntegrationTest {
    private static final String DB = "section_policy_" + UUID.randomUUID().toString().replace("-", "");
    private static final String POLICIES = "section_execution_policies";
    private static final String RECEIPTS = "section_execution_policy_receipts";
    private static JdbcTemplate admin;
    private static JdbcTemplate sql;
    private static NamedParameterJdbcTemplate named;
    private static DataSourceTransactionManager transactions;
    private static QuizRevisionRepository revisions;
    private static QuizRevision existingFlat;
    private static long role;
    private static boolean created;

    private final AttemptPolicyResolver resolver = resolver();
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private UUID owner;
    private QuizRevision structured;
    private SectionExecutionPolicyService service;

    @BeforeAll
    static void migrate() {
        String port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        if (!port.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid test MySQL port");
        String base = "jdbc:mysql://127.0.0.1:" + port + "/";
        String options = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectTimeout=5000&socketTimeout=30000";
        String user = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
        String password = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
        admin = new JdbcTemplate(new DriverManagerDataSource(base + options, user, password));
        admin.execute("CREATE DATABASE " + DB + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        created = true;
        var source = new DriverManagerDataSource(base + DB + options, user, password);
        var flyway = Flyway.configure().dataSource(source).locations("classpath:db/migration");
        flyway.target("144").load().migrate();
        sql = new JdbcTemplate(source);
        named = new NamedParameterJdbcTemplate(source);
        transactions = new DataSourceTransactionManager(source);
        revisions = proxy(QuizRevisionRepository.class, new JdbcQuizRevisionRepository(named));
        sql.update("INSERT INTO roles(role_name,is_default) VALUES('SECTION_POLICY_TEST',FALSE)");
        role = sql.queryForObject("SELECT role_id FROM roles WHERE role_name='SECTION_POLICY_TEST'", Long.class);
        sql.update("INSERT INTO role_permissions(role_id,permission_id) SELECT ?,permission_id FROM permissions WHERE permission_name='QUIZ_UPDATE'",
                role);
        UUID owner = user(true);
        existingFlat = revision(quiz(owner), owner, 0, false);
        revisions.insert(existingFlat);
        flyway.target("145").load().migrate();
        flyway.target("145").load().migrate();
    }

    @AfterAll
    static void dropCatalog() {
        if (created) admin.execute("DROP DATABASE " + DB);
    }

    @BeforeEach
    void setup() {
        owner = user(true);
        structured = revision(quiz(owner), owner, 2, true);
        revisions.insert(structured);
        service = newService(new JdbcSectionExecutionPolicyRepository(named), transactions);
        login(owner);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        metrics.close();
    }

    @Test
    void previewAndExactReplayPreserveTheCapturedPolicyThroughErrorsAndLaterPublication() {
        var command = command(structured, timed(structured));
        var preview = service.preview(command.quizId(), command.revisionId(), command.settings());
        assertThat(count(POLICIES, structured.id())).isZero();
        var first = service.publish(command);
        assertThat(first.policy()).isEqualTo(preview);
        UUID vocabulary = structured.sections().get(1).id();
        var laterSettings = new Settings(1, command.settings().global(),
                List.of(new SectionOverride(vocabulary, null, new DisableBreak(), null)));
        var later = service.publish(command(structured, laterSettings));
        assertThat(later.id()).isNotEqualTo(first.id());
        assertThat(later.policy().visibleSection(vocabulary).clockActivationAfterClosure()).isEqualTo(AT_PREVIOUS_CLOSURE);

        var restarted = newService(new JdbcSectionExecutionPolicyRepository(named), transactions);
        assertThat(restarted.read(structured.quizId(), structured.id(), first.id())).isEqualTo(first);
        var replay = restarted.publish(command);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.id()).isEqualTo(first.id());
        assertThat(replay.publishedAt()).isEqualTo(NOW);
        assertThat(replay.policy().visibleSection(vocabulary).clockActivationAfterClosure()).isEqualTo(BOUNDED_BREAK);
        assertThat(replay.policy().orderedSectionIds()).containsExactlyElementsOf(
                structured.sections().stream().map(RevisionSection::id).toList());
        rejected(() -> restarted.publish(new Command(command.quizId(), command.revisionId(), command.commandId(), laterSettings)),
                COMMAND_CONFLICT);
        assertThat(restarted.publish(command(structured, command.settings())).id()).isEqualTo(first.id());
        var editedRevision = revision(structured.quizId(), owner, 3, true);
        revisions.insert(editedRevision);
        var edited = restarted.publish(command(editedRevision, timed(editedRevision)));
        assertThat(edited.id()).isNotEqualTo(first.id());
        rejected(() -> restarted.read(editedRevision.quizId(), editedRevision.id(), first.id()), NOT_FOUND);
        assertThat(restarted.read(structured.quizId(), structured.id(), first.id())).isEqualTo(first);
        assertThat(count(POLICIES, structured.id())).isEqualTo(2);
        assertThat(count(RECEIPTS, structured.id())).isEqualTo(3);
        assertThat(sql.queryForObject("SELECT canonical_policy FROM " + POLICIES + " WHERE id=UUID_TO_BIN(?)",
                String.class, first.id().toString())).doesNotContain("Protected", "Author stimulus");
    }

    @Test
    void rejectsUnknownVersionWrongRevisionAndUnsafeBreakBeforeWritingAnyRows() {
        var timed = timed(structured);
        var unknown = new Settings(2, timed.global(), List.of());
        var foreign = revision(quiz(owner), owner, 2, false);
        revisions.insert(foreign);
        rejected(() -> service.publish(command(structured, unknown)), UNSUPPORTED_VERSION);
        rejected(() -> service.publish(command(structured, timed(foreign))), INVALID_POLICY);
        var first = structured.sections().get(0).id();
        var unsafe = new Settings(1, timed.global(), List.of(new SectionOverride(first, null, new LimitBreak(FIVE_MINUTES), null)));
        rejected(() -> service.publish(command(structured, unsafe)), INVALID_POLICY);
        var duplicate = new SectionOverride(structured.sections().get(1).id(), TEN_MINUTES, null, null);
        rejected(() -> service.publish(command(structured, new Settings(1, timed.global(), List.of(duplicate, duplicate)))),
                INVALID_POLICY);
        assertThat(count(POLICIES, structured.id())).isZero();
        assertThat(count(RECEIPTS, structured.id())).isZero();
        assertThat(service.publish(command(structured, timed)).replayed()).isFalse();
    }

    @Test
    void migrationLeavesExistingFlatRevisionOnTheImplicitPathWithoutInventingEvidence() {
        login(existingFlat.ownerId());
        assertThat(revisions.findById(existingFlat.ownerId(), existingFlat.id())).contains(existingFlat);
        var settings = settings(resolver, existingFlat, null, null, CLOSE_SECTION);
        assertThat(service.preview(existingFlat.quizId(), existingFlat.id(), settings).implicitFlat()).isTrue();
        rejected(() -> service.publish(command(existingFlat, settings)), INVALID_POLICY);
        assertThat(count(POLICIES, existingFlat.id())).isZero();
        assertThat(count(RECEIPTS, existingFlat.id())).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='145' AND success=1",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void currentSourceAuthorityAlsoAppliesToExactReplayAndCapturedReads() {
        var command = command(structured, timed(structured));
        var saved = service.publish(command);
        SecurityContextHolder.clearContext();
        rejected(() -> service.publish(command), UNAUTHENTICATED);
        login(user(true));
        rejected(() -> service.publish(command), NOT_FOUND);
        rejected(() -> service.read(command.quizId(), command.revisionId(), saved.id()), NOT_FOUND);
        login(owner);
        UUID anotherQuiz = quiz(owner);
        rejected(() -> service.preview(anotherQuiz, structured.id(), command.settings()), NOT_FOUND);
        rejected(() -> service.read(anotherQuiz, structured.id(), saved.id()), NOT_FOUND);
        sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?) AND role_id=?", owner.toString(), role);
        rejected(() -> service.publish(command), NOT_FOUND);
        sql.update("INSERT INTO user_roles(user_id,role_id) VALUES(UUID_TO_BIN(?),?)", owner.toString(), role);
        assertThat(service.publish(command).id()).isEqualTo(saved.id());
        assertThat(count(POLICIES, structured.id())).isEqualTo(1);
        assertThat(count(RECEIPTS, structured.id())).isEqualTo(1);
    }

    @ParameterizedTest
    @EnumSource(Checkpoint.class)
    void failuresAfterRealWritesRollBackThePolicyAndReceiptAndExactRetryCommits(Checkpoint checkpoint) {
        var command = command(structured, timed(structured));
        var broken = newService(new JdbcSectionExecutionPolicyRepository(named) {
            @Override public void insert(UUID revisionId, Stored policy) {
                super.insert(revisionId, policy);
                if (checkpoint == Checkpoint.POLICY) {
                    assertThat(count(POLICIES, revisionId)).isEqualTo(1);
                    throw new IllegalStateException("fixture after insert");
                }
            }
            @Override public void record(UUID revisionId, UUID actorId, UUID commandId, Receipt receipt, Instant at) {
                super.record(revisionId, actorId, commandId, receipt, at);
                if (checkpoint == Checkpoint.RECEIPT) {
                    assertThat(count(RECEIPTS, revisionId)).isEqualTo(1);
                    throw new IllegalStateException("fixture after receipt");
                }
            }
        }, transactions);
        rejected(() -> broken.publish(command), UNAVAILABLE);
        assertThat(count(POLICIES, structured.id())).isZero();
        assertThat(count(RECEIPTS, structured.id())).isZero();
        var recovered = service.publish(command);
        assertThat(recovered.replayed()).isFalse();
        assertThat(service.publish(command).id()).isEqualTo(recovered.id());
    }

    @Test
    void outerReadCommittedRollbackUndoesBothWritesAndRepeatableReadIsRejected() {
        var command = command(structured, timed(structured));
        var outer = AttemptTransactions.readCommitted(transactions);
        outer.executeWithoutResult(tx -> {
            assertThat(service.publish(command).replayed()).isFalse();
            assertThat(count(POLICIES, structured.id())).isEqualTo(1);
            assertThat(count(RECEIPTS, structured.id())).isEqualTo(1);
            tx.setRollbackOnly();
        });
        assertThat(count(POLICIES, structured.id())).isZero();
        assertThat(count(RECEIPTS, structured.id())).isZero();
        var rr = new TransactionTemplate(transactions);
        rr.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThatThrownBy(() -> rr.executeWithoutResult(tx -> service.publish(command)))
                .isInstanceOfSatisfying(AttemptTransactionException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(AttemptTransactionException.Reason.INCOMPATIBLE_ISOLATION));
        assertThat(count(POLICIES, structured.id())).isZero();
        assertThat(service.publish(command).replayed()).isFalse();
        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
    }

    @Test
    void identicalCommandsConvergeAndAnotherQuizCompletesWhileTheFirstWriteIsHeld() throws Exception {
        var command = command(structured, timed(structured));
        var peerRevision = revision(quiz(owner), owner, 2, false);
        revisions.insert(peerRevision);
        var peerCommand = command(peerRevision, timed(peerRevision));
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var retryStarted = new CountDownLatch(1);
        var holder = newService(new JdbcSectionExecutionPolicyRepository(named) {
            @Override public void record(UUID revisionId, UUID actorId, UUID commandId, Receipt receipt, Instant at) {
                super.record(revisionId, actorId, commandId, receipt, at);
                reached.countDown();
                await(release);
            }
        }, transactions);
        var workers = Executors.newFixedThreadPool(3);
        try {
            var first = workers.submit(asOwner(() -> holder.publish(command)));
            await(reached);
            var retry = workers.submit(asOwner(() -> {
                retryStarted.countDown();
                return service.publish(command);
            }));
            await(retryStarted);
            var peer = workers.submit(asOwner(() -> service.publish(peerCommand)));
            var committedPeer = peer.get(15, TimeUnit.SECONDS);
            assertThat(service.read(peerRevision.quizId(), peerRevision.id(), committedPeer.id())).isEqualTo(committedPeer);
            assertThat(first.isDone()).isFalse();
            release.countDown();
            var winner = first.get(15, TimeUnit.SECONDS);
            var replay = retry.get(15, TimeUnit.SECONDS);
            assertThat(winner.replayed()).isFalse();
            assertThat(replay.replayed()).isTrue();
            assertThat(replay.id()).isEqualTo(winner.id());
            assertThat(count(POLICIES, structured.id())).isEqualTo(1);
            assertThat(count(RECEIPTS, structured.id())).isEqualTo(1);
        } finally {
            release.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void lostCommitAcknowledgementReplaysAfterReconstruction() {
        var command = command(structured, timed(structured));
        var disconnected = new PlatformTransactionManager() {
            @Override public TransactionStatus getTransaction(TransactionDefinition definition) {
                return transactions.getTransaction(definition);
            }
            @Override public void commit(TransactionStatus status) {
                transactions.commit(status);
                throw new IllegalStateException("fixture after real commit");
            }
            @Override public void rollback(TransactionStatus status) {
                transactions.rollback(status);
            }
        };
        var publishing = newService(new JdbcSectionExecutionPolicyRepository(named), disconnected);
        rejected(() -> publishing.publish(command), UNKNOWN_OUTCOME);
        UUID durableId = UUID.fromString(sql.queryForObject("SELECT BIN_TO_UUID(id) FROM " + POLICIES
                + " WHERE revision_id=UUID_TO_BIN(?)", String.class, structured.id().toString()));
        var restarted = newService(new JdbcSectionExecutionPolicyRepository(named), transactions);
        var replay = restarted.publish(command);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.id()).isEqualTo(durableId);
        assertThat(count(RECEIPTS, structured.id())).isEqualTo(1);
    }

    @Test
    void storedReadHasConstantSelectCountAcrossDifferentSectionCounts() {
        var large = revision(quiz(owner), owner, 7, true);
        revisions.insert(large);
        var smallPolicy = service.publish(command(structured, timed(structured)));
        var largePolicy = service.publish(command(large, timed(large)));
        assertThat(selectsForRead(structured, smallPolicy)).isEqualTo(6);
        assertThat(selectsForRead(large, largePolicy)).isEqualTo(6);
    }

    @Test
    void databaseRejectsPolicyMutationAndCrossRevisionReceipt() {
        var saved = service.publish(command(structured, timed(structured)));
        assertThatThrownBy(() -> sql.update("UPDATE " + POLICIES + " SET policy_version=2 WHERE id=UUID_TO_BIN(?)",
                saved.id().toString())).isInstanceOf(DataAccessException.class);
        var anotherRevision = revision(quiz(owner), owner, 2, false);
        revisions.insert(anotherRevision);
        assertThatThrownBy(() -> sql.update("""
                INSERT INTO section_execution_policy_receipts
                (revision_id, actor_id, command_id, request_hash, policy_id, recorded_at)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), ?, UUID_TO_BIN(?), NOW(6))
                """, anotherRevision.id().toString(), owner.toString(), UUID.randomUUID().toString(),
                "b".repeat(64), saved.id().toString())).isInstanceOf(DataAccessException.class);
        assertThat(service.read(structured.quizId(), structured.id(), saved.id())).isEqualTo(saved);
    }

    private int selectsForRead(QuizRevision revision, Publication expected) {
        return AttemptTransactions.readCommitted(transactions).execute(tx -> {
            int before = sessionSelects();
            assertThat(service.read(revision.quizId(), revision.id(), expected.id())).isEqualTo(expected);
            return sessionSelects() - before;
        });
    }

    private static int sessionSelects() {
        return sql.queryForObject("SHOW SESSION STATUS LIKE 'Com_select'", (row, index) -> row.getInt("Value"));
    }

    private Settings timed(QuizRevision revision) {
        return settings(resolver, revision, TEN_MINUTES, FIVE_MINUTES, CLOSE_SECTION);
    }

    private static Command command(QuizRevision revision, Settings settings) {
        return new Command(revision.quizId(), revision.id(), UUID.randomUUID(), settings);
    }

    private SectionExecutionPolicyService newService(JdbcSectionExecutionPolicyRepository repo, PlatformTransactionManager manager) {
        return new SectionExecutionPolicyServiceImpl(proxy(QuizPublicationRepository.class, new JdbcQuizPublicationRepository(named)),
                revisions, proxy(SectionExecutionPolicyRepository.class, repo), resolver, Clock.fixed(NOW, ZoneOffset.UTC),
                metrics, manager);
    }

    private static <T> T proxy(Class<T> type, T target) {
        var factory = new ProxyFactory(target);
        factory.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        return type.cast(factory.getProxy());
    }

    private static UUID user(boolean canUpdate) {
        UUID id = UUID.randomUUID();
        sql.update("INSERT INTO users(user_id,username,email,password) VALUES(UUID_TO_BIN(?),?,?,?)",
                id.toString(), id.toString(), id + "@example.invalid", "fixture");
        if (canUpdate) sql.update("INSERT INTO user_roles(user_id,role_id) VALUES(UUID_TO_BIN(?),?)", id.toString(), role);
        return id;
    }

    private static UUID quiz(UUID author) {
        UUID category = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        sql.update("INSERT INTO categories(category_id,category_name) VALUES(UUID_TO_BIN(?),?)",
                category.toString(), category.toString());
        sql.update("""
                INSERT INTO quizzes(quiz_id,creator_id,category_id,title,visibility,difficulty,status,estimated_time_min,
                    is_repetition_enabled,is_timer_enabled)
                VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),?,'PRIVATE','MEDIUM','DRAFT',10,false,false)
                """, id.toString(), author.toString(), category.toString(), "Language quiz " + id);
        return id;
    }

    private static int count(String table, UUID revisionId) {
        return sql.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE revision_id=UUID_TO_BIN(?)",
                Integer.class, revisionId.toString());
    }

    private static void login(UUID principal) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal.toString(), null, List.of()));
    }

    private <T> Callable<T> asOwner(Supplier<T> callback) {
        return () -> {
            login(owner);
            try {
                return callback.get();
            } finally {
                SecurityContextHolder.clearContext();
            }
        };
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(25, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Fixture interrupted", failure);
        }
    }

    private enum Checkpoint { POLICY, RECEIPT }
}
