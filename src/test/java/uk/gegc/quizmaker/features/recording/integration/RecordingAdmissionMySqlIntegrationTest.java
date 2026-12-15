package uk.gegc.quizmaker.features.recording.integration;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.ai.application.AiQuizGenerationService;
import uk.gegc.quizmaker.features.billing.application.TranscriptionBillingService;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService;
import uk.gegc.quizmaker.features.recording.application.*;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.*;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Fact;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Outcome;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Scope;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Source;
import uk.gegc.quizmaker.features.recording.application.impl.RecordingCleanupServiceImpl;
import uk.gegc.quizmaker.features.recording.config.RecordingAdmissionProperties;
import uk.gegc.quizmaker.features.recording.infra.repository.JdbcRecordingSourceRepository;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verifyNoInteractions;
import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.*;
import static uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Outcome.*;

@SpringBootTest(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
        "stripe.price-small=", "stripe.price-medium=", "stripe.price-large="})
@Tag("db-serial")
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(RecordingAdmissionMySqlIntegrationTest.Config.class)
@TestExecutionListeners(listeners = RecordingAdmissionMySqlIntegrationTest.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class RecordingAdmissionMySqlIntegrationTest {
    private static final String CATALOG = "recording_" + UUID.randomUUID().toString().replace("-", "");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
    private static final String ADMIN = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
    private static final String PASSWORD = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
    private static final Instant START = Instant.parse("2026-12-14T14:00:00.123456789Z");
    private static final Instant EXPIRY = START.plusSeconds(86400);

    private static final Scope PERSONAL = new Scope(UUID.randomUUID(), null);
    private static final byte[] BODY = "private-lecture".getBytes(StandardCharsets.UTF_8);

    @Autowired JdbcTemplate sql;
    @Autowired PlatformTransactionManager manager;
    @Autowired UserDetailsService identities;
    @Autowired RecordingAdmissionService admissions;
    @Autowired RecordingCleanupService cleanup;
    @Autowired Fixture fixture;
    @Autowired ApplicationContext context;
    @Autowired MeterRegistry metrics;
    @MockitoBean MediaTranscriptionService transcription;
    @MockitoBean TranscriptionBillingService billing;
    @MockitoBean AiQuizGenerationService generation;
    @MockitoSpyBean JdbcRecordingSourceRepository rows;
    @MockitoSpyBean RecordingAdmissionProperties settings;
    @MockitoSpyBean(name = "clock") Clock clock;
    private Account anna;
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
        @Bean Fixture fixture() { return new Fixture(); }
    }

    record Account(UUID id, String name) { }

    @BeforeEach void prepare() {
        tx = new TransactionTemplate(manager);
        sql.update("DELETE FROM recording_sources");
        fixture.reset();
        time(START);
        anna = account();
        login(anna);
    }

    @AfterEach void clear() {
        SecurityContextHolder.clearContext();
        verifyNoInteractions(transcription, billing, generation);
        assertThat(fixture.busy).isEmpty();
        assertThat(observer().queryForObject("SELECT COUNT(*) FROM transcription_reservations", Integer.class)).isZero();
        assertThat(observer().queryForObject("SELECT COUNT(*) FROM token_transactions", Integer.class)).isZero();
    }

    private void time(Instant now) { doReturn(now).when(clock).instant(); }

    private Account account() {
        UUID id = UUID.randomUUID();
        String name = "author" + id.toString().substring(0, 12);
        sql.update("""
                INSERT INTO users(user_id, username, email, password, is_active, email_verified)
                VALUES(UUID_TO_BIN(?), ?, ?, UUID(), TRUE, TRUE)
                """, id.toString(), name, name + "@example.test");
        assertThat(sql.update("""
                INSERT INTO user_roles(user_id,role_id) SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name='ROLE_USER'
                """, id.toString())).isOne();
        return new Account(id, name);
    }

    private void login(Account account) {
        var principal = identities.loadUserByUsername(account.name);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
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


    static final class Fixture implements RecordingStorage, RecordingLifecycleAuthority, RecordingScopeAuthority {
        final Map<UUID, byte[]> objects = new ConcurrentHashMap<>();
        final Set<UUID> busy = ConcurrentHashMap.newKeySet();
        final Map<UUID, Fact> facts = new ConcurrentHashMap<>();
        final AtomicInteger deletes = new AtomicInteger();
        volatile Scope scope;
        volatile boolean refuseWrite;
        volatile boolean loseDeleteAck;
        volatile boolean failDelete;
        volatile Runnable beforeClose;
        volatile Runnable beforeOpen;

        void reset() {
            objects.clear();
            facts.clear();
            deletes.set(0);
            scope = PERSONAL;
            refuseWrite = loseDeleteAck = failDelete = false;
            beforeClose = () -> {};
            beforeOpen = () -> {};
        }

        @Override public Optional<Scope> lockCurrent(UUID authenticatedOwner) {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            return Optional.ofNullable(scope);
        }

        @Override public Fact lock(Source source) {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            return facts.get(source.recordingId());
        }

        @Override public Optional<Guard> tryAcquire(UUID revision) {
            outsideTransaction();
            if (!busy.add(revision)) return Optional.empty();
            return Optional.of(new Guard() {
                @Override public OutputStream create() throws IOException {
                    outsideTransaction();
                    if (refuseWrite) throw new IOException("private-object-key");
                    assertThat(objects.putIfAbsent(revision, new byte[0])).isNull();
                    return new ByteArrayOutputStream() {
                        @Override public void write(byte[] b, int off, int length) {
                            outsideTransaction();
                            super.write(b, off, length);
                        }

                        @Override public void close() {
                            outsideTransaction();
                            objects.put(revision, toByteArray());
                            beforeClose.run();
                        }
                    };
                }

                @Override public InputStream open() {
                    outsideTransaction();
                    beforeOpen.run();
                    return new ByteArrayInputStream(objects.get(revision));
                }

                @Override public void delete() throws IOException {
                    outsideTransaction();
                    if (failDelete) throw new IOException("private-object-key");
                    if (objects.remove(revision) != null) deletes.incrementAndGet();
                    if (loseDeleteAck) throw new IOException("private-deletion-result");
                }

                @Override public void close() {
                    outsideTransaction();
                    assertThat(busy.remove(revision)).isTrue();
                }
            });
        }

        private static void outsideTransaction() {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        }
    }

    private Receipt upload() { return upload(UUID.randomUUID()); }
    private Receipt upload(UUID command) { return admissions.admit(command, new ByteArrayInputStream(BODY)); }
    private UUID id(Receipt receipt) { return receipt.source().recordingId(); }

    private void stage(Receipt receipt, long version, Outcome outcome, boolean recovery, UUID transcript) {
        fixture.facts.put(id(receipt), new Fact(1, receipt.source(), version, outcome, recovery, transcript));
        tx.executeWithoutResult(status -> cleanup.synchronize(receipt.source()));
    }

    private int slots(Account account) {
        return observer().queryForObject("""
                SELECT COUNT(*) FROM recording_sources WHERE owner_id=UUID_TO_BIN(?)
                AND phase IN ('WRITING','PENDING','FAILED')
                """, Integer.class, account.id().toString());
    }

    private String stored(Receipt receipt) {
        return observer().queryForObject("""
                SELECT CONCAT(phase,':',stage_version,':',disposal) FROM recording_sources
                WHERE recording_id=UUID_TO_BIN(?)
                """, String.class, id(receipt).toString());
    }

    private static void denied(Failure reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable work) {
        assertThatThrownBy(work).isInstanceOfSatisfying(Rejected.class, error -> {
            assertThat(error.reason()).isEqualTo(reason);
            assertThat(error.getCause()).isNull();
            assertThat(error.getSuppressed()).isEmpty();
        });
    }

    @Test void replayChecksTheBodyBeforeQuotaAndNeverResurrectsAnExpiredUpload() {
        UUID command = UUID.randomUUID();
        Receipt first = upload(command);
        assertThat(first.source().ownerId()).isEqualTo(anna.id);
        assertThat(first.source().uploadedAt()).isEqualTo(START);
        assertThat(first.expiresAt()).isEqualTo(EXPIRY);
        assertThat(first.bytes()).isEqualTo(BODY.length);
        assertThat(admissions.available(id(first))).isEqualTo(first);
        upload();
        upload();
        assertThat(settings.maxUnconfirmed()).isEqualTo(3);
        denied(LIMIT, this::upload);
        assertThat(upload(command)).isEqualTo(first);
        byte[] changed = BODY.clone();
        changed[2]++;
        denied(CONFLICT, () -> admissions.admit(command, new ByteArrayInputStream(changed)));
        assertThat(slots(anna)).isEqualTo(3);
        assertThat(fixture.objects).hasSize(3);
        assertThat(fixture.objects.get(first.source().revisionId())).isEqualTo(BODY);
        time(EXPIRY.minusNanos(1));
        assertThat(admissions.available(id(first))).isEqualTo(first);
        time(EXPIRY);
        denied(EXPIRED, () -> admissions.available(id(first)));
        assertThat(upload()).isNotEqualTo(first);
        assertThat(cleanup.sweep(null, 10).deleted()).isZero(); // No stage evidence.
        assertThat(fixture.objects).hasSize(4);
        fixture.facts.put(id(first), new Fact(1, first.source(), 0, PENDING, false, null));
        time(EXPIRY.plusNanos(1));
        var restarted = context.getAutowireCapableBeanFactory().createBean(RecordingCleanupServiceImpl.class);
        assertThat(restarted.sweep(null, 10).deleted()).isOne();
        assertThat(fixture.objects).hasSize(3).doesNotContainKey(first.source().revisionId());
        assertThat(stored(first)).isEqualTo("PENDING:0:GONE");
        assertThat(upload(command)).isEqualTo(first);
        denied(EXPIRED, () -> admissions.available(id(first)));
        assertThat(fixture.objects).hasSize(3);
    }

    @Test void onlyDurableDeliveryAndCompletedRecoveryAllowExactGenerationDeletion() {
        Receipt receipt = upload();
        Receipt other = upload();
        UUID transcript = UUID.randomUUID();
        stage(receipt, 1, RUNNING, false, null);
        time(EXPIRY);
        stage(receipt, 2, UNKNOWN, true, null);
        assertThat(cleanup.sweep(null, 8).deleted()).isZero();
        stage(receipt, 3, DELIVERED, true, transcript);
        assertThat(cleanup.sweep(null, 8).deleted()).isZero();
        denied(CONFLICT, () -> stage(receipt, 4, CANCELLED, false, null));
        denied(CONFLICT, () -> stage(receipt, 4, DELIVERED, false, UUID.randomUUID()));
        assertThat(stored(receipt)).isEqualTo("DELIVERED:3:KEEP");
        stage(receipt, 4, DELIVERED, false, transcript);
        fixture.loseDeleteAck = true;
        assertThat(cleanup.sweep(null, 10).deleted()).isZero();
        assertThat(stored(receipt)).isEqualTo("DELIVERED:4:DELETE");
        fixture.loseDeleteAck = false;
        var restarted = context.getAutowireCapableBeanFactory().createBean(RecordingCleanupServiceImpl.class);
        assertThat(restarted.sweep(null, 10).deleted()).isOne();
        assertThat(restarted.sweep(null, 10).deleted()).isZero();
        assertThat(fixture.deletes).hasValue(1);
        assertThat(fixture.objects).containsOnlyKeys(other.source().revisionId());
        assertThat(observer().queryForObject("""
                SELECT BIN_TO_UUID(transcript_id) FROM recording_sources WHERE recording_id=UUID_TO_BIN(?)
                """, String.class, id(receipt).toString())).isEqualToIgnoringCase(transcript.toString());
    }

    @ParameterizedTest @EnumSource(value = Outcome.class, names = {"CANCELLED", "INVALID"})
    void terminalRejectionReleasesTheSlotAndProtectsRecovery(Outcome outcome) {
        Receipt receipt = upload();
        upload();
        upload();
        if (outcome == CANCELLED) stage(receipt, 1, RUNNING, false, null);
        stage(receipt, 2, outcome, true, null);
        denied(DENIED, () -> admissions.available(id(receipt)));
        assertThat(cleanup.sweep(null, 10).deleted()).isZero();
        assertThat(upload()).isNotNull();
        stage(receipt, 3, outcome, false, null);
        assertThat(cleanup.sweep(null, 10).deleted()).isOne();
        assertThat(fixture.objects).hasSize(3).doesNotContainKey(receipt.source().revisionId());
        denied(CONFLICT, () -> stage(receipt, 4, RUNNING, false, null));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void failureKeepsOnlyTheOriginalWindowAndCountsAgainstNewAdmissions(boolean late) {
        Receipt receipt = upload();
        stage(receipt, 1, RUNNING, false, null);
        time(START.plusSeconds(14400));
        upload();
        upload();
        upload();
        if (late) time(EXPIRY);
        stage(receipt, 2, FAILED, false, null);
        if (!late) {
            assertThat(slots(anna)).isEqualTo(4);
            denied(LIMIT, this::upload);
            assertThat(admissions.available(id(receipt))).isEqualTo(receipt);
            assertThat(cleanup.sweep(null, 5).examined()).isZero();
        }
        time(EXPIRY);
        denied(EXPIRED, () -> admissions.available(id(receipt)));
        denied(EXPIRED, () -> stage(receipt, 3, RUNNING, false, null));
        fixture.facts.put(id(receipt), new Fact(1, receipt.source(), 2, FAILED, false, null));
        assertThat(cleanup.sweep(null, 10).deleted()).isOne();
        assertThat(fixture.objects).hasSize(3).doesNotContainKey(receipt.source().revisionId());
    }

    @ParameterizedTest @ValueSource(ints = {2, 3})
    void twoWritersContendForOneSlotButAnotherAccountCanCommit(int cap) throws Exception {
        if (cap != 3) doReturn(cap).when(settings).maxUnconfirmed();
        for (int i = 0; i < cap - 1; i++) upload();
        Account boris = account();
        var pool = Executors.newFixedThreadPool(2);
        UUID first = UUID.randomUUID();
        var competitor = new AtomicReference<Future<?>>();
        AtomicBoolean reached = new AtomicBoolean();
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            reached.set(true);
            Future<?> blocked = pool.submit(() -> {
                login(anna);
                try { denied(LIMIT, this::upload); }
                finally { SecurityContextHolder.clearContext(); }
            });
            competitor.set(blocked);
            awaitLock("recording_admission_owners");
            Receipt independent = await(pool.submit(() -> {
                login(boris);
                try { return upload(first); }
                finally { SecurityContextHolder.clearContext(); }
            }));
            assertThat(stored(independent)).isEqualTo("PENDING:0:KEEP");
            assertThat(slots(anna)).isEqualTo(cap - 1);
            assertThat(blocked.isDone()).isFalse();
            return result;
        }).when(rows).claim(argThat(key -> key.owner().equals(anna.id)), eq(first));
        try {
            Receipt winner = upload(first);
            assertThat(reached).isTrue();
            await(competitor.get());
            pool.shutdown();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
            assertThat(slots(anna)).isEqualTo(cap);
            assertThat(slots(boris)).isOne();
            assertThat(stored(winner)).isEqualTo("PENDING:0:KEEP");
            assertThat(fixture.objects).hasSize(cap + 1);
            denied(LIMIT, this::upload);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void independentSweepPassesTheLiveWriterAndRestartsAfterAnAbandonedClaim() throws IOException {
        UUID command = UUID.randomUUID();
        Receipt discarded = upload();
        stage(discarded, 1, INVALID, false, null);
        AtomicBoolean reached = new AtomicBoolean();
        fixture.beforeClose = () -> {
            reached.set(true);
            denied(BUSY, () -> upload(command));
            var first = cleanup.sweep(null, 1);
            assertThat(first.deleted()).isOne();
            assertThat(first.next()).isNotNull();
            assertThat(cleanup.sweep(first.next(), 1).deferred()).isOne();
            throw new SimulatedCrash();
        };
        assertThatThrownBy(() -> upload(command)).isInstanceOf(SimulatedCrash.class);
        assertThat(reached).isTrue();
        assertThat(slots(anna)).isOne();
        assertThat(fixture.objects).hasSize(1);
        fixture.beforeClose = () -> {};
        Receipt peer = upload();
        stage(peer, 1, INVALID, false, null);
        UUID abandoned = fixture.objects.keySet().stream()
                .filter(key -> !key.equals(peer.source().revisionId())).findFirst().orElseThrow();
        var restarted = context.getAutowireCapableBeanFactory().createBean(RecordingCleanupServiceImpl.class);
        try (var ignored = fixture.tryAcquire(abandoned).orElseThrow()) {
            var held = restarted.sweep(null, 1);
            assertThat(held.deferred()).isOne();
            assertThat(held.next()).isNotNull();
            assertThat(restarted.sweep(held.next(), 1).deleted()).isOne();
            assertThat(fixture.objects).containsOnlyKeys(abandoned);
        }
        assertThat(restarted.sweep(null, 10).deleted()).isOne();
        assertThat(slots(anna)).isZero();
        assertThat(fixture.objects).isEmpty();
        assertThat(upload(command)).isEqualTo(upload(command));
    }

    private static final class SimulatedCrash extends Error {}

    @Test void interruptedStreamOrStorageFailureCompensatesOnlyTheFailedGeneration() {
        UUID command = UUID.randomUUID();
        denied(INVALID_INPUT, () -> admissions.admit(command, InputStream.nullInputStream()));
        fixture.refuseWrite = true;
        denied(UNAVAILABLE, () -> upload(command));
        fixture.refuseWrite = false;
        fixture.failDelete = true;
        AtomicInteger reads = new AtomicInteger();
        denied(UNAVAILABLE, () -> admissions.admit(command, new InputStream() {
            @Override public int read() { throw new AssertionError("Expected a buffered read"); }
            @Override public int read(byte[] bytes, int off, int length) throws IOException {
                if (reads.incrementAndGet() == 1) return 5;
                throw new IOException("private-lecture");
            }
        }));
        assertThat(reads).hasValue(2);
        assertThat(slots(anna)).isZero();
        assertThat(fixture.objects).hasSize(1);
        var fresh = upload(command);
        fixture.failDelete = false;
        assertThat(cleanup.sweep(null, 10).deleted()).isOne();
        assertThat(fixture.objects).containsOnlyKeys(fresh.source().revisionId());
        assertThat(upload(command)).isEqualTo(fresh);
        assertThat(slots(anna)).isOne();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void retryAfterPublicationCommitFailureConvergesWithOneObjectAndOneSlot(boolean committed) {
        UUID command = UUID.randomUUID();
        var reached = new AtomicBoolean();
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                private void fault() {
                    reached.set(true);
                    throw new IllegalStateException("private-commit-details");
                }
                @Override public void beforeCommit(boolean readOnly) { if (!committed) fault(); }
                @Override public void afterCommit() { if (committed) fault(); }
            });
            return result;
        }).doCallRealMethod().when(rows).publish(any(), any(), anyLong(), any());
        denied(UNAVAILABLE, () -> upload(command));
        assertThat(reached).isTrue();
        assertThat(slots(anna)).isEqualTo(committed ? 1 : 0);
        assertThat(fixture.objects).hasSize(committed ? 1 : 0);
        var original = Set.copyOf(fixture.objects.keySet());
        Receipt retry = upload(command);
        assertThat(upload(command)).isEqualTo(retry);
        assertThat(slots(anna)).isOne();
        assertThat(fixture.objects).containsOnlyKeys(retry.source().revisionId());
        if (committed) assertThat(original).containsExactly(retry.source().revisionId());
    }


    @Test void currentIdentityScopeAndRevocationAreCheckedOnEveryPathIncludingPublication() {
        UUID command = UUID.randomUUID();
        Receipt original = upload(command);
        UUID revision = original.source().revisionId();
        assertThat(admissions.read(id(original), revision, InputStream::readAllBytes)).isEqualTo(BODY);
        denied(CONFLICT, () -> admissions.read(id(original), UUID.randomUUID(), InputStream::readAllBytes));
        Account boris = account();
        login(boris);
        denied(DENIED, () -> admissions.read(id(original), revision, InputStream::readAllBytes));
        denied(DENIED, () -> admissions.available(id(original)));
        assertThat(upload(command).source().ownerId()).isEqualTo(boris.id());
        login(anna);
        fixture.scope = new Scope(PERSONAL.installationId(), UUID.randomUUID());
        denied(DENIED, () -> admissions.read(id(original), revision, InputStream::readAllBytes));
        denied(DENIED, () -> upload(command));
        denied(DENIED, () -> admissions.available(id(original)));
        fixture.scope = new Scope(UUID.randomUUID(), null);
        denied(DENIED, () -> admissions.available(id(original)));
        fixture.scope = null;
        denied(DENIED, this::upload);
        fixture.scope = PERSONAL;
        SecurityContextHolder.clearContext();
        denied(DENIED, this::upload);
        login(anna);
        fixture.beforeClose = () -> assertThat(observer().update(
                "DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", anna.id.toString())).isOne();
        denied(DENIED, this::upload);
        denied(DENIED, () -> upload(command));
        denied(DENIED, () -> admissions.available(id(original)));
        assertThat(slots(anna)).isOne();
        assertThat(stored(original)).isEqualTo("PENDING:0:KEEP");
        assertThat(fixture.objects).hasSize(2).containsKey(original.source().revisionId());
    }

    @Test void missingStaleForeignOrUnknownLifecycleEvidenceCannotAuthorizeDeletion() {
        Receipt first = upload();
        Receipt second = upload();
        stage(first, 3, PENDING, false, null);
        time(EXPIRY);
        for (Fact bad : new Fact[]{
                new Fact(1, second.source(), 4, CANCELLED, false, null),
                new Fact(2, first.source(), 4, INVALID, false, null),
                new Fact(1, first.source(), 4, DELIVERED, false, null),
                new Fact(1, first.source(), 3, CANCELLED, false, null),
                new Fact(1, first.source(), 2, INVALID, false, null)}) {
            fixture.facts.put(id(first), bad);
            assertThat(cleanup.sweep(null, 10).deferred()).isEqualTo(2);
            assertThat(stored(first)).isEqualTo("PENDING:3:KEEP");
        }
        assertThat(fixture.objects).hasSize(2);
        assertThat(fixture.deletes).hasValue(0);
    }

    @Test void participationAndRollbackKeepDispositionAtomicWithTheStageOwner() {
        Receipt first = upload();
        fixture.facts.put(id(first), new Fact(1, first.source(), 1, INVALID, false, null));
        tx.executeWithoutResult(status -> {
            cleanup.synchronize(first.source());
            assertThat(sql.queryForObject("SELECT disposal FROM recording_sources", String.class)).isEqualTo("DELETE");
            assertThat(stored(first)).isEqualTo("PENDING:0:KEEP");
            denied(CALLER_TRANSACTION, this::upload);
            denied(CALLER_TRANSACTION, () -> cleanup.sweep(null, 1));
            status.setRollbackOnly();
        });
        assertThat(stored(first)).isEqualTo("PENDING:0:KEEP");
        fixture.facts.clear();
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            sql.update("UPDATE recording_sources SET stage_version=33");
            denied(INVALID_EVIDENCE, () -> cleanup.synchronize(first.source()));
        })).isInstanceOf(UnexpectedRollbackException.class);
        assertThat(stored(first)).isEqualTo("PENDING:0:KEEP");
        assertThat(fixture.objects).hasSize(1);
    }

    private void withConflictingMeter(String name, String outcome, Runnable scenario) {
        String[] tags = outcome == null ? new String[0] : new String[]{"outcome", outcome};
        var previous = metrics.find(name).tags(tags).meter();
        if (previous != null) metrics.remove(previous);
        var incompatible = Gauge.builder(name, () -> 1).tags(tags).register(metrics);
        try {
            if (outcome == null) {
                assertThatThrownBy(() -> metrics.summary(name)).isInstanceOf(IllegalArgumentException.class);
            } else {
                assertThatThrownBy(() -> metrics.counter(name, tags)).isInstanceOf(IllegalArgumentException.class);
            }
            scenario.run();
        } finally {
            metrics.remove(incompatible);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"occupied", "bytes", "ACCEPTED", "REPLAY"})
    void meterConflictCannotChangeAdmissionOrReplay(String meter) {
        UUID command = UUID.randomUUID();
        boolean summary = meter.equals("occupied") || meter.equals("bytes");
        String name = summary ? "recording.admission." + meter : "recording.admission";
        withConflictingMeter(name, summary ? null : meter, () -> {
            Receipt first = upload(command);
            assertThat(upload(command)).isEqualTo(first);
            assertThat(slots(anna)).isOne();
            assertThat(stored(first)).isEqualTo("PENDING:0:KEEP");
            assertThat(fixture.objects).containsOnlyKeys(first.source().revisionId());
            assertThat(fixture.objects.get(first.source().revisionId())).isEqualTo(BODY);
        });
    }

    @Test void rejectionMeterConflictPreservesTheOriginalFailure() {
        withConflictingMeter("recording.admission", "INVALID_INPUT", () ->
                denied(INVALID_INPUT, () -> admissions.admit(null, new ByteArrayInputStream(BODY))));
        assertThat(slots(anna)).isZero();
        assertThat(fixture.objects).isEmpty();
    }

    @Test void successfulAdmissionAndCleanupRecordOnlyTheirOwnMeasurements() {
        var occupied = metrics.summary("recording.admission.occupied");
        var bytes = metrics.summary("recording.admission.bytes");
        var accepted = metrics.counter("recording.admission", "outcome", "ACCEPTED");
        double slotsBefore = occupied.totalAmount();
        double bytesBefore = bytes.totalAmount();
        double acceptedBefore = accepted.count();
        Receipt first = upload();
        Receipt second = upload();
        assertThat(occupied.totalAmount()).isEqualTo(slotsBefore + 1); // zero then one occupied slot
        assertThat(bytes.totalAmount()).isEqualTo(bytesBefore + first.bytes() + second.bytes());
        assertThat(accepted.count()).isEqualTo(acceptedBefore + 2);

        stage(first, 1, INVALID, false, null);
        var backlog = metrics.summary("recording.cleanup.backlog.sample");
        var deleted = metrics.counter("recording.cleanup", "outcome", "DELETED");
        double backlogBefore = backlog.totalAmount();
        double deletedBefore = deleted.count();
        assertThat(cleanup.sweep(null, 10).deleted()).isOne();
        assertThat(backlog.totalAmount()).isEqualTo(backlogBefore + 1);
        assertThat(deleted.count()).isEqualTo(deletedBefore + 1);
        assertThat(fixture.objects).containsOnlyKeys(second.source().revisionId());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void compensationMeterConflictPreservesTheActualRecoveryOutcome(boolean deferred) {
        UUID command = UUID.randomUUID();
        fixture.failDelete = deferred;
        String outcome = deferred ? "RECOVERY_PENDING" : "COMPENSATED";
        var other = metrics.counter("recording.admission", "outcome", deferred ? "COMPENSATED" : "RECOVERY_PENDING");
        double before = other.count();
        withConflictingMeter("recording.admission", outcome, () ->
                denied(INVALID_INPUT, () -> admissions.admit(command, InputStream.nullInputStream())));
        assertThat(other.count()).isEqualTo(before);
        assertThat(slots(anna)).isZero();
        assertThat(observer().queryForObject("SELECT disposal FROM recording_sources WHERE phase='ABORTED'",
                String.class)).isEqualTo(deferred ? "DELETE" : "GONE");
        assertThat(fixture.objects).hasSize(deferred ? 1 : 0);
        fixture.failDelete = false;
        assertThat(cleanup.sweep(null, 10).deleted()).isEqualTo(deferred ? 1 : 0);
        assertThat(fixture.objects).isEmpty();
        assertThat(upload(command)).isEqualTo(upload(command));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void meterConflictCannotInterruptCleanupOfTwoOriginals(boolean backlog) {
        Receipt first = upload();
        Receipt second = upload();
        stage(first, 1, INVALID, false, null);
        stage(second, 1, INVALID, false, null);
        withConflictingMeter(backlog ? "recording.cleanup.backlog.sample" : "recording.cleanup",
                backlog ? null : "DELETED", () -> assertThat(cleanup.sweep(null, 10))
                        .isEqualTo(new RecordingCleanupService.Batch(null, 2, 2, 0)));
        assertThat(stored(first)).isEqualTo("INVALID:1:GONE");
        assertThat(stored(second)).isEqualTo("INVALID:1:GONE");
        assertThat(fixture.objects).isEmpty();
        assertThat(fixture.deletes).hasValue(2);
    }

    @Test void traceActuallySeesTheWriteAndReplayWithoutPrivateRecordingValues() {
        UUID command = UUID.randomUUID();
        var log = (Logger) LoggerFactory.getLogger("org.springframework.jdbc.core");
        var events = new ListAppender<ILoggingEvent>();
        Level level = log.getLevel();
        events.start();
        log.addAppender(events);
        log.setLevel(Level.TRACE);
        Receipt result;
        try {
            result = upload(command);
            var replays = metrics.counter("recording.admission", "outcome", "REPLAY");
            double replayBefore = replays.count();
            assertThat(upload(command)).isEqualTo(result);
            assertThat(replays.count()).isEqualTo(replayBefore + 1);
            stage(result, 1, INVALID, false, null);
            fixture.failDelete = true;
            var unavailable = metrics.counter("recording.cleanup", "outcome", "UNAVAILABLE");
            double unavailableBefore = unavailable.count();
            assertThat(cleanup.sweep(null, 10).deferred()).isOne();
            assertThat(unavailable.count()).isEqualTo(unavailableBefore + 1);
        } finally {
            log.setLevel(level);
            log.detachAppender(events);
            events.stop();
        }
        String logs = events.list.stream().map(ILoggingEvent::getFormattedMessage)
                .collect(java.util.stream.Collectors.joining("\n"));
        assertThat(logs).contains("INSERT INTO recording_sources", "submission_digest", "command_id=UUID_TO_BIN")
                .doesNotContain(command.toString(), id(result).toString(), result.source().revisionId().toString(),
                        "private-lecture", "private-object-key");
    }

    @Test void upgradeFromExistingTranscriptionSchemaPreservesAccountsAndAddsIndexedEmptySources() {
        String schema = CATALOG + "_old";
        var admin = observer();
        admin.execute("CREATE DATABASE " + schema);
        try {
            var source = new DriverManagerDataSource(server() + schema + OPTIONS, ADMIN, PASSWORD);
            Flyway.configure().dataSource(source).target("185").load().migrate();
            var db = new JdbcTemplate(source);
            UUID owner = UUID.randomUUID();
            db.update("""
                    INSERT INTO users(user_id,username,email,password,is_active,email_verified)
                    VALUES(UUID_TO_BIN(?),'recording_user','recording@example.test',UUID(),TRUE,TRUE)
                    """, owner.toString());
            var upgrade = Flyway.configure().dataSource(source).target("186").load();
            assertThat(upgrade.migrate().migrationsExecuted).isOne();
            assertThat(upgrade.migrate().migrationsExecuted).isZero();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM users WHERE user_id=UUID_TO_BIN(?)",
                    Integer.class, owner.toString())).isOne();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM recording_sources", Integer.class)).isZero();
            db.update("INSERT INTO recording_admission_owners VALUES(UUID_TO_BIN(?))", owner.toString());
            String insert = """
                    INSERT INTO recording_sources(owner_id, installation_id, recording_id, revision_id, command_id,
                        phase, uploaded_at, byte_count, submission_digest)
                    VALUES(UUID_TO_BIN(?), UUID_TO_BIN(UUID()), UUID_TO_BIN(UUID()), UUID_TO_BIN(UUID()), UUID_TO_BIN(?),
                        'PENDING', 100, ?, RANDOM_BYTES(32))
                    """;
            String command = UUID.randomUUID().toString();
            db.update(insert, owner.toString(), command, 250000000);
            assertThatThrownBy(() -> db.update(insert, owner.toString(), command, 1))
                    .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
            assertThatThrownBy(() -> db.update(insert, owner.toString(), UUID.randomUUID().toString(), 250000001))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(db.queryForObject("SELECT expires_at FROM recording_sources", Long.class)).isEqualTo(86500);
            assertThat(db.queryForList("""
                    SELECT DISTINCT INDEX_NAME FROM information_schema.statistics
                    WHERE table_schema=DATABASE() AND table_name='recording_sources'
                    """, String.class)).contains("ix_recording_occupancy", "ix_recording_cleanup");
        } finally {
            admin.execute("DROP DATABASE " + schema);
        }
    }


    @Test void aSlowStorageOpenCannotHandOffBytesAfterExpiry() {
        Receipt first = upload();
        var reached = new AtomicBoolean();
        fixture.beforeOpen = () -> {
            time(EXPIRY);
            reached.set(true);
        };
        denied(EXPIRED, () -> admissions.read(id(first), first.source().revisionId(), input -> {
            throw new AssertionError("The expired original reached the reader");
        }));
        assertThat(reached).isTrue();
        assertThat(fixture.objects).hasSize(1);
    }

    @Test void freshConfirmationProtectsTheFailedOriginalAcrossExpiryAndRecovery() {
        Receipt first = upload();
        stage(first, 1, RUNNING, false, null);
        stage(first, 2, FAILED, false, null);
        time(EXPIRY.minusNanos(1));
        assertThat(admissions.available(id(first))).isEqualTo(first);
        stage(first, 3, RUNNING, false, null);
        assertThat(slots(anna)).isZero();
        time(EXPIRY.plusSeconds(60));
        assertThat(cleanup.sweep(null, 10).examined()).isZero();
        assertThat(fixture.objects).containsOnlyKeys(first.source().revisionId());
        stage(first, 4, UNKNOWN, true, null);
        denied(CONFLICT, () -> stage(first, 3, FAILED, false, null));
        assertThat(stored(first)).isEqualTo("UNKNOWN:4:KEEP");
        assertThat(cleanup.sweep(null, 10).examined()).isZero();
    }

    @Test void expiryIsRecheckedAfterWaitingForTheOwnerAndDoesNotDependOnTheCleanupSchedule() throws Exception {
        Receipt first = upload();
        time(EXPIRY.minusNanos(1));
        var pool = Executors.newSingleThreadExecutor();
        try {
            var waiting = tx.execute(status -> {
                rows.lockOwner(anna.id);
                var attempt = pool.submit(() -> denied(EXPIRED, () -> stage(first, 1, RUNNING, false, null)));
                awaitLock("recording_admission_owners");
                time(EXPIRY);
                return attempt;
            });
            await(waiting);
            assertThat(stored(first)).isEqualTo("PENDING:0:KEEP");
            denied(EXPIRED, () -> admissions.available(id(first)));
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void boundedQueriesUseOwnerAndDueIndexesWithManyOtherRecordings() {
        upload();
        String owner = anna.id.toString();
        sql.update("""
                INSERT INTO recording_admission_owners(owner_id)
                WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<500)
                SELECT UUID_TO_BIN(UUID()) FROM n
                """);
        sql.update("""
                INSERT INTO recording_sources(owner_id, installation_id, recording_id, revision_id, command_id,
                    phase, uploaded_at, byte_count, submission_digest)
                SELECT owner_id, UUID_TO_BIN(UUID()), UUID_TO_BIN(UUID()), UUID_TO_BIN(UUID()), UUID_TO_BIN(UUID()),
                    'PENDING', ?, 25, RANDOM_BYTES(32)
                FROM recording_admission_owners CROSS JOIN (SELECT 1 UNION ALL SELECT 2) AS copies
                WHERE owner_id<>UUID_TO_BIN(?)
                """, START.getEpochSecond(), owner);
        // The owner/command index is sufficient for a new owner. Include a returning
        // owner with many historical receipts so the phase and expiry bounds matter.
        sql.update("""
                INSERT INTO recording_sources(owner_id, installation_id, recording_id, revision_id, command_id,
                    phase, uploaded_at, byte_count, submission_digest, disposal)
                SELECT UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(UUID()), UUID_TO_BIN(UUID()), UUID_TO_BIN(UUID()),
                    'PENDING', ? - 86400 - i, 25, RANDOM_BYTES(32), 'GONE'
                FROM (WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<500)
                      SELECT i FROM n) AS history
                """, owner, PERSONAL.installationId().toString(), START.getEpochSecond());
        stage(upload(), 1, INVALID, false, null);
        sql.queryForList("ANALYZE TABLE recording_sources");
        var count = sql.queryForMap("""
                EXPLAIN SELECT 1 FROM recording_sources WHERE owner_id=UUID_TO_BIN(?)
                AND (phase='WRITING' OR (phase IN ('PENDING','FAILED') AND expires_at>?)) LIMIT 3
                """, owner, START.getEpochSecond());
        assertThat(count.get("key")).isEqualTo("ix_recording_occupancy");
        assertThat(count.get("type")).isEqualTo("range");
        var due = sql.queryForMap("""
                EXPLAIN SELECT owner_id,installation_id,organization_id,recording_id,revision_id,due_at,seq
                FROM recording_sources WHERE due_at<=? ORDER BY due_at, seq LIMIT 11
                """, START.getEpochSecond());
        assertThat(due.get("key")).isEqualTo("ix_recording_cleanup");
        assertThat(String.valueOf(due.get("Extra"))).doesNotContain("filesort");
        assertThat(rows.occupied(anna.id, START, 3)).isOne();
        assertThat(cleanup.sweep(null, 10).deleted()).isOne();
        assertThat(rows.due(null, EXPIRY, 11)).hasSize(11);
    }

}
