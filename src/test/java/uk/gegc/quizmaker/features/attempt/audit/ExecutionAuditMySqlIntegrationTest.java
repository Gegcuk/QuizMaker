package uk.gegc.quizmaker.features.attempt.audit;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditExportAuthority;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditSink;
import uk.gegc.quizmaker.features.attempt.audit.application.impl.ExecutionAuditExportServiceImpl;
import uk.gegc.quizmaker.features.attempt.audit.application.impl.ExecutionAuditServiceImpl;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.*;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditException;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditException.Reason;
import uk.gegc.quizmaker.features.attempt.audit.infra.JdbcExecutionAuditRepository;
import uk.gegc.quizmaker.shared.exception.ForbiddenException;
import static org.assertj.core.api.Assertions.*;
import static uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.DeliveryState.*;
import static uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.ExportResult.TEMPORARY_FAILURE;
import static uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.ExportResult.UNEXPORTABLE;

@Tag("db-serial")
class ExecutionAuditMySqlIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-10-23T08:00:00Z");
    private static JdbcTemplate admin;
    private static JdbcTemplate sql;
    private static HikariDataSource pool;
    private static String database;
    private static DataSourceTransactionManager manager;
    private static TransactionTemplate transaction;
    private static Evidence evidenceFromV177;
    private static Evidence retainedFromV178;

    private final UUID installation = UUID.randomUUID();
    private final Scope scope = new Scope(installation, UUID.randomUUID());
    private final UUID operator = UUID.randomUUID();
    private final AtomicReference<Scope> grant = new AtomicReference<>(scope);
    private final AdjustableClock clock = new AdjustableClock();
    private SimpleMeterRegistry metrics;
    private JdbcExecutionAuditRepository repository;
    private ExecutionAuditServiceImpl audit;

    @BeforeAll
    static void migrate() {
        String port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        if (!port.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid test MySQL port");
        String user = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
        String password = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
        String base = "jdbc:mysql://127.0.0.1:" + port + "/";
        String options = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
        admin = new JdbcTemplate(new DriverManagerDataSource(base + options, user, password));
        database = "quizmaker_698_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE " + database + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        var config = new HikariConfig();
        config.setJdbcUrl(base + database + options);
        config.setUsername(user);
        config.setPassword(password);
        config.setMaximumPoolSize(6);
        pool = new HikariDataSource(config);
        sql = new JdbcTemplate(pool);
        manager = new DataSourceTransactionManager(pool);
        transaction = AttemptTransactions.readCommitted(manager);
        Flyway.configure().dataSource(pool).locations("classpath:db/migration").target("176").load().migrate();
        sql.update("""
                INSERT INTO users(user_id, username, email, password, is_active, is_deleted, email_verified,
                    created_at, password_changed_at, version)
                VALUES (UUID_TO_BIN(UUID()), 'audit-existing-user', 'audit-existing@example.invalid', 'unused',
                    TRUE, FALSE, FALSE, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0)
                """);
        Flyway.configure().dataSource(pool).locations("classpath:db/migration").target("177").load().migrate();
        var oldWriter = new ExecutionAuditServiceImpl(new JdbcExecutionAuditRepository(sql), manager,
                Clock.fixed(NOW, ZoneOffset.UTC));
        var oldFact = new Fact(UUID.randomUUID(), new Scope(UUID.randomUUID(), null), UUID.randomUUID(),
                Purpose.DISPUTE, Resource.RESULT, UUID.randomUUID(), Operation.CORRECT_GRADE, Outcome.APPLIED,
                UUID.randomUUID(), 1, NOW.plus(Duration.ofDays(90)));
        evidenceFromV177 = transaction.execute(status -> oldWriter.record(oldFact));
        Flyway.configure().dataSource(pool).locations("classpath:db/migration").target("178").load().migrate();
        Instant databaseNow = sql.queryForObject("SELECT UTC_TIMESTAMP(6)", LocalDateTime.class).toInstant(ZoneOffset.UTC);
        var retainedFact = new Fact(UUID.randomUUID(), oldFact.scope(), oldFact.actorId(), Purpose.OPERATIONS,
                oldFact.resource(), oldFact.resourceId(), oldFact.operation(), oldFact.outcome(), UUID.randomUUID(),
                oldFact.policyVersion(), databaseNow.plus(Duration.ofDays(1)));
        var previousWriter = new ExecutionAuditServiceImpl(new JdbcExecutionAuditRepository(sql), manager,
                Clock.fixed(databaseNow.minus(Duration.ofDays(2)), ZoneOffset.UTC));
        retainedFromV178 = transaction.execute(status -> previousWriter.record(retainedFact));
        Flyway.configure().dataSource(pool).locations("classpath:db/migration").load().migrate();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM users WHERE username = 'audit-existing-user'",
                Integer.class)).isOne();
        sql.execute("CREATE TABLE audit_fixture_action (id INT PRIMARY KEY, marker INT NOT NULL)");
        sql.execute("CREATE TABLE audit_fixture_rejection (fact_id BINARY(16) PRIMARY KEY)");
        sql.execute("""
                CREATE TRIGGER reject_audit_delivery BEFORE INSERT ON execution_audit_delivery FOR EACH ROW
                BEGIN
                    IF EXISTS (SELECT 1 FROM audit_fixture_rejection WHERE fact_id = NEW.fact_id)
                      AND EXISTS (SELECT 1 FROM execution_audit_fact WHERE fact_id = NEW.fact_id) THEN
                        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'private-audit-canary';
                    END IF;
                END
                """);
    }

    @BeforeEach
    void setup() {
        metrics = new SimpleMeterRegistry();
        repository = new JdbcExecutionAuditRepository(sql);
        audit = new ExecutionAuditServiceImpl(repository, manager, clock);
    }

    @AfterEach
    void close() {
        metrics.close();
        sql.update("DELETE FROM audit_fixture_action");
    }

    @AfterAll
    static void cleanup() {
        if (pool != null) pool.close();
        if (database != null) admin.execute("DROP DATABASE " + database);
    }

    @Test
    void failedOutboxInsertRollsBackEvidenceAndTheActualBusinessWrite() {
        Fact fact = fact(Operation.CORRECT_GRADE);
        sql.update("INSERT INTO audit_fixture_rejection VALUES (UUID_TO_BIN(?))", fact.id().toString());
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            sql.update("INSERT INTO audit_fixture_action VALUES (1, 80)");
            assertThatThrownBy(() -> audit.record(fact))
                    .isInstanceOfSatisfying(ExecutionAuditException.class, failure -> {
                        assertThat(failure.reason()).isEqualTo(Reason.UNAVAILABLE);
                        assertThat(failure).hasNoCause().hasMessageNotContaining("private-audit-canary");
                    });
        })).isInstanceOf(UnexpectedRollbackException.class);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM audit_fixture_action", Integer.class)).isZero();
        assertThat(repository.evidence(fact.id())).isEmpty();
        assertThat(countDelivery(fact.id())).isZero();

        sql.update("DELETE FROM audit_fixture_rejection WHERE fact_id = UUID_TO_BIN(?)", fact.id().toString());
        var receipt = transaction.execute(status -> {
            sql.update("INSERT INTO audit_fixture_action VALUES (1, 80)");
            return audit.record(fact);
        });
        clock.advance(Duration.ofSeconds(4));
        assertThat(record(fact)).isEqualTo(receipt);
        assertThat(sql.queryForObject("SELECT marker FROM audit_fixture_action WHERE id = 1", Integer.class)).isEqualTo(80);
        assertThat(countDelivery(fact.id())).isOne();
        var conflict = new Fact(fact.id(), scope, operator, fact.purpose(), fact.resource(), UUID.randomUUID(),
                fact.operation(), fact.outcome(), fact.correlationId(), fact.policyVersion(), fact.retainedUntil());
        assertReason(() -> record(conflict), Reason.CONFLICT);
        assertThat(repository.evidence(fact.id())).contains(receipt);
    }

    @Test
    void callerRollbackRemovesBothRowsAndIncompatibleTransactionsCannotRecord() {
        Fact fact = fact(Operation.RELEASE_RESULT);
        assertReason(() -> audit.record(fact), Reason.INCOMPATIBLE_TRANSACTION);
        var repeatableRead = new TransactionTemplate(manager);
        repeatableRead.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertReason(() -> repeatableRead.execute(status -> audit.record(fact)), Reason.INCOMPATIBLE_TRANSACTION);
        transaction.executeWithoutResult(status -> {
            assertThat(audit.record(fact).fact()).isEqualTo(fact);
            assertThat(countDelivery(fact.id())).isOne();
            status.setRollbackOnly();
        });
        assertThat(repository.evidence(fact.id())).isEmpty();
        assertThat(countDelivery(fact.id())).isZero();
    }

    @Test
    void anIncompatibleCallerCannotCommitAfterCatchingTheMandatoryAuditFailure() {
        Fact fact = fact(Operation.CORRECT_GRADE);
        var repeatableRead = new TransactionTemplate(manager);
        repeatableRead.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        var rollbackOnly = new AtomicBoolean();
        Throwable completion = catchThrowable(() -> repeatableRead.executeWithoutResult(status -> {
            sql.update("INSERT INTO audit_fixture_action VALUES (1, 80)");
            assertReason(() -> audit.record(fact), Reason.INCOMPATIBLE_TRANSACTION);
            rollbackOnly.set(status.isRollbackOnly());
        }));
        var committed = sql.queryForList("SELECT marker FROM audit_fixture_action", Integer.class);
        org.assertj.core.api.SoftAssertions.assertSoftly(check -> {
            check.assertThat(rollbackOnly.get()).isTrue();
            check.assertThat(completion).isInstanceOf(UnexpectedRollbackException.class);
            check.assertThat(committed).isEmpty();
            check.assertThat(repository.evidence(fact.id())).isEmpty();
            check.assertThat(countDelivery(fact.id())).isZero();
        });
    }

    @Test
    void theDatabaseRejectsEditsToCommittedFactsAndExactReplayKeepsTheOriginalEvidence() {
        Fact fact = evidenceFromV177.fact();
        assertThatThrownBy(() -> sql.update("""
                UPDATE execution_audit_fact SET actor_id = UUID_TO_BIN(?), purpose = 'GOVERNANCE'
                WHERE fact_id = UUID_TO_BIN(?)
                """, UUID.randomUUID().toString(), fact.id().toString()))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> sql.update("""
                UPDATE execution_audit_fact SET purpose = LOWER(purpose) WHERE fact_id = UUID_TO_BIN(?)
                """, fact.id().toString())).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(repository.evidence(fact.id())).contains(evidenceFromV177);
        clock.advance(Duration.ofSeconds(1));
        assertThat(record(fact)).isEqualTo(evidenceFromV177);
        assertThat(countDelivery(fact.id())).isOne();
    }

    @Test
    void retainedEvidenceCannotBeDeletedAndExpiredEvidenceCanBeCleanedUp() throws SQLException {
        Instant databaseNow = sql.queryForObject("SELECT UTC_TIMESTAMP(6)", LocalDateTime.class)
                .toInstant(ZoneOffset.UTC);
        clock.set(databaseNow.minus(Duration.ofDays(2)));
        Fact retained = retainedFromV178.fact();
        Fact expired = factRetainedUntil(databaseNow.minus(Duration.ofDays(1)));
        record(expired);

        assertThatThrownBy(() -> sql.update("DELETE FROM execution_audit_fact WHERE fact_id = UUID_TO_BIN(?)",
                retained.id().toString())).isInstanceOf(org.springframework.dao.DataAccessException.class)
                .hasMessageContaining("Execution audit fact is still retained");
        assertThatThrownBy(() -> sql.update("""
                REPLACE INTO execution_audit_fact
                SELECT fact_id, installation_id, organization_id, actor_id, 'GOVERNANCE', resource_type, resource_id,
                       operation, outcome, correlation_id, policy_version, recorded_at, retained_until
                FROM execution_audit_fact WHERE fact_id = UUID_TO_BIN(?)
                """, retained.id().toString())).isInstanceOf(org.springframework.dao.DataAccessException.class)
                .hasMessageContaining("Execution audit fact is still retained");
        assertRetainedInAnotherTimeZone(retained);
        assertThat(repository.evidence(retained.id())).contains(retainedFromV178);
        assertThat(countDelivery(retained.id())).isOne();

        assertThat(sql.update("DELETE FROM execution_audit_fact WHERE fact_id = UUID_TO_BIN(?)",
                expired.id().toString())).isOne();
        assertThat(repository.evidence(expired.id())).isEmpty();
        assertThat(countDelivery(expired.id())).isZero();
    }

    @Test
    void consequentialEvidenceRequiresAnExplicitActorInTheDomainAndStorage() {
        Fact fact = fact(Operation.REPAIR_EXECUTION);
        assertThatNullPointerException().isThrownBy(() -> new Fact(fact.id(), scope, null, fact.purpose(),
                fact.resource(), fact.resourceId(), fact.operation(), fact.outcome(), fact.correlationId(),
                fact.policyVersion(), fact.retainedUntil()));
        record(fact);
        assertThatThrownBy(() -> sql.update("""
                INSERT INTO execution_audit_fact
                    (fact_id, installation_id, organization_id, actor_id, purpose, resource_type, resource_id,
                     operation, outcome, correlation_id, policy_version, recorded_at, retained_until)
                SELECT UUID_TO_BIN(UUID()), installation_id, organization_id, NULL, purpose, resource_type, resource_id,
                       operation, outcome, correlation_id, policy_version, recorded_at, retained_until
                FROM execution_audit_fact WHERE fact_id = UUID_TO_BIN(?)
                """, fact.id().toString())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(repository.evidence(fact.id()).orElseThrow().fact().actorId()).isEqualTo(operator);
    }

    @Test
    void unrelatedFactCommitsWhileAnotherWriterHoldsItsTransaction() throws Exception {
        Fact first = fact(Operation.RELEASE_RESULT);
        Fact second = fact(Operation.CORRECT_GRADE);
        var reached = new CountDownLatch(1);
        var allowCommit = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var blocked = workers.submit(() -> transaction.execute(status -> {
                audit.record(first);
                reached.countDown();
                await(allowCommit);
                return null;
            }));
            await(reached);
            assertThat(workers.submit(() -> record(second)).get(10, TimeUnit.SECONDS).fact()).isEqualTo(second);
            assertThat(repository.evidence(first.id())).isEmpty();
            assertThat(repository.evidence(second.id())).isPresent();
            allowCommit.countDown();
            blocked.get(10, TimeUnit.SECONDS);
            assertThat(repository.evidence(first.id())).isPresent();
        } finally {
            allowCommit.countDown();
            workers.shutdownNow();
        }
    }

    @Test
    void exemptReadsStillSucceedWhenEvidenceCannotBeWrittenAndRequiredReadsReturnNoPayload() {
        for (var operation : List.of(Operation.PERSONAL_RESULT_READ, Operation.REPORT_EXPORT, Operation.PROTECTED_INVESTIGATION)) {
            Fact fact = fact(operation);
            sql.update("INSERT INTO audit_fixture_rejection VALUES (UUID_TO_BIN(?))", fact.id().toString());
            AtomicInteger read = new AtomicInteger();
            assertReason(() -> audit.read(operation, read::incrementAndGet, () -> fact), Reason.UNAVAILABLE);
            assertThat(read).hasValue(1);
            assertThat(repository.evidence(fact.id())).isEmpty();
        }
        for (var operation : List.of(Operation.OWN_RESULT_READ, Operation.AGGREGATE_READ, Operation.PUBLIC_VERIFICATION)) {
            assertThat(audit.read(operation, () -> "authorized view", () -> {
                throw new AssertionError("An exempt view has no mandatory audit write");
            })).isEqualTo("authorized view");
        }
    }

    @Test
    void accommodationDenialsAreExportableButCannotAuthorizeAProjection() {
        var denied = new Fact(UUID.randomUUID(), scope, operator, Purpose.GOVERNANCE, Resource.ASSIGNMENT,
                UUID.randomUUID(), Operation.READ_ACCOMMODATION, Outcome.DENIED, UUID.randomUUID(), 1,
                NOW.plus(Duration.ofDays(90)));
        assertReason(() -> audit.read(denied.operation(), () -> "protected", () -> denied), Reason.DENIED);
        assertThat(repository.evidence(denied.id())).isEmpty();
        assertThatThrownBy(() -> new Fact(denied.id(), scope, operator, denied.purpose(), Resource.ACCOMMODATION,
                denied.resourceId(), denied.operation(), Outcome.DENIED, denied.correlationId(), 1, denied.retainedUntil()))
                .isInstanceOf(IllegalArgumentException.class);
        for (var operation : List.of(Operation.PROTECTED_INVESTIGATION, Operation.CHANGE_ACCOMMODATION)) {
            assertThatThrownBy(() -> new Fact(denied.id(), scope, operator, denied.purpose(), denied.resource(),
                    denied.resourceId(), operation, Outcome.DENIED, denied.correlationId(), 1, denied.retainedUntil()))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        record(denied);
        var received = new AtomicReference<Fact>();
        var sink = sink(evidence -> {
            received.set(evidence.fact());
            return ExportResult.DELIVERED;
        });
        exporter(sink).poll();
        assertThat(received.get()).isEqualTo(denied);
        assertStatus(sink, denied, DELIVERED, null);
    }

    @Test
    void temporaryFailureSurvivesRestartAndRetriesRespectExactScheduleAlertAndCutoff() {
        Fact fact = fact(Operation.CORRECT_GRADE);
        record(fact);
        var calls = new AtomicInteger();
        var sink = sink(evidence -> {
            calls.incrementAndGet();
            assertThat(evidence.fact()).isEqualTo(fact);
            return TEMPORARY_FAILURE;
        });
        exporter(sink).poll();
        assertStatus(sink, fact, PENDING, NOW.plusSeconds(60));
        clock.set(NOW.plusSeconds(59));
        exporter(sink).poll();
        assertThat(calls).hasValue(1);
        clock.set(NOW.plusSeconds(60));
        exporter(sink).poll();
        assertStatus(sink, fact, PENDING, NOW.plus(Duration.ofMinutes(6)));
        clock.set(NOW.plus(Duration.ofMinutes(6)));
        exporter(sink).poll();
        assertStatus(sink, fact, PENDING, NOW.plus(Duration.ofMinutes(21)));
        clock.set(NOW.plus(Duration.ofMinutes(15)).minusNanos(1_000));
        exporter(sink).poll();
        assertThat(incidents()).isZero();
        clock.advance(Duration.ofNanos(1_000));
        exporter(sink).poll();
        exporter(sink).poll();
        assertThat(incidents()).isEqualTo(1);
        clock.set(NOW.plus(Duration.ofMinutes(21)));
        exporter(sink).poll();
        assertStatus(sink, fact, PENDING, NOW.plus(Duration.ofMinutes(81)));
        clock.set(NOW.plus(Duration.ofMinutes(81)));
        exporter(sink).poll();
        assertStatus(sink, fact, PENDING, NOW.plus(Duration.ofMinutes(141)));
        int beforeDeadline = calls.get();
        clock.set(NOW.plus(Duration.ofDays(7)));
        exporter(sink).poll();
        assertStatus(sink, fact, EXHAUSTED, null);
        assertThat(calls).hasValue(beforeDeadline);
        assertThat(repository.evidence(fact.id())).isPresent();
    }

    @Test
    void aBatchThatFinishesAllLateDeliveriesStillRecordsOneIncident() {
        var queued = new ArrayList<Fact>();
        for (int index = 0; index < 16; index++) {
            Fact fact = fact(Operation.CORRECT_GRADE);
            record(fact);
            queued.add(fact);
        }
        var delivered = new ArrayList<UUID>();
        var longestWait = new AtomicReference<>(Duration.ZERO);
        var sink = sink(evidence -> {
            delivered.add(evidence.fact().id());
            longestWait.set(Duration.between(evidence.recordedAt(), clock.instant()));
            clock.advance(Duration.ofSeconds(70));
            return ExportResult.DELIVERED;
        });
        var worker = exporter(sink);
        worker.poll();
        worker.poll();

        assertThat(delivered).containsExactlyInAnyOrderElementsOf(queued.stream().map(Fact::id).toList());
        assertThat(longestWait.get()).isEqualTo(Duration.ofSeconds(1_050));
        assertThat(queued).allSatisfy(fact -> assertStatus(sink, fact, DELIVERED, null));
        assertThat(incidents()).isEqualTo(1);
        assertThat(metrics.get("attempt.audit.export.lagging").gauge().value()).isZero();
    }

    @Test
    void lagMonitoringCommitsAnIncidentWhileAWorkerIsStillWaitingOnTheSink() throws Exception {
        Fact fact = fact(Operation.CORRECT_GRADE);
        record(fact);
        var enteredSink = new CountDownLatch(1);
        var releaseSink = new CountDownLatch(1);
        var worker = exporter(sink(evidence -> {
            assertThat(evidence.fact()).isEqualTo(fact);
            enteredSink.countDown();
            await(releaseSink);
            return ExportResult.DELIVERED;
        }));
        var thread = Executors.newSingleThreadExecutor();
        try {
            var sending = thread.submit(worker::poll);
            await(enteredSink);
            clock.set(NOW.plus(Duration.ofMinutes(15)).minusNanos(1_000));
            worker.monitorLag();
            assertThat(incidents()).isZero();
            clock.advance(Duration.ofNanos(1_000));
            worker.monitorLag();
            worker.monitorLag();
            assertThat(incidents()).isEqualTo(1);
            assertThat(metrics.get("attempt.audit.export.lagging").gauge().value()).isEqualTo(1);
            assertThat(sql.queryForObject("""
                    SELECT opened_at FROM execution_audit_export_incident WHERE installation_id = UUID_TO_BIN(?)
                    """, LocalDateTime.class, installation.toString()).toInstant(ZoneOffset.UTC)).isEqualTo(clock.instant());
            assertThat(sending.isDone()).isFalse();
            releaseSink.countDown();
            sending.get(10, TimeUnit.SECONDS);
            worker.monitorLag();
            assertThat(worker.status(fact.id(), scope).state()).isEqualTo(DELIVERED);
            assertThat(incidents()).isEqualTo(1);
            assertThat(metrics.get("attempt.audit.export.lagging").gauge().value()).isZero();
        } finally {
            releaseSink.countDown();
            thread.shutdownNow();
        }
    }

    @Test
    void quarantinedAndCorruptFactsLeaveAVisibleGapWhileLaterFactsReachTheSink() {
        Fact poison = fact(Operation.CORRECT_GRADE);
        record(poison);
        clock.advance(Duration.ofSeconds(1));
        Fact corrupt = fact(Operation.RELEASE_RESULT);
        sql.update("""
                INSERT INTO execution_audit_fact
                    (fact_id, installation_id, organization_id, actor_id, purpose, resource_type, resource_id,
                     operation, outcome, correlation_id, policy_version, recorded_at, retained_until)
                SELECT UUID_TO_BIN(?), installation_id, organization_id, actor_id, 'UNKNOWN', resource_type, resource_id,
                       operation, outcome, correlation_id, policy_version, ?, retained_until
                FROM execution_audit_fact WHERE fact_id = UUID_TO_BIN(?)
                """, corrupt.id().toString(), Timestamp.from(clock.instant()), poison.id().toString());
        sql.update("""
                INSERT INTO execution_audit_delivery (fact_id, installation_id, queued_at, available_at)
                SELECT fact_id, installation_id, recorded_at, recorded_at FROM execution_audit_fact WHERE fact_id = UUID_TO_BIN(?)
                """, corrupt.id().toString());
        clock.advance(Duration.ofSeconds(1));
        Fact next = fact(Operation.RELEASE_RESULT);
        record(next);
        var delivered = ConcurrentHashMap.<UUID>newKeySet();
        var sink = sink(evidence -> {
            if (evidence.fact().id().equals(poison.id())) return UNEXPORTABLE;
            delivered.add(evidence.fact().id());
            return ExportResult.DELIVERED;
        });
        exporter(sink).poll();
        assertStatus(sink, poison, QUARANTINED, null);
        assertStatus(sink, next, DeliveryState.DELIVERED, null);
        assertStatus(sink, corrupt, QUARANTINED, null);
        var wrongScope = new Scope(installation, UUID.randomUUID());
        grant.set(wrongScope);
        assertReason(() -> exporter(sink).status(corrupt.id(), wrongScope), Reason.DENIED);
        assertReason(() -> exporter(sink).status(UUID.randomUUID(), wrongScope), Reason.DENIED);
        assertThat(repository.evidence(poison.id())).isPresent();
        assertThat(delivered).containsExactly(next.id());
    }

    @Test
    void manualExportRequiresCurrentDedicatedScopeAndOnlyQueuesRetainedExhaustedEvidence() {
        Fact fact = fact(Operation.CORRECT_GRADE);
        record(fact);
        var unavailable = sink(evidence -> TEMPORARY_FAILURE);
        var command = new ManualExport(UUID.randomUUID(), fact.id(), scope);
        assertReason(() -> exporter(unavailable).requestManualExport(command), Reason.DENIED);
        exporter(unavailable).poll();
        clock.set(NOW.plus(Duration.ofDays(7)));
        exporter(unavailable).poll();

        var wrongScope = new Scope(installation, UUID.randomUUID());
        grant.set(wrongScope);
        assertReason(() -> exporter(unavailable).requestManualExport(command), Reason.DENIED);
        assertReason(() -> exporter(unavailable).requestManualExport(new ManualExport(command.commandId(),
                fact.id(), wrongScope)), Reason.DENIED);
        grant.set(scope);
        var receipt = exporter(unavailable).requestManualExport(command);
        assertThat(receipt.operatorId()).isEqualTo(operator);
        assertThat(exporter(unavailable).requestManualExport(command)).isEqualTo(receipt);

        exporter(unavailable).poll();
        assertStatus(unavailable, fact, EXHAUSTED, null);
        assertThat(exporter(unavailable).requestManualExport(command)).isEqualTo(receipt);
        var newRequest = new ManualExport(UUID.randomUUID(), fact.id(), scope);
        exporter(unavailable).requestManualExport(newRequest);
        var available = sink(evidence -> {
            assertThat(evidence.fact().id()).isEqualTo(fact.id());
            return ExportResult.DELIVERED;
        });
        exporter(available).poll();
        assertStatus(available, fact, DeliveryState.DELIVERED, null);
        assertThat(sql.queryForList("SELECT delivery_outcome FROM execution_audit_manual_export "
                + "WHERE fact_id = UUID_TO_BIN(?) ORDER BY delivery_outcome", String.class, fact.id().toString()))
                .containsExactly("DELIVERED", "TEMPORARY_FAILURE");
        assertThat(countDelivery(fact.id())).isOne();
        clock.set(fact.retainedUntil());
        assertReason(() -> exporter(available).requestManualExport(command), Reason.DENIED);
    }

    @Test
    void manualExportLagStartsAtTheRequestAndAlertsOnceWhileTheDeliveryIsBusy() throws Exception {
        Fact fact = fact(Operation.CORRECT_GRADE);
        record(fact);
        var sink = sink(evidence -> TEMPORARY_FAILURE);
        exporter(sink).poll();
        clock.set(NOW.plus(Duration.ofDays(7)));
        exporter(sink).poll();
        assertStatus(sink, fact, EXHAUSTED, null);
        exporter(sink).poll();
        double previousIncidents = incidents();

        var command = new ManualExport(UUID.randomUUID(), fact.id(), scope);
        var receipt = exporter(sink).requestManualExport(command);
        var locked = new CountDownLatch(1);
        var unlock = new CountDownLatch(1);
        var worker = Executors.newSingleThreadExecutor();
        try {
            var busy = worker.submit(() -> transaction.executeWithoutResult(status -> {
                assertThat(repository.lockDelivery(fact.id()).orElseThrow().state()).isEqualTo(MANUAL);
                locked.countDown();
                await(unlock);
            }));
            await(locked);
            exporter(sink).poll();
            assertThat(incidents()).isEqualTo(previousIncidents);
            clock.set(receipt.requestedAt().plus(Duration.ofMinutes(15)).minusNanos(1_000));
            exporter(sink).poll();
            assertThat(incidents()).isEqualTo(previousIncidents);
            clock.advance(Duration.ofNanos(1_000));
            exporter(sink).poll();
            exporter(sink).poll();
            assertThat(incidents()).isEqualTo(previousIncidents + 1);
            unlock.countDown();
            busy.get(10, TimeUnit.SECONDS);
        } finally {
            unlock.countDown();
            worker.shutdownNow();
        }

        var available = sink(evidence -> ExportResult.DELIVERED);
        exporter(available).poll();
        exporter(available).poll();
        assertStatus(available, fact, DELIVERED, null);
        assertThat(sql.queryForObject("""
                SELECT opened_at IS NOT NULL FROM execution_audit_export_incident
                WHERE installation_id = UUID_TO_BIN(?)
                """, Boolean.class, installation.toString())).isFalse();
    }

    @Test
    void aBusyDeliveryDoesNotBlockTheNextFactAndAnOldClaimCannotOverwriteItsReplacement() throws Exception {
        Fact first = fact(Operation.RELEASE_RESULT);
        record(first);
        clock.advance(Duration.ofSeconds(1));
        Fact second = fact(Operation.RELEASE_RESULT);
        record(second);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var accepted = new ConcurrentHashMap<UUID, Integer>();
        var sink = sink(evidence -> {
            accepted.merge(evidence.fact().id(), 1, Integer::sum);
            return ExportResult.DELIVERED;
        });
        var oldSink = sink(evidence -> {
            assertThat(evidence.fact().id()).isEqualTo(first.id());
            started.countDown();
            await(release);
            return TEMPORARY_FAILURE;
        });
        var workers = Executors.newFixedThreadPool(2);
        try {
            var old = workers.submit(() -> exporter(oldSink).poll());
            await(started);
            workers.submit(() -> exporter(sink).poll()).get(10, TimeUnit.SECONDS);
            assertStatus(sink, second, DeliveryState.DELIVERED, null);
            assertThat(accepted).containsOnlyKeys(second.id());
            clock.advance(Duration.ofMinutes(2));
            workers.submit(() -> exporter(sink).poll()).get(10, TimeUnit.SECONDS);
            assertStatus(sink, first, DeliveryState.DELIVERED, null);
            release.countDown();
            old.get(10, TimeUnit.SECONDS);
            assertStatus(sink, first, DeliveryState.DELIVERED, null);
            assertThat(accepted).isEqualTo(Map.of(first.id(), 1, second.id(), 1));
        } finally {
            release.countDown();
            workers.shutdownNow();
        }
    }

    @Test
    void theSourceCutoffIsExclusiveEvenWhenAClaimIsAlreadyDue() {
        Fact template = fact(Operation.CORRECT_GRADE);
        var fact = new Fact(template.id(), scope, operator, template.purpose(), template.resource(),
                template.resourceId(), template.operation(), template.outcome(), template.correlationId(),
                template.policyVersion(), NOW.plusSeconds(30));
        record(fact);
        clock.set(fact.retainedUntil());
        var sink = sink(evidence -> {
            throw new AssertionError("Expired evidence must not reach the sink");
        });
        exporter(sink).poll();
        assertThat(sql.queryForObject("SELECT state FROM execution_audit_delivery WHERE fact_id = UUID_TO_BIN(?)",
                String.class, fact.id().toString())).isEqualTo("SOURCE_EXPIRED");
        assertReason(() -> exporter(sink).status(fact.id(), scope), Reason.DENIED);
        assertReason(() -> exporter(sink).requestManualExport(new ManualExport(UUID.randomUUID(), fact.id(), scope)),
                Reason.DENIED);
    }

    @Test
    void lostDeliveryAcknowledgementRetriesTheSameIdentityWithoutAnotherBusinessEffect() {
        Fact fact = fact(Operation.CORRECT_GRADE);
        transaction.executeWithoutResult(status -> {
            sql.update("INSERT INTO audit_fixture_action VALUES (1, 80)");
            audit.record(fact);
        });
        var attempts = new AtomicInteger();
        var accepted = ConcurrentHashMap.<UUID>newKeySet();
        var sink = sink(evidence -> {
            assertThat(evidence.fact()).isEqualTo(fact);
            accepted.add(evidence.fact().id());
            if (attempts.incrementAndGet() == 1) throw new IllegalStateException("unconfirmed acknowledgement");
            return ExportResult.DELIVERED;
        });
        exporter(sink).poll();
        assertStatus(sink, fact, PENDING, NOW.plusSeconds(60));
        clock.advance(Duration.ofMinutes(1));
        exporter(sink).poll();
        assertStatus(sink, fact, DeliveryState.DELIVERED, null);
        assertThat(attempts).hasValue(2);
        assertThat(accepted).containsExactly(fact.id());
        assertThat(sql.queryForList("SELECT marker FROM audit_fixture_action", Integer.class)).containsExactly(80);
    }

    @Test
    void actualRepositoryWritesAndReadsDoNotLogIdentifiersAtTrace() {
        Fact fact = fact(Operation.PROTECTED_INVESTIGATION);
        var jdbc = (Logger) LoggerFactory.getLogger("org.springframework.jdbc.core");
        Level previous = jdbc.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        jdbc.addAppender(appender);
        jdbc.setLevel(Level.TRACE);
        try {
            audit.read(fact.operation(), () -> "redacted result", () -> fact);
        } finally {
            jdbc.setLevel(previous);
            jdbc.detachAppender(appender);
            appender.stop();
        }
        var messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(messages).anyMatch(message -> message.contains("INSERT INTO execution_audit_fact"));
        assertThat(messages).allSatisfy(message -> assertThat(message)
                .doesNotContain(fact.id().toString(), fact.actorId().toString(), fact.resourceId().toString(),
                        fact.correlationId().toString(), "redacted result"));
    }

    @Test
    void bothProtectedReadCallbacksAreSanitizedBeforeSpringLogsTheRollback() {
        Fact fact = fact(Operation.PROTECTED_INVESTIGATION);
        String[] markers = {"private-read-message-canary", "private-read-cause-canary", "private-read-suppressed-canary"};
        var failure = new IllegalStateException(markers[0], new IllegalArgumentException(markers[1]));
        failure.addSuppressed(new IllegalArgumentException(markers[2]));
        var logger = (Logger) LoggerFactory.getLogger(TransactionTemplate.class);
        Level previous = logger.getLevel();
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
        var reached = new AtomicInteger();
        try {
            var fromRead = catchThrowable(() -> audit.read(fact.operation(), () -> {
                reached.incrementAndGet();
                throw failure;
            }, () -> fact));
            var fromEvidence = catchThrowable(() -> audit.read(fact.operation(), () -> "protected view", () -> {
                reached.incrementAndGet();
                throw failure;
            }));
            assertThat(reached).hasValue(2);
            var logged = appender.list.stream().filter(event -> event.getThrowableProxy() != null).toList();
            assertThat(logged).hasSize(2).allSatisfy(event -> {
                assertThat(event.getLoggerName()).isEqualTo(TransactionTemplate.class.getName());
                assertThat(ThrowableProxyUtil.asString(event.getThrowableProxy())).doesNotContain(markers);
            });
            assertThat(List.of(fromRead, fromEvidence)).allSatisfy(error ->
                    assertThat(error).isInstanceOfSatisfying(ExecutionAuditException.class, safe -> {
                        assertThat(safe.reason()).isEqualTo(Reason.UNAVAILABLE);
                        assertThat(safe).hasNoCause().hasNoSuppressedExceptions();
                    }));
            assertThat(repository.evidence(fact.id())).isEmpty();
        } finally {
            logger.setLevel(previous);
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void projectPermissionDenialsStayDeniedAtBothAuditBoundaries() {
        Fact read = fact(Operation.PROTECTED_INVESTIGATION);
        var forbidden = new ForbiddenException("private-auth-message", new IllegalStateException("private-auth-cause"));
        forbidden.addSuppressed(new IllegalArgumentException("private-auth-suppressed"));
        var evidenceResolved = new AtomicBoolean();
        assertThatThrownBy(() -> audit.read(read.operation(), () -> { throw forbidden; }, () -> {
            evidenceResolved.set(true);
            return read;
        })).isInstanceOfSatisfying(ExecutionAuditException.class, safe -> {
            assertThat(safe.reason()).isEqualTo(Reason.DENIED);
            assertThat(safe).hasMessageNotContaining("private-auth").hasNoCause().hasNoSuppressedExceptions();
        });
        assertThat(evidenceResolved.get()).isFalse();
        assertThat(repository.evidence(read.id())).isEmpty();

        Fact retained = fact(Operation.CORRECT_GRADE);
        record(retained);
        var permissionChecks = new AtomicInteger();
        var worker = new ExecutionAuditExportServiceImpl(repository, manager, clock, List.of(),
                List.of(requested -> {
                    permissionChecks.incrementAndGet();
                    throw forbidden;
                }), metrics);
        assertReason(() -> worker.status(retained.id(), scope), Reason.DENIED);
        assertReason(() -> worker.requestManualExport(new ManualExport(UUID.randomUUID(), retained.id(), scope)),
                Reason.DENIED);
        assertThat(permissionChecks).hasValue(2);
        assertThat(countDelivery(retained.id())).isOne();
    }

    private void assertRetainedInAnotherTimeZone(Fact retained) throws SQLException {
        try (var connection = pool.getConnection();
             var settings = connection.createStatement();
             var zone = settings.executeQuery("SELECT @@session.time_zone")) {
            assertThat(zone.next()).isTrue();
            String originalZone = zone.getString(1);
            try (var setZone = connection.prepareStatement("SET SESSION time_zone = ?");
                 var setTime = connection.prepareStatement("SET timestamp = ?");
                 var delete = connection.prepareStatement("DELETE FROM execution_audit_fact WHERE fact_id = UUID_TO_BIN(?)")) {
                try {
                    setZone.setString(1, "-08:00");
                    setZone.execute();
                    setTime.setLong(1, retained.retainedUntil().plusSeconds(1).getEpochSecond());
                    setTime.execute();
                    delete.setString(1, retained.id().toString());
                    assertThatThrownBy(delete::executeUpdate).isInstanceOf(SQLException.class)
                            .hasMessageContaining("Execution audit fact is still retained");
                    try (var after = settings.executeQuery("SELECT @@session.time_zone")) {
                        assertThat(after.next()).isTrue();
                        assertThat(after.getString(1)).isEqualTo("-08:00");
                    }
                } finally {
                    settings.execute("SET timestamp = DEFAULT");
                    setZone.setString(1, originalZone);
                    setZone.execute();
                }
            }
        }
    }

    private Fact factRetainedUntil(Instant expiresAt) {
        return new Fact(UUID.randomUUID(), scope, operator, Purpose.OPERATIONS, Resource.RESULT,
                UUID.randomUUID(), Operation.CORRECT_GRADE, Outcome.APPLIED, UUID.randomUUID(), 1, expiresAt);
    }

    private Fact fact(Operation operation) {
        return new Fact(UUID.randomUUID(), scope, operator, Purpose.DISPUTE, Resource.RESULT,
                UUID.randomUUID(), operation, operation.isRead() ? Outcome.ACCESSED : Outcome.APPLIED,
                UUID.randomUUID(), 1, NOW.plus(Duration.ofDays(90)));
    }

    private Evidence record(Fact fact) {
        return transaction.execute(status -> audit.record(fact));
    }

    private int countDelivery(UUID id) {
        return sql.queryForObject("SELECT COUNT(*) FROM execution_audit_delivery WHERE fact_id = UUID_TO_BIN(?)",
                Integer.class, id.toString());
    }

    private ExecutionAuditExportServiceImpl exporter(ExecutionAuditSink sink) {
        ExecutionAuditExportAuthority authority = requested -> Optional.ofNullable(grant.get())
                .filter(requested::equals).map(ignored -> operator);
        return new ExecutionAuditExportServiceImpl(repository, manager, clock, List.of(sink), List.of(authority), metrics);
    }

    private ExecutionAuditSink sink(Function<Evidence, ExportResult> action) {
        return new ExecutionAuditSink() {
            @Override public UUID installationId() { return installation; }
            @Override public ExportResult deliver(Evidence evidence) {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                return action.apply(evidence);
            }
        };
    }

    private double incidents() {
        var counter = metrics.find("attempt.audit.export").tag("outcome", "lag_incident").counter();
        return counter == null ? 0 : counter.count();
    }

    private void assertStatus(ExecutionAuditSink sink, Fact fact, DeliveryState state, Instant due) {
        assertThat(exporter(sink).status(fact.id(), scope)).isEqualTo(new ExportStatus(state, due));
    }

    private static void assertReason(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation, Reason reason) {
        assertThatThrownBy(operation).isInstanceOfSatisfying(ExecutionAuditException.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    private static final class AdjustableClock extends Clock {
        private final AtomicReference<Instant> time = new AtomicReference<>(NOW);

        void set(Instant at) { time.set(at); }
        void advance(Duration duration) { time.updateAndGet(at -> at.plus(duration)); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        @Override public Instant instant() { return time.get(); }
    }
}
