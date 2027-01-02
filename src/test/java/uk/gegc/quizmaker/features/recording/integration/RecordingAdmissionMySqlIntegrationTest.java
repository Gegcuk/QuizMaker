package uk.gegc.quizmaker.features.recording.integration;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import uk.gegc.quizmaker.features.recording.application.impl.RecordingReplayTestConfig;
import uk.gegc.quizmaker.features.recording.application.RecordingRetentionAuthority.Protection;
import uk.gegc.quizmaker.features.recording.application.RecordingRestoreContext.Window;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.Copy;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Key;
import uk.gegc.quizmaker.features.recording.infra.repository.JdbcRecordingRecoveryRepository;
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
import uk.gegc.quizmaker.features.auth.application.AuthSessionService;
import uk.gegc.quizmaker.features.billing.application.TranscriptionBillingService;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote;
import uk.gegc.quizmaker.features.billing.domain.model.TokenTransactionType;
import uk.gegc.quizmaker.features.billing.domain.repository.TranscriptionBillingRepository;
import uk.gegc.quizmaker.features.billing.domain.repository.TranscriptionBillingRepository.Funds;
import uk.gegc.quizmaker.features.billing.domain.repository.TranscriptionBillingRepository.Hold;
import uk.gegc.quizmaker.features.conversion.RecordingSamples;
import uk.gegc.quizmaker.features.conversion.application.AudioTrackDiscovery.Track;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;
import uk.gegc.quizmaker.features.conversion.application.RecordingConverter;
import uk.gegc.quizmaker.features.conversion.application.RecordingConverter.Status;
import uk.gegc.quizmaker.features.conversion.infra.AudioVideoTranscribingConverter;
import uk.gegc.quizmaker.features.quiz.application.query.SourceProgress;
import uk.gegc.quizmaker.features.quiz.application.query.SourceProgress.Activity;
import uk.gegc.quizmaker.features.quiz.application.query.SourceProgressService;
import uk.gegc.quizmaker.features.quiz.application.query.impl.SourceProgressServiceImpl;
import uk.gegc.quizmaker.features.recording.api.dto.RecordingStatus;
import uk.gegc.quizmaker.features.recording.application.*;
import uk.gegc.quizmaker.features.recording.application.ConfirmedRecordingService.Claim;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.*;
import uk.gegc.quizmaker.features.recording.application.RecordingInspectionService.Media;
import uk.gegc.quizmaker.features.recording.application.RecordingInspectionService.State;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Fact;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Outcome;
import uk.gegc.quizmaker.features.recording.application.RecordingRoutingAuthority.Execution;
import uk.gegc.quizmaker.features.recording.application.RecordingRoutingAuthority.OpenReservation;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Scope;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Source;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Step;
import uk.gegc.quizmaker.features.recording.application.impl.RecordingCleanupServiceImpl;
import uk.gegc.quizmaker.features.recording.application.impl.RecordingStatusServiceImpl;
import uk.gegc.quizmaker.features.recording.config.RecordingAdmissionProperties;
import uk.gegc.quizmaker.features.recording.infra.repository.JdbcRecordingInspectionRepository;
import uk.gegc.quizmaker.features.recording.infra.repository.JdbcRecordingSourceRepository;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;

import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static uk.gegc.quizmaker.features.conversion.infra.OpenAiTranscriptionConfiguration.CONFIGURATION;
import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.*;
import static uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Outcome.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"quizmaker.recordings.upload-enabled=true", "server.address=127.0.0.1",
        "spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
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
    private static final Instant CLAIM_UNTIL = START.plusSeconds(630);

    private static final Scope PERSONAL = new Scope(UUID.randomUUID(), null);
    private static final byte[] BODY = "private-lecture".getBytes(StandardCharsets.UTF_8);

    @Autowired JdbcTemplate sql;
    @Autowired PlatformTransactionManager manager;
    @Autowired UserDetailsService identities;
    @Autowired RecordingAdmissionService admissions;
    @Autowired RecordingCleanupService cleanup;
    @Autowired RecordingRecoveryService recovery;
    @Autowired uk.gegc.quizmaker.features.user.application.TranscriptionAccess access;
    @Autowired RecordingInspectionService inspections;
    @Autowired RecordingInspectionWorker worker;
    @Autowired ConfirmedRecordingService confirmed;
    @Autowired PreparedAudioSource prepared;
    @Autowired AuthenticatedUserLookup users;
    @MockitoSpyBean AudioVideoTranscribingConverter converter;
    @MockitoSpyBean JdbcRecordingInspectionRepository jobs;
    @org.junit.jupiter.api.io.TempDir Path mediaRoot;
    @Autowired Fixture fixture;
    @Autowired RecordingRecoveryFixture history;
    @Autowired ApplicationContext context;
    @Autowired MeterRegistry metrics;
    @MockitoBean MediaTranscriptionService transcription;
    @MockitoBean TranscriptionBillingService billing;
    @Autowired TranscriptionBillingRepository reservations;
    @MockitoBean AiQuizGenerationService generation;
    @MockitoSpyBean JdbcRecordingSourceRepository rows;
    @MockitoSpyBean JdbcRecordingRecoveryRepository recoveryRows;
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
        @Bean RecordingRecoveryFixture history() { return new RecordingRecoveryFixture(); }
        @Bean Fixture fixture() { return new Fixture(); }
    }

    record Account(UUID id, String name) { }

    @BeforeEach void prepare() {
        tx = new TransactionTemplate(manager);
        sql.update("DELETE FROM recording_replay");
        sql.update("DELETE FROM recording_removals");
        sql.update("DELETE FROM recording_sources");
        fixture.reset();
        fixture.clock = clock;
        history.reset(mediaRoot.resolve("independent"));
        fixture.effects = history.root;
        try { Files.createDirectory(history.root); }
        catch (IOException failure) { throw new UncheckedIOException(failure); }
        time(START);
        anna = account();
        login(anna);
    }

    @AfterEach void clear() {
        SecurityContextHolder.clearContext();
        verifyNoMoreInteractions(transcription);
        verifyNoInteractions(billing, generation);
        assertThat(fixture.busy).isEmpty();
        var effects = observer().queryForMap("""
                SELECT (SELECT COUNT(*) FROM transcription_reservations) AS reservations,
                       (SELECT COUNT(*) FROM token_transactions) AS charges,
                       (SELECT COUNT(*) FROM quiz_generation_jobs) AS jobs
                """);
        assertThat(effects).containsEntry("reservations", 0L).containsEntry("charges", 0L).containsEntry("jobs", 0L);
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


    static final class Fixture implements RecordingStorage, RecordingLifecycleAuthority, RecordingScopeAuthority,
            RecordingRoutingAuthority {
        Clock clock;
        Path effects;
        volatile Source located;
        volatile Execution execution;
        volatile java.util.function.Function<RecordingConverter.Segment, RecordingConverter.Decision> plan;
        final Map<UUID, byte[]> objects = new ConcurrentHashMap<>();
        // Keep full-size fixtures off the heap.
        Path storageDirectory;
        final Set<UUID> busy = ConcurrentHashMap.newKeySet();
        final Map<UUID, Fact> facts = new ConcurrentHashMap<>();
        final AtomicInteger deletes = new AtomicInteger();
        volatile Scope scope;
        volatile boolean refuseWrite;
        volatile boolean loseDeleteAck;
        volatile boolean failDelete;
        volatile Runnable beforeClose;
        volatile Runnable beforeOpen;
        volatile java.util.function.Function<byte[], InputStream> readView;
        volatile Runnable afterGuard;

        void reset() {
            located = null;
            execution = null;
            plan = segment -> { throw new AssertionError("Unexpected segment"); };
            objects.clear();
            storageDirectory = null;
            facts.clear();
            deletes.set(0);
            scope = PERSONAL;
            refuseWrite = loseDeleteAck = failDelete = false;
            beforeClose = () -> {};
            beforeOpen = () -> {};
            readView = ByteArrayInputStream::new;
            afterGuard = () -> {};
        }

        @Override public Optional<Scope> lockCurrent(UUID authenticatedOwner) {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            return Optional.ofNullable(scope);
        }

        @Override public Fact lock(Source source) {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            return facts.get(source.recordingId());
        }

        @Override public Optional<Source> locate(Claim claim) {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                    .isEqualTo(java.sql.Connection.TRANSACTION_READ_COMMITTED);
            return Optional.ofNullable(located);
        }

        @Override public Optional<Execution> lock(Claim claim) {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            return Optional.ofNullable(execution);
        }

        @Override public RecordingConverter.Decision resolve(Execution current, RecordingConverter.Segment segment) {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(current).isEqualTo(execution);
            return plan.apply(segment);
        }

        @Override public Optional<Guard> tryAcquire(UUID revision) {
            outsideTransaction();
            if (!busy.add(revision)) return Optional.empty();
            return Optional.of(new Guard() {
                @Override public OutputStream create() throws IOException {
                    outsideTransaction();
                    if (refuseWrite) throw new IOException("private-object-key");
                    if (storageDirectory != null) {
                        return Files.newOutputStream(storageDirectory.resolve(revision.toString()), StandardOpenOption.CREATE_NEW);
                    }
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

                @Override public InputStream open() throws IOException {
                    outsideTransaction();
                    beforeOpen.run();
                    if (storageDirectory != null) return Files.newInputStream(storageDirectory.resolve(revision.toString()));
                    return readView.apply(objects.get(revision));
                }

                @Override public boolean absent() {
                    outsideTransaction();
                    return storageDirectory == null ? !objects.containsKey(revision)
                            : Files.notExists(storageDirectory.resolve(revision.toString()));
                }

                @Override public Instant erase() throws IOException {
                    outsideTransaction();
                    Path proof = effects.resolve(revision + ".erased");
                    if (absent()) return Instant.parse(Files.readString(proof));
                    if (Files.exists(proof)) throw new IOException("Conflicting generation");
                    delete();
                    Instant erased = clock.instant();
                    Files.writeString(proof, erased.toString(), StandardOpenOption.CREATE_NEW);
                    if (loseDeleteAck) throw new IOException("private-deletion-result");
                    return erased;
                }

                @Override public void delete() throws IOException {
                    outsideTransaction();
                    if (failDelete) throw new IOException("private-object-key");
                    if (storageDirectory != null) Files.deleteIfExists(storageDirectory.resolve(revision.toString()));
                    if (objects.remove(revision) != null) deletes.incrementAndGet();
                }

                @Override public void close() {
                    outsideTransaction();
                    assertThat(busy.remove(revision)).isTrue();
                    afterGuard.run();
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

    private static Key key(Receipt receipt) {
        Source source = receipt.source();
        return new Key(source.ownerId(), source.scope(), source.recordingId(), source.revisionId());
    }

    private void restorePending(Receipt receipt, long version) {
        sql.update("DELETE FROM recording_removals WHERE revision_id=UUID_TO_BIN(?)",
                receipt.source().revisionId().toString());
        assertThat(sql.update("""
                UPDATE recording_sources SET phase='PENDING',stage_version=?,disposal='KEEP',transcript_id=NULL
                WHERE revision_id=UUID_TO_BIN(?)
                """, version, receipt.source().revisionId().toString())).isOne();
    }

    private RecordingRecoveryFixture.Saved saved(Receipt receipt, Long inspectionVersion, Copy copy) {
        return new RecordingRecoveryFixture.Saved(new Fact(1, receipt.source(),
                inspectionVersion == null ? 0 : inspectionVersion, PENDING, false, null), inspectionVersion, copy);
    }

    private boolean replayAfterRestart(Window window, int limit, Path store) {
        // No reuse of in-memory history, open connections, worker or storage instance.
        try (var fresh = new AnnotationConfigApplicationContext()) {
            var jdbc = observer();
            var time = Clock.fixed(clock.instant(), java.time.ZoneOffset.UTC);
            var independent = new RecordingRecoveryFixture();
            independent.reset(history.root);
            var storage = new Fixture();
            storage.reset();
            storage.storageDirectory = store;
            fresh.registerBean(RecordingRecoveryFixture.class, () -> independent);
            fresh.registerBean(Fixture.class, () -> storage);
            fresh.registerBean(JdbcTemplate.class, () -> jdbc);
            fresh.registerBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(jdbc.getDataSource()));
            fresh.registerBean(MeterRegistry.class, () -> new SimpleMeterRegistry());
            fresh.registerBean(Clock.class, () -> time);
            fresh.registerBean(ObjectMapper.class, () -> new ObjectMapper().findAndRegisterModules());
            fresh.register(RecordingReplayTestConfig.class);
            fresh.refresh();
            return fresh.getBean(RecordingRecoveryService.class).replay(anna.id, window.restoreId(), limit);
        }
    }

    @Test void replayRecoversAnOlderCommittedSnapshotWithoutServingCancelledAudioOrRepeatingEffects() throws Exception {
        Receipt first = ready(false);
        Receipt other = upload();
        UUID command = UUID.randomUUID();
        Receipt later = upload(command);
        var audio = first.source().revisionId();
        var original = fixture.objects.get(audio);
        assertThat(quote(first, 1).version()).isOne();
        var store = Files.createDirectory(mediaRoot.resolve("restored-store"));
        // Materialize the V186/V187 snapshot before the cancellation and paid-stage outcome.
        sql.execute("CREATE TABLE saved_recordings AS SELECT * FROM recording_sources");
        sql.execute("CREATE TABLE saved_inspections AS SELECT * FROM recording_inspections");
        try {
            Files.write(store.resolve(audio.toString()), original);
            Files.write(store.resolve(other.source().revisionId().toString()), BODY);
            UUID transcript = UUID.randomUUID();
            time(START.plusSeconds(3600));
            stage(first, 2, CANCELLED, false, null);
            stage(later, 1, RUNNING, false, null);
            stage(later, 2, DELIVERED, false, transcript);
            assertThat(cleanup.preview(null, 10)).isEqualTo(new RecordingCleanupService.Preview(null, 2, 2, 0));
            assertThat(observer().queryForObject("SELECT COUNT(*) FROM recording_removals", Integer.class)).isZero();
            fixture.loseDeleteAck = true;
            assertThat(cleanup.sweep(null, 10).deferred()).isEqualTo(2);
            assertThat(fixture.objects).containsOnlyKeys(other.source().revisionId());
            assertThat(stored(first)).isEqualTo("CANCELLED:2:DELETE");
            assertThat(recovery.progress(key(first)).working()).isEqualTo(RecordingRecoveryService.State.PENDING);
            time(START.plusSeconds(7200));
            fixture.loseDeleteAck = false;
            assertThat(cleanup.sweep(null, 10).deleted()).isEqualTo(2);
            assertThat(fixture.deletes).hasValue(2);
            var originalTime = START.plusSeconds(3600);
            assertThat(recovery.progress(key(first)).erasedAt()).isEqualTo(originalTime);
            Window window = history.certify(anna.id, PERSONAL, List.of(saved(first, 1L, Copy.INCLUDED),
                    saved(later, null, Copy.VERIFIED_EXCLUDED)));

            fixture.reset();
            fixture.storageDirectory = store;
            restoreSavedRecordings();
            assertThat(stored(first)).isEqualTo("PENDING:1:KEEP");
            assertThat(job(first)).isEqualTo("READY:1:free");
            denied(UNAVAILABLE, () -> admissions.available(id(first)));
            denied(UNAVAILABLE, () -> admissions.read(id(first), audio, InputStream::readAllBytes));
            denied(UNAVAILABLE, () -> inspections.read(id(first)));
            denied(UNAVAILABLE, () -> inspections.select(id(first), audio, 1, 0));
            denied(UNAVAILABLE, () -> inspections.retry(id(first), audio, 1));
            denied(UNAVAILABLE, () -> quote(first, 1));
            denied(UNAVAILABLE, () -> upload(command));
            denied(UNAVAILABLE, this::upload);
            var stale = new RecordingStateReader.Snapshot(1, PERSONAL, first.source(), audio, 1, Step.INSPECTING);
            assertStatusUnavailable(stale);
            assertThat(slots(anna)).isEqualTo(3);
            assertThat(replayAfterRestart(window, 1, store)).isFalse();
            assertThat(stored(first)).isEqualTo("CANCELLED:2:GONE");
            assertThat(store.resolve(audio.toString())).doesNotExist();
            denied(UNAVAILABLE, () -> admissions.available(id(other)));
            assertThat(replayAfterRestart(window, 1, store)).isTrue();
            int audits = auditCount();
            assertThat(replayAfterRestart(window, 1, store)).isTrue();
            assertThat(auditCount()).isEqualTo(audits);
            assertThat(stored(later)).isEqualTo("DELIVERED:2:GONE");
            assertThat(observer().queryForObject("SELECT BIN_TO_UUID(transcript_id) FROM recording_sources " +
                    "WHERE phase='DELIVERED'", String.class)).isEqualToIgnoringCase(transcript.toString());
            denied(DENIED, () -> admissions.available(id(first)));
            denied(CONFLICT, () -> quote(first, 1));
            assertThat(project(new RecordingStateReader.Snapshot(1, PERSONAL, first.source(), audio, 2, Step.CANCELLED))
                    .status().state()).isEqualTo(RecordingStatus.State.CANCELLED);
            var delivered = new RecordingStateReader.Snapshot(1, PERSONAL, later.source(), later.source().revisionId(),
                    2, new RecordingStateReader.Published(transcript, null));
            assertThat(project(delivered).status().transcriptId()).isEqualTo(transcript);
            assertStatusUnavailable(stale);
            assertThat(admissions.read(id(other), other.source().revisionId(), InputStream::readAllBytes)).isEqualTo(BODY);
            assertThat(upload(command)).isEqualTo(later);
            assertThat(slots(anna)).isOne();
            assertThat(recovery.progress(key(first))).isEqualTo(new RecordingRecoveryService.Progress(
                    RecordingRecoveryService.State.COMPLETE, RecordingRecoveryService.State.COMPLETE,
                    RecordingRecoveryService.State.PENDING, originalTime, originalTime.plus(Duration.ofDays(30))));
        } finally {
            sql.execute("DROP TABLE saved_inspections, saved_recordings");
        }
    }

    private void restoreSavedRecordings() {
        sql.update("DELETE FROM recording_removals");
        sql.update("DELETE FROM recording_sources");
        String columns = "seq,recording_id,revision_id,owner_id,installation_id,organization_id,command_id," +
                "uploaded_at,byte_count,submission_digest,stage_version,phase,recovery_required,transcript_id,disposal";
        sql.update("INSERT INTO recording_sources (" + columns + ") SELECT " + columns + " FROM saved_recordings");
        columns = "seq,revision_id,media_format,mime,stage_version,state,tracks,selected_stream,ticks,ticks_per_second," +
                "command_version,command_stream,claim_id,claim_until";
        sql.update("INSERT INTO recording_inspections (" + columns + ") SELECT " + columns + " FROM saved_inspections");
    }

    @ParameterizedTest
    @CsvSource({"CANCELLED,5,CANCELLED,CLOSED", "INVALID,5,INVALID_SOURCE,INVALID_SOURCE",
            "DELIVERED,5,DELIVERED,CLOSED", "FAILED,3,DEFINITIVE_FAILURE,EXPIRED", "FAILED,5,DEFINITIVE_FAILURE,EXPIRED"})
    void replayFromTechnicalFailurePreservesTheFinalOutcomeAndReopensIntake(
            Outcome outcome, long version, RecordingStatus.State status, State inspection) throws Exception {
        var receipt = ready(false);
        UUID recording = id(receipt);
        UUID revision = receipt.source().revisionId();
        stage(receipt, 2, RUNNING, false, null);
        time(START.plusSeconds(600));
        stage(receipt, 3, FAILED, false, null);
        var saved = fixture.facts.get(recording);
        var failure = new RecordingStateReader.Snapshot(1, PERSONAL, receipt.source(), revision, 3,
                Step.DEFINITIVE_FAILURE);
        assertThat(admissions.available(recording)).isEqualTo(receipt);
        assertThat(project(failure).status().reuseUntil()).isEqualTo(EXPIRY);
        var store = Files.createDirectory(mediaRoot.resolve("failed-backup"));
        Path audio = Files.write(store.resolve(revision.toString()), fixture.objects.get(revision));
        sql.execute("CREATE TABLE saved_recordings AS SELECT * FROM recording_sources");
        sql.execute("CREATE TABLE saved_inspections AS SELECT * FROM recording_inspections");
        try {
            UUID transcript = outcome == DELIVERED ? UUID.randomUUID() : null;
            if (version > saved.version()) {
                time(START.plusSeconds(1800));
                stage(receipt, 4, RUNNING, false, null);
                stage(receipt, version, outcome, false, transcript);
            }
            if (outcome == FAILED) time(EXPIRY);
            assertThat(cleanup.sweep(null, 1).deleted()).isOne();
            RecordingStateReader.Stage terminal = switch (outcome) {
                case FAILED -> Step.DEFINITIVE_FAILURE;
                case CANCELLED -> Step.CANCELLED;
                case INVALID -> Step.INVALID_SOURCE;
                case DELIVERED -> new RecordingStateReader.Published(transcript, null);
                default -> throw new AssertionError(outcome);
            };
            var current = new RecordingStateReader.Snapshot(1, PERSONAL, receipt.source(), revision, version, terminal);
            var expected = project(current).status();
            assertThat(expected.state()).isEqualTo(status);
            assertThat(expected.transcriptId()).isEqualTo(transcript);
            assertThat(expected.reuseUntil()).isNull();
            assertThat(expected.actions()).isEmpty();
            var window = history.certify(anna.id, PERSONAL, List.of(new RecordingRecoveryFixture.Saved(
                    saved, 1L, Copy.INCLUDED)));
            fixture.reset();
            fixture.storageDirectory = store;
            restoreSavedRecordings();
            assertThat(stored(receipt)).isEqualTo("FAILED:3:KEEP");
            assertThat(job(receipt)).isEqualTo("READY:1:free");
            denied(UNAVAILABLE, this::upload);
            int before = auditCount();
            for (int attempt = 0; attempt < 2; attempt++) {
                assertThat(replayAfterRestart(window, 1, store)).isTrue();
                assertThat(audio).doesNotExist();
                assertThat(auditCount()).isEqualTo(before + 1);
                assertThat(stored(receipt)).isEqualTo(outcome + ":" + version + ":GONE");
                assertThat(job(receipt)).isEqualTo(inspection + ":" + version + ":free");
                assertThat(rows.occupied(anna.id, clock.instant(), 3)).isZero();
                denied(outcome == FAILED ? EXPIRED : DENIED, () -> admissions.available(recording));
                assertThat(project(current).status()).isEqualTo(expected);
                if (version != saved.version()) assertStatusUnavailable(failure);
            }
            if (outcome == FAILED) {
                assertStatusUnavailable(new RecordingStateReader.Snapshot(1, PERSONAL, receipt.source(), revision, 2,
                        Step.DEFINITIVE_FAILURE));
                assertStatusUnavailable(new RecordingStateReader.Snapshot(1, PERSONAL, receipt.source(), revision, version,
                        Step.EXPIRED));
                // A clock correction cannot reopen a generation whose removal already committed.
                time(EXPIRY.minusNanos(1));
                assertThat(rows.occupied(anna.id, clock.instant(), 3)).isZero();
                assertThat(project(current).status()).isEqualTo(expected);
                denied(DENIED, () -> admissions.available(recording));
                time(EXPIRY);
            }
            assertThat(upload().source().recordingId()).isNotEqualTo(recording);
        } finally {
            sql.execute("DROP TABLE saved_inspections, saved_recordings");
        }
    }

    private int auditCount() {
        return observer().queryForObject("SELECT COUNT(*) FROM execution_audit_fact WHERE operation='ENFORCE_RETENTION'",
                Integer.class);
    }

    private Window cancelAndRestore(Receipt receipt) {
        stage(receipt, 1, CANCELLED, false, null);
        assertThat(cleanup.sweep(null, 10).deleted()).isOne();
        var window = history.certify(anna.id, PERSONAL, List.of(saved(receipt, null, Copy.INCLUDED)));
        restorePending(receipt, 0);
        fixture.reset();
        fixture.objects.put(receipt.source().revisionId(), BODY.clone());
        return window;
    }

    @Test void recoveryRejectsGapsWrongScopeDifferentHistoryAndChangedVersionsBeforeStorage() throws Exception {
        Receipt receipt = upload();
        var window = cancelAndRestore(receipt);
        UUID revision = receipt.source().revisionId();
        var manifest = history.root.resolve(anna.id + ".window");
        var file = history.root.resolve("entry-1");
        var contents = Files.readAllBytes(file);
        history.authorized = false;
        denied(DENIED, () -> cleanup.preview(null, 1));
        denied(DENIED, () -> cleanup.sweep(null, 1));
        denied(DENIED, () -> recovery.replay(anna.id, window.restoreId(), 1));
        denied(DENIED, () -> recovery.progress(key(receipt)));
        history.authorized = true;
        history.grantedKey = new Key(anna.id, new Scope(PERSONAL.installationId(), UUID.randomUUID()), id(receipt), revision);
        denied(DENIED, () -> recovery.replay(anna.id, window.restoreId(), 1));
        denied(DENIED, () -> recovery.progress(key(receipt)));
        history.grantedKey = null;
        denied(DENIED, () -> recovery.replay(UUID.randomUUID(), window.restoreId(), 1));
        denied(DENIED, () -> recovery.replay(anna.id, UUID.randomUUID(), 1));
        denied(CALLER_TRANSACTION, () -> tx.executeWithoutResult(s -> recovery.replay(anna.id, window.restoreId(), 1)));
        history.unavailable = true;
        denied(UNAVAILABLE, () -> recovery.replay(anna.id, window.restoreId(), 1));
        history.unavailable = false;
        Files.delete(file);
        denied(UNAVAILABLE, () -> recovery.replay(anna.id, window.restoreId(), 1));
        denied(UNAVAILABLE, () -> admissions.available(id(receipt)));
        Files.write(file, contents);
        var changed = new Window(window.restoreId(), window.snapshot(), UUID.randomUUID(),
                anna.id, PERSONAL, window.after(), window.through(), window.root());
        history.write(manifest, changed);
        denied(INVALID_EVIDENCE, () -> recovery.replay(anna.id, window.restoreId(), 1));
        history.write(manifest, window);
        var entry = history.read(window, 1);
        history.write(file, new RecordingRemovalJournal.Entry(entry.removal(), entry.snapshotSource(),
                null, Copy.VERIFIED_EXCLUDED, entry.nextDigest()));
        denied(INVALID_EVIDENCE, () -> recovery.replay(anna.id, window.restoreId(), 1));
        Files.write(file, contents);
        history.protections.put(revision, Protection.PRESERVATION_CONFLICT);
        denied(INVALID_EVIDENCE, () -> recovery.replay(anna.id, window.restoreId(), 1));
        history.protections.put(revision, Protection.SCHEDULED_HOLD);
        sql.update("UPDATE recording_sources SET stage_version=2");
        denied(INVALID_EVIDENCE, () -> recovery.replay(anna.id, window.restoreId(), 1));
        sql.update("UPDATE recording_sources SET stage_version=0,revision_id=UUID_TO_BIN(UUID())");
        denied(INVALID_EVIDENCE, () -> recovery.replay(anna.id, window.restoreId(), 1));
        sql.update("UPDATE recording_sources SET revision_id=UUID_TO_BIN(?)", revision.toString());
        assertThat(fixture.deletes).hasValue(0);
        assertThat(fixture.objects).containsOnlyKeys(revision);
        assertThat(observer().queryForObject("SELECT COUNT(*) FROM recording_replay", Integer.class)).isZero();
        denied(UNAVAILABLE, () -> admissions.available(id(receipt)));
        assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
        assertThat(fixture.deletes).hasValue(1);
        history.write(manifest, changed);
        denied(CONFLICT, () -> recovery.replay(anna.id, window.restoreId(), 1));
        denied(UNAVAILABLE, this::upload);
        history.write(manifest, window);
        assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
        assertThat(upload()).isNotNull();
    }

    @Test void onlyAnAuthenticatedEmptyIntervalCanReopenTheWorkerAndQuota() {
        Receipt receipt = inspectUpload(BODY);
        var window = history.certify(anna.id, PERSONAL, List.of());
        assertThat(worker.inspect(null, 1).published()).isZero();
        assertThat(job(receipt)).isEqualTo("INSPECTING:0:free");
        denied(UNAVAILABLE, () -> inspections.read(id(receipt)));
        // A different organization cannot use another scope's unreconciled capacity.
        fixture.scope = new Scope(PERSONAL.installationId(), UUID.randomUUID());
        denied(UNAVAILABLE, this::upload);
        fixture.scope = PERSONAL;
        assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
        assertThat(inspections.read(id(receipt)).state()).isEqualTo(State.INSPECTING);
        assertThat(upload()).isNotNull();
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void replayAndCheckpointSurviveCommitUncertainty(boolean committed) {
        var receipt = upload();
        var window = cancelAndRestore(receipt);
        var reached = new AtomicBoolean();
        int before = auditCount();
        doAnswer(call -> {
            Object result = call.callRealMethod();
            assertThat(sql.queryForObject("SELECT disposal FROM recording_sources", String.class)).isEqualTo("GONE");
            assertThat(sql.queryForObject("SELECT applied_through FROM recording_replay", Integer.class)).isOne();
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM execution_audit_fact WHERE operation='ENFORCE_RETENTION'",
                    Integer.class)).isEqualTo(before + 1);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                private void failCommit() {
                    reached.set(true);
                    throw new IllegalStateException("private-commit-result");
                }
                @Override public void beforeCommit(boolean readOnly) { if (!committed) failCommit(); }
                @Override public void afterCommit() { if (committed) failCommit(); }
            });
            return result;
        }).doCallRealMethod().when(recoveryRows).advance(eq(window.restoreId()), isNull(), any());
        denied(UNAVAILABLE, () -> recovery.replay(anna.id, window.restoreId(), 10));
        assertThat(reached).isTrue();
        assertThat(fixture.objects).isEmpty();
        assertThat(stored(receipt)).isEqualTo(committed ? "CANCELLED:1:GONE" : "PENDING:0:KEEP");
        assertThat(observer().queryForObject("SELECT COUNT(*) FROM recording_replay", Integer.class))
                .isEqualTo(committed ? 1 : 0);
        assertThat(auditCount()).isEqualTo(committed ? before + 1 : before);
        denied(committed ? DENIED : UNAVAILABLE, () -> admissions.available(id(receipt)));
        assertThat(recovery.replay(anna.id, window.restoreId(), 10)).isTrue();
        assertThat(auditCount()).isEqualTo(before + 1);
        assertThat(stored(receipt)).isEqualTo("CANCELLED:1:GONE");
        assertThat(fixture.deletes).hasValue(1);
    }

    @Test void staleProtectionAndUnknownPolicyCannotDeleteWhileIndependentOwnerCommits() throws Exception {
        var first = upload();
        var active = upload();
        stage(first, 1, CANCELLED, false, null);
        stage(active, 1, RUNNING, false, null);
        stage(active, 2, UNKNOWN, true, null);
        var boris = account();
        login(boris);
        var second = upload();
        stage(second, 1, INVALID, false, null);
        login(anna);
        UUID revision = first.source().revisionId();
        history.policy = 9;
        assertThat(cleanup.preview(null, 10).eligible()).isZero();
        history.policy = 1;
        history.protections.put(revision, Protection.SCHEDULED_HOLD);
        assertThat(cleanup.preview(null, 2)).isEqualTo(new RecordingCleanupService.Preview(null, 2, 1, 1));
        history.protections.clear();
        var pool = Executors.newSingleThreadExecutor();
        var paused = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        history.afterBegin = () -> {
            if (paused.getCount() > 0) {
                paused.countDown();
                try { assertThat(release.await(45, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException e) { throw new AssertionError(e); }
            }
        };
        try {
            var worker = pool.submit(() -> cleanup.sweep(null, 1));
            assertThat(paused.await(30, TimeUnit.SECONDS)).isTrue();
            history.protections.put(revision, Protection.PRESERVATION_CONFLICT);
            assertThat(cleanup.sweep(null, 10).deleted()).isOne();
            assertThat(stored(second)).isEqualTo("INVALID:1:GONE");
            assertThat(worker.isDone()).isFalse();
            release.countDown();
            assertThat(await(worker).deferred()).isOne();
            assertThat(fixture.objects).containsOnlyKeys(revision, active.source().revisionId());
            assertThat(stored(active)).isEqualTo("UNKNOWN:2:KEEP");
            history.protections.clear();
            history.afterBegin = () -> history.version++;
            assertThat(cleanup.sweep(null, 10).deferred()).isOne();
            assertThat(fixture.objects).containsKey(revision);
            history.afterBegin = () -> {};
            assertThat(cleanup.sweep(null, 10).deleted()).isOne();
            assertThat(stored(first)).isEqualTo("CANCELLED:1:GONE");
            assertThat(fixture.objects).containsOnlyKeys(active.source().revisionId());
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void dryRunAndErasureRespectExpiryAndDoNotPublishSuccessWhenReceiptWriteFails() {
        var receipt = inspectUpload(BODY);
        time(EXPIRY.minusNanos(1));
        assertThat(cleanup.preview(null, 2).examined()).isZero();
        time(EXPIRY);
        assertThat(cleanup.preview(null, 2)).isEqualTo(new RecordingCleanupService.Preview(null, 1, 1, 0));
        assertThat(stored(receipt)).isEqualTo("PENDING:0:KEEP");
        assertThat(job(receipt)).isEqualTo("INSPECTING:0:free");
        var reached = new AtomicBoolean();
        doAnswer(call -> {
            call.callRealMethod();
            reached.set(true);
            throw new IllegalStateException("private-receipt");
        }).doCallRealMethod().when(recoveryRows).finish(eq(receipt.source().revisionId()), eq(EXPIRY));
        assertThat(cleanup.sweep(null, 2).deleted()).isZero();
        assertThat(reached).isTrue();
        assertThat(stored(receipt)).isEqualTo("PENDING:1:DELETE");
        assertThat(job(receipt)).isEqualTo("EXPIRED:1:free");
        assertThat(recovery.progress(key(receipt)).erasedAt()).isNull();
        assertThat(fixture.objects).isEmpty();
        time(EXPIRY.plusSeconds(100));
        assertThat(cleanup.sweep(null, 2).deleted()).isOne();
        assertThat(recovery.progress(key(receipt)).erasedAt()).isEqualTo(EXPIRY);
        assertThat(fixture.deletes).hasValue(1);
    }

    @Test void restoredExpiryUsesTheOriginalWindowAndCannotSkipAnUnverifiedCopy() {
        var receipt = inspectUpload(BODY);
        var revision = receipt.source().revisionId();
        time(EXPIRY);
        assertThat(cleanup.sweep(null, 10).deleted()).isOne();
        var window = history.certify(anna.id, PERSONAL, List.of(saved(receipt, 0L, Copy.VERIFIED_EXCLUDED)));
        restorePending(receipt, 0);
        sql.update("UPDATE recording_inspections SET state='INSPECTING',stage_version=0");
        fixture.reset();
        fixture.objects.put(revision, BODY.clone());
        time(EXPIRY.plusSeconds(60));
        denied(INVALID_EVIDENCE, () -> recovery.replay(anna.id, window.restoreId(), 1));
        assertThat(fixture.objects).containsKey(revision);
        assertThat(stored(receipt)).isEqualTo("PENDING:0:KEEP");
        denied(UNAVAILABLE, () -> inspections.read(id(receipt)));
        fixture.objects.clear(); // Re-import the certified copy with the excluded file absent.
        assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
        assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
        assertThat(stored(receipt)).isEqualTo("PENDING:1:GONE");
        assertThat(job(receipt)).isEqualTo("EXPIRED:1:free");
        assertThat(inspections.read(id(receipt)).state()).isEqualTo(State.EXPIRED);
        assertThat(project(new RecordingStateReader.Snapshot(1, PERSONAL, receipt.source(), revision, 1, Step.EXPIRED))
                .status().state()).isEqualTo(RecordingStatus.State.EXPIRED);
        assertStatusUnavailable(new RecordingStateReader.Snapshot(1, PERSONAL, receipt.source(), revision, 1,
                Step.DEFINITIVE_FAILURE));
        denied(EXPIRED, () -> admissions.available(id(receipt)));
        assertThat(recovery.progress(key(receipt)).erasedAt()).isEqualTo(EXPIRY);
        assertThat(fixture.deletes).hasValue(0);
    }

    @Test void recoveryChecksExistingReceiptBeforeDeletingAndKeepsTraceFreeOfPrivateEvidence() {
        var receipt = upload();
        var window = cancelAndRestore(receipt);
        var revision = receipt.source().revisionId();
        sql.update("""
                INSERT INTO recording_removals(revision_id, stage_version, purpose_version, protection_version,
                    started_at, audit_id) VALUES(UUID_TO_BIN(?),1,1,7,0,UUID_TO_BIN(UUID()))
                """, revision.toString());
        denied(INVALID_EVIDENCE, () -> recovery.replay(anna.id, window.restoreId(), 1));
        assertThat(fixture.objects).containsKey(revision);
        sql.update("DELETE FROM recording_removals");
        var messages = traceSql(() -> {
            history.unavailable = true;
            denied(UNAVAILABLE, () -> recovery.replay(anna.id, window.restoreId(), 1));
            history.unavailable = false;
            assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
            assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
        });
        assertThat(String.join("\n", messages)).contains("INSERT INTO recording_removals", "INSERT INTO recording_replay",
                "SELECT binding, applied_through").doesNotContain("private-history", "private-lecture", window.root(),
                window.restoreId().toString(), id(receipt).toString(), revision.toString(), anna.id.toString());
        assertThat(stored(receipt)).isEqualTo("CANCELLED:1:GONE");
    }

    private List<String> traceSql(Runnable action) {
        var log = (Logger) LoggerFactory.getLogger("org.springframework.jdbc.core");
        var events = new ListAppender<ILoggingEvent>();
        Level level = log.getLevel();
        events.start();
        log.addAppender(events);
        log.setLevel(Level.TRACE);
        try {
            action.run();
            return events.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        } finally {
            log.setLevel(level);
            log.detachAppender(events);
            events.stop();
        }
    }

    @Test void dryRunLoadsOnlyItsPageAcrossMultipleOwnersAndNeverReadsMedia() {
        var first = upload();
        stage(first, 1, CANCELLED, false, null);
        login(account());
        stage(upload(), 1, INVALID, false, null);
        fixture.beforeOpen = () -> { throw new AssertionError("Unexpected object read"); };
        var small = previewReads(false);
        for (int i = 0; i < 12; i++) stage(upload(), 1, INVALID, false, null);
        assertThat(previewReads(true)).isEqualTo(small);
        assertThat(fixture.objects).hasSize(14);
        assertThat(observer().queryForObject("SELECT COUNT(*) FROM recording_removals", Integer.class)).isZero();
        assertThat(cleanup.sweep(null, 2).deleted()).isEqualTo(2);
        assertThat(stored(first)).isEqualTo("CANCELLED:1:GONE");
    }

    private long previewReads(boolean more) {
        var messages = traceSql(() -> {
            var result = cleanup.preview(null, 2);
            assertThat(result.examined()).isEqualTo(2);
            assertThat(result.eligible()).isEqualTo(2);
            assertThat(result.next() != null).isEqualTo(more);
        });
        assertThat(messages.stream().filter(m -> m.contains("ORDER BY due_at, seq LIMIT"))).hasSize(1);
        assertThat(messages.stream().filter(m -> m.contains("FROM recording_removals"))).hasSize(2);
        return messages.stream().filter(m -> m.contains("Executing prepared SQL statement")).count();
    }

    @Test void cleanupAndReplayPreserveAnUnresolvedPeerAndItsCommittedReservation() throws Exception {
        var cancelled = upload();
        var active = ready(false);
        var execution = confirm(active);
        login(anna);
        Hold hold = new Hold(execution.reservationId(), execution.confirmation(), null);
        Funds expected = new Funds(1000 - hold.amount(), hold.amount());
        sql.update("INSERT INTO balances(user_id, available_tokens, version) VALUES(UUID_TO_BIN(?),1000,0)",
                anna.id.toString());
        try {
            tx.executeWithoutResult(status -> {
                assertThat(reservations.lockFunds(anna.id)).contains(new Funds(1000, 0));
                reservations.create(hold);
                reservations.recordMovement(hold, TokenTransactionType.RESERVE, expected);
            });
            stage(active, execution.lifecycle().version() + 1, UNKNOWN, true, null);
            stage(cancelled, 1, CANCELLED, false, null);
            time(EXPIRY.plusNanos(1));
            assertThat(cleanup.preview(null, 10)).isEqualTo(new RecordingCleanupService.Preview(null, 1, 1, 0));
            assertThat(cleanup.sweep(null, 10).deleted()).isOne();
            var window = history.certify(anna.id, PERSONAL, List.of(saved(cancelled, null, Copy.INCLUDED)));
            restorePending(cancelled, 0);
            fixture.objects.put(cancelled.source().revisionId(), BODY.clone());
            denied(UNAVAILABLE, () -> confirmed.convert(execution.claim()));
            assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
            denied(CONFLICT, () -> confirmed.convert(execution.claim()));
            assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
            assertThat(stored(active)).isEqualTo("UNKNOWN:3:KEEP");
            assertThat(fixture.objects).containsOnlyKeys(active.source().revisionId());
            tx.executeWithoutResult(status -> {
                assertThat(reservations.lockFunds(anna.id)).contains(expected);
                assertThat(reservations.lockCommand(anna.id, hold.confirmation().commandId())).contains(hold);
            });
            assertThat(observer().queryForList("SELECT type FROM token_transactions", String.class))
                    .containsExactly("RESERVE");
        } finally {
            sql.update("DELETE FROM token_transactions WHERE ref_id=?", hold.id().toString());
            sql.update("DELETE FROM transcription_reservations WHERE reservation_id=UUID_TO_BIN(?)", hold.id().toString());
        }
    }

    @Test void accountCapacityChecksMultipleScopesInOneReadAndRejectsAnyGap() {
        var personal = history.certify(anna.id, PERSONAL, List.of());
        assertThat(recovery.replay(anna.id, personal.restoreId(), 1)).isTrue();
        history.otherScopes = IntStream.range(0, 8).mapToObj(i -> new Window(UUID.randomUUID(), personal.snapshot(),
                personal.lineage(), anna.id, new Scope(PERSONAL.installationId(), UUID.randomUUID()),
                0, 0, personal.root())).toList();
        denied(UNAVAILABLE, this::upload);
        for (var window : history.otherScopes) assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
        var statements = traceSql(() -> tx.executeWithoutResult(s -> recovery.requireReady(anna.id, null)));
        assertThat(statements.stream().filter(m -> m.contains("FROM recording_replay WHERE restore_id IN"))).hasSize(1);
        assertThat(upload()).isNotNull();
    }

    @Test void verifiedAbsenceIsNotPermissionToRemoveAnUnexpectedRow() {
        var receipt = upload();
        stage(receipt, 1, CANCELLED, false, null);
        assertThat(cleanup.sweep(null, 1).deleted()).isOne();
        var window = history.certify(anna.id, PERSONAL, List.of(new RecordingRecoveryFixture.Saved(
                fixture.facts.get(id(receipt)), null, Copy.INCLUDED, true)));
        fixture.objects.put(receipt.source().revisionId(), BODY.clone());
        denied(INVALID_EVIDENCE, () -> recovery.replay(anna.id, window.restoreId(), 1));
        assertThat(fixture.objects).containsKey(receipt.source().revisionId());
        // The verified database snapshot predates admission. The file backup is newer.
        sql.update("DELETE FROM recording_removals");
        sql.update("DELETE FROM recording_sources");
        int before = auditCount();
        assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
        assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
        assertThat(auditCount()).isEqualTo(before + 1);
        assertThat(fixture.objects).isEmpty();
        assertThat(slots(anna)).isZero();
        denied(DENIED, () -> admissions.available(id(receipt)));
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void restoreBeforeAdmissionPreservesCommandIdentityAndDeadline(boolean exact) throws Exception {
        byte[] original = lecture(1);
        UUID command = UUID.randomUUID();
        var receipt = admissions.admitForInspection(command, new ByteArrayInputStream(original), VIDEO);
        UUID revision = receipt.source().revisionId();
        stage(receipt, 1, CANCELLED, false, null);
        assertThat(cleanup.sweep(null, 10).deleted()).isOne();
        var window = history.certify(anna.id, PERSONAL, List.of(new RecordingRecoveryFixture.Saved(
                fixture.facts.get(id(receipt)), null, Copy.INCLUDED, true)));
        sql.update("DELETE FROM recording_removals");
        sql.update("DELETE FROM recording_sources");
        sql.update("DELETE FROM recording_admission_owners WHERE owner_id=UUID_TO_BIN(?)", anna.id.toString());
        fixture.reset();
        var store = Files.createDirectory(mediaRoot.resolve("mixed-store"));
        Files.write(store.resolve(revision.toString()), original);
        assertThat(replayAfterRestart(window, 1, store)).isTrue();
        assertThat(replayAfterRestart(window, 1, store)).isTrue();
        assertThat(store.resolve(revision.toString())).doesNotExist();
        time(START.plusSeconds(3600));
        if (exact) {
            assertThat(admissions.admitForInspection(command, new ByteArrayInputStream(original), VIDEO)).isEqualTo(receipt);
        } else {
            byte[] changed = original.clone();
            changed[changed.length - 1] ^= 1;
            denied(CONFLICT, () -> admissions.admitForInspection(command, new ByteArrayInputStream(changed), VIDEO));
        }
        denied(CONFLICT, () -> admissions.admit(command, new ByteArrayInputStream(original)));
        denied(DENIED, () -> admissions.available(id(receipt)));
        assertThat(stored(receipt)).isEqualTo("CANCELLED:1:GONE");
        assertThat(job(receipt)).isEqualTo("CLOSED:1:free");
        assertThat(slots(anna)).isZero();
        assertThat(worker.inspect(null, 10).examined()).isZero();
        assertThat(fixture.objects).isEmpty();
    }

    @Test void restoreRejectedVideoRetiresInspectionAndReportsOriginalResult() throws Exception {
        byte[] original = lecture(0);
        var receipt = inspectUpload(original);
        UUID revision = receipt.source().revisionId();
        assertThat(worker.inspect(null, 1).published()).isOne();
        assertThat(inspections.read(id(receipt)).state()).isEqualTo(State.INVALID_SOURCE);
        assertThat(cleanup.sweep(null, 10).deleted()).isOne();
        var window = history.certify(anna.id, PERSONAL, List.of(saved(receipt, 0L, Copy.INCLUDED)));
        restorePending(receipt, 0);
        sql.update("UPDATE recording_inspections SET state='INSPECTING',stage_version=0");
        fixture.reset();
        fixture.objects.put(revision, original);
        assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
        assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
        assertThat(stored(receipt)).isEqualTo("INVALID:1:GONE");
        assertThat(job(receipt)).isEqualTo("INVALID_SOURCE:1:free");
        assertThat(inspections.read(id(receipt)).state()).isEqualTo(State.INVALID_SOURCE);
        assertThat(worker.inspect(null, 10).examined()).isZero();
        assertThat(worker.inspect(null, 10).examined()).isZero();
        assertThat(fixture.objects).isEmpty();
    }

    @Test void cleanupResumesWithFreshClearanceAfterScheduledHold() {
        var receipt = inspectUpload(BODY);
        UUID revision = receipt.source().revisionId();
        stage(receipt, 1, CANCELLED, false, null);
        history.afterBegin = () -> {
            history.protections.put(revision, Protection.SCHEDULED_HOLD);
            history.version++;
        };
        assertThat(cleanup.sweep(null, 10).deferred()).isOne();
        assertThat(fixture.objects).containsKey(revision);
        assertThat(recovery.progress(key(receipt)).erasedAt()).isNull();
        history.afterBegin = () -> {};
        assertThat(cleanup.preview(null, 10).eligible()).isZero();
        history.protections.clear();
        history.version++;
        time(START.plusSeconds(3600));
        assertThat(cleanup.sweep(null, 10).deleted()).isOne();
        time(START.plusSeconds(90000));
        assertThat(cleanup.sweep(null, 10).examined()).isZero();
        assertThat(stored(receipt)).isEqualTo("CANCELLED:1:GONE");
        assertThat(recovery.progress(key(receipt)).erasedAt()).isEqualTo(START.plusSeconds(3600));
        assertThat(fixture.objects).isEmpty();
        assertThat(fixture.deletes).hasValue(1);
    }

    @Test void cleanupReauthorizationKeepsTheFirstPhysicalErasureAfterLostReply() {
        var receipt = inspectUpload(BODY);
        UUID revision = receipt.source().revisionId();
        stage(receipt, 1, CANCELLED, false, null);
        fixture.loseDeleteAck = true;
        assertThat(cleanup.sweep(null, 1).deferred()).isOne();
        assertThat(fixture.objects).isEmpty();
        assertThat(stored(receipt)).isEqualTo("CANCELLED:1:DELETE");
        history.protections.put(revision, Protection.SCHEDULED_HOLD);
        history.version++;
        fixture.loseDeleteAck = false;
        time(START.plusSeconds(90000));
        assertThat(cleanup.sweep(null, 1).deferred()).isOne();
        history.protections.clear();
        history.version++;
        assertThat(cleanup.preview(null, 1).eligible()).isOne();
        assertThat(cleanup.sweep(null, 1).deleted()).isOne();
        assertThat(cleanup.sweep(null, 1).examined()).isZero();
        assertThat(fixture.deletes).hasValue(1);
        assertThat(recovery.progress(key(receipt)).erasedAt()).isEqualTo(START);
        assertThat(recovery.progress(key(receipt)).backupDeadline()).isEqualTo(START.plus(Duration.ofDays(30)));
        assertThat(job(receipt)).isEqualTo("CLOSED:1:free");
    }

    @ParameterizedTest @EnumSource(value = Outcome.class, names = {"PENDING", "FAILED"})
    void httpQuotaIgnoresRestoredRemovalsAfterClockCorrection(Outcome outcome) throws Exception {
        // Align the corrected clock with the wall clock used by the HTTP session.
        time(Instant.now().minus(Duration.ofHours(24)).plusSeconds(1));
        var receipt = ready(false);
        var revision = receipt.source().revisionId();
        var original = fixture.objects.get(revision);
        if (outcome == FAILED) {
            stage(receipt, 2, RUNNING, false, null);
            stage(receipt, 3, FAILED, false, null);
        }
        assertThat(rows.occupied(anna.id, clock.instant(), 3)).isOne();
        time(receipt.expiresAt());
        assertThat(cleanup.sweep(null, 1).deleted()).isOne();
        var removed = tx.execute(s -> rows.lock(anna.id, id(receipt)).orElseThrow().fact());
        assertThat(removed.outcome()).isEqualTo(outcome);
        var window = history.certify(anna.id, PERSONAL, List.of(
                new RecordingRecoveryFixture.Saved(removed, null, Copy.INCLUDED, true)));
        sql.update("DELETE FROM recording_removals");
        sql.update("DELETE FROM recording_sources");
        fixture.reset();
        fixture.objects.put(revision, original);
        assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
        assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
        assertThat(fixture.objects).isEmpty();
        assertThat(rows.occupied(anna.id, clock.instant(), 3)).isZero();

        time(receipt.expiresAt().minusSeconds(1));
        denied(DENIED, () -> admissions.available(id(receipt)));
        int occupied = rows.occupied(anna.id, clock.instant(), 3);
        String token = authorization();
        for (int i = 0; i < 2; i++) expect(upload(token, UUID.randomUUID().toString(), BODY), 202);
        String third = UUID.randomUUID().toString();
        var accepted = expect(upload(token, third, BODY), 202);
        assertThat(occupied).isZero();
        assertThat(expect(upload(token, UUID.randomUUID().toString(), BODY), 429).path("type").asText())
                .endsWith("/recording-limit-reached");
        time(receipt.expiresAt());
        assertThat(expect(upload(token, third, BODY), 202)).isEqualTo(accepted);
        assertThat(rows.occupied(anna.id, clock.instant(), 4)).isEqualTo(3);
        assertThat(fixture.objects).hasSize(3).doesNotContainKey(revision);
    }

    @Test void httpAdmissionRecoversOriginalReceiptAndRejectsChangedSubmissionAfterRestore() throws Exception {
        time(Instant.now());
        String token = authorization();
        String command = UUID.randomUUID().toString();
        var first = expect(upload(token, command, BODY), 202);
        UUID recording = UUID.fromString(first.path("recordingId").asText());
        var receipt = admissions.available(recording);
        stage(receipt, 1, CANCELLED, false, null);
        assertThat(cleanup.sweep(null, 1).deleted()).isOne();
        var window = history.certify(anna.id, PERSONAL, List.of(new RecordingRecoveryFixture.Saved(
                fixture.facts.get(recording), null, Copy.VERIFIED_EXCLUDED, true)));
        sql.update("DELETE FROM recording_removals");
        sql.update("DELETE FROM recording_sources");
        expect(upload(token, command, BODY), 503);
        assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
        assertThat(expect(upload(token, command, BODY), 202)).isEqualTo(first);
        assertThat(expect(upload(token, command, new byte[]{1, 2}), 409).path("type").asText())
                .endsWith("/idempotency-conflict");
        expect(send(UPLOAD, token, command, "x.mp4", "audio/mp4", BodyPublishers.ofByteArray(BODY)), 409);
        assertThat(slots(anna)).isZero();
        assertThat(fixture.objects).isEmpty();
        for (int i = 0; i < 3; i++) expect(upload(token, UUID.randomUUID().toString(), BODY), 202);
        expect(upload(token, UUID.randomUUID().toString(), BODY), 429);
        assertThat(expect(upload(token, command, BODY), 202)).isEqualTo(first);
        fixture.scope = new Scope(PERSONAL.installationId(), UUID.randomUUID());
        expect(upload(token, command, BODY), 403);
        assertThat(slots(anna)).isEqualTo(3);
        assertThat(job(receipt)).isEqualTo("CLOSED:1:free");
    }

    @Test void restoreMissingAdmissionRollsBackReceiptInspectionAndCheckpointTogether() {
        UUID command = UUID.randomUUID();
        var receipt = admissions.admitForInspection(command, new ByteArrayInputStream(BODY), VIDEO);
        var revision = receipt.source().revisionId();
        stage(receipt, 1, CANCELLED, false, null);
        assertThat(cleanup.sweep(null, 1).deleted()).isOne();
        var window = history.certify(anna.id, PERSONAL, List.of(new RecordingRecoveryFixture.Saved(
                fixture.facts.get(id(receipt)), null, Copy.INCLUDED, true)));
        sql.update("DELETE FROM recording_removals");
        sql.update("DELETE FROM recording_sources");
        fixture.reset();
        fixture.objects.put(revision, BODY.clone());
        int before = auditCount();
        var reached = new AtomicBoolean();
        doAnswer(call -> {
            call.callRealMethod();
            assertThat(sql.queryForObject("""
                    SELECT COUNT(*) FROM recording_sources s JOIN recording_removals r USING (revision_id)
                    JOIN recording_inspections i USING (revision_id)
                    WHERE s.disposal='GONE' AND r.erased_at IS NOT NULL AND i.state='CLOSED'
                    """, Integer.class)).isOne();
            assertThat(sql.queryForObject("SELECT applied_through FROM recording_replay", Integer.class)).isOne();
            reached.set(true);
            throw new IllegalStateException("private-restore");
        }).doCallRealMethod().when(recoveryRows).advance(eq(window.restoreId()), isNull(), any());
        denied(UNAVAILABLE, () -> recovery.replay(anna.id, window.restoreId(), 1));
        assertThat(reached).isTrue();
        assertThat(fixture.objects).isEmpty();
        assertThat(auditCount()).isEqualTo(before);
        assertThat(observer().queryForObject("""
                SELECT (SELECT COUNT(*) FROM recording_sources) + (SELECT COUNT(*) FROM recording_removals)
                     + (SELECT COUNT(*) FROM recording_inspections) + (SELECT COUNT(*) FROM recording_replay)
                """, Integer.class)).isZero();
        denied(UNAVAILABLE, () -> admissions.admitForInspection(command, new ByteArrayInputStream(BODY), VIDEO));
        var messages = traceSql(() -> assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue());
        assertThat(String.join("\n", messages)).contains("INSERT INTO recording_sources", "INSERT INTO recording_inspections")
                .doesNotContain(command.toString(), revision.toString(), history.read(window, 1).removal().intent()
                        .submission().digest(), "private-restore");
        assertThat(admissions.admitForInspection(command, new ByteArrayInputStream(BODY), VIDEO)).isEqualTo(receipt);
        assertThat(auditCount()).isEqualTo(before + 1);
        assertThat(fixture.deletes).hasValue(1);
    }

    @Test void restoreNeverOverwritesAnOccupiedCommandOrAcceptsSubstitutedAdmissionEvidence() {
        UUID command = UUID.randomUUID();
        var receipt = upload(command);
        stage(receipt, 1, CANCELLED, false, null);
        assertThat(cleanup.sweep(null, 1).deleted()).isOne();
        var fact = fixture.facts.get(id(receipt));
        sql.update("DELETE FROM recording_removals");
        sql.update("DELETE FROM recording_sources");
        fixture.reset();
        var other = upload(command);
        var window = history.certify(anna.id, PERSONAL, List.of(
                new RecordingRecoveryFixture.Saved(fact, null, Copy.INCLUDED, true)));
        fixture.objects.put(receipt.source().revisionId(), BODY.clone());
        denied(CONFLICT, () -> recovery.replay(anna.id, window.restoreId(), 1));
        var entry = history.read(window, 1);
        var intent = entry.removal().intent();
        var replacement = new RecordingRemovalJournal.Submission(UUID.randomUUID(), intent.submission().bytes(),
                intent.submission().digest(), null);
        var changed = new RecordingRemovalJournal.Intent(fact, intent.policy(), intent.protectionVersion(),
                intent.startedAt(), replacement);
        history.write(history.root.resolve("entry-1"), new RecordingRemovalJournal.Entry(
                new RecordingRemovalJournal.Removal(changed, entry.removal().erasedAt()),
                null, null, Copy.INCLUDED, entry.nextDigest()));
        denied(INVALID_EVIDENCE, () -> recovery.replay(anna.id, window.restoreId(), 1));
        assertThat(fixture.objects).containsOnlyKeys(receipt.source().revisionId(), other.source().revisionId());
        assertThat(stored(other)).isEqualTo("PENDING:0:KEEP");
        assertThat(observer().queryForObject("SELECT COUNT(*) FROM recording_replay", Integer.class)).isZero();
        denied(UNAVAILABLE, () -> upload(command));
    }

    @ParameterizedTest @EnumSource(value = Outcome.class, names = {"DELIVERED", "FAILED"})
    void restoreProcessingOutcomeCannotLeaveAnOldInspectionDue(Outcome outcome) throws Exception {
        var receipt = ready(false);
        UUID revision = receipt.source().revisionId();
        var original = fixture.objects.get(revision);
        UUID transcript = outcome == DELIVERED ? UUID.randomUUID() : null;
        stage(receipt, 2, RUNNING, false, null);
        stage(receipt, 3, outcome, false, transcript);
        if (outcome == FAILED) time(EXPIRY);
        assertThat(cleanup.sweep(null, 1).deleted()).isOne();
        var window = history.certify(anna.id, PERSONAL, List.of(saved(receipt, 0L, Copy.INCLUDED)));
        restorePending(receipt, 0);
        sql.update("""
                UPDATE recording_inspections SET state='INSPECTING', stage_version=0, tracks=JSON_ARRAY(),
                    selected_stream=NULL, ticks=NULL, ticks_per_second=NULL, claim_id=UUID_TO_BIN(UUID()), claim_until=0
                """);
        fixture.reset();
        fixture.objects.put(revision, original);
        assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
        assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
        assertThat(stored(receipt)).isEqualTo(outcome + ":3:GONE");
        assertThat(job(receipt)).isEqualTo(outcome == DELIVERED ? "CLOSED:3:free" : "EXPIRED:3:free");
        assertThat(worker.inspect(null, 10).examined()).isZero();
        if (outcome == DELIVERED) {
            assertThat(observer().queryForObject("SELECT BIN_TO_UUID(transcript_id) FROM recording_sources",
                    String.class)).isEqualToIgnoringCase(transcript.toString());
        }
    }

    @Test void restoredCancellationCannotReopenOriginal() {
        Receipt first = upload();
        assertThat(admissions.available(id(first))).isEqualTo(first);
        sql.execute("CREATE TABLE prior_sources AS SELECT * FROM recording_sources");
        try {
            stage(first, 1, CANCELLED, false, null);
            assertThat(cleanup.sweep(null, 10).deleted()).isOne();
            denied(DENIED, () -> admissions.available(id(first)));
            sql.update("""
                    UPDATE recording_sources s JOIN prior_sources p USING(revision_id)
                    SET s.phase=p.phase, s.stage_version=p.stage_version, s.disposal=p.disposal
                    """);
            Window window = history.certify(anna.id(), PERSONAL, List.of(new RecordingRecoveryFixture.Saved(
                    new Fact(1, first.source(), 0, PENDING, false, null), null, RecordingRemovalJournal.Copy.INCLUDED)));
            sql.update("DELETE FROM recording_removals");
            fixture.reset();
            fixture.objects.put(first.source().revisionId(), BODY.clone());
            assertThat(stored(first)).isEqualTo("PENDING:0:KEEP");
            denied(UNAVAILABLE, () -> admissions.available(id(first)));
            assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
            assertThat(recovery.replay(anna.id, window.restoreId(), 1)).isTrue();
            denied(DENIED, () -> admissions.available(id(first)));
            assertThat(stored(first)).isEqualTo("CANCELLED:1:GONE");
            assertThat(fixture.deletes).hasValue(1);
        } finally {
            sql.execute("DROP TABLE prior_sources");
        }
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
            var withInspection = Flyway.configure().dataSource(source).target("187").load();
            assertThat(withInspection.migrate().migrationsExecuted).isOne();
            assertThat(withInspection.migrate().migrationsExecuted).isZero();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM recording_inspections", Integer.class)).isZero();
            assertThat(db.update(insert, owner.toString(), UUID.randomUUID().toString(), 1)).isOne();
            var recoverySchema = Flyway.configure().dataSource(source).target("188").load();
            assertThat(recoverySchema.migrate().migrationsExecuted).isOne();
            assertThat(recoverySchema.migrate().migrationsExecuted).isZero();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM recording_sources", Integer.class)).isEqualTo(2);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM recording_removals", Integer.class)).isZero();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM recording_replay", Integer.class)).isZero();
            assertThat(db.update(insert, owner.toString(), UUID.randomUUID().toString(), 1)).isOne();
            assertThatThrownBy(() -> db.update("""
                    INSERT INTO recording_inspections(revision_id,media_format,mime,state,tracks,selected_stream,
                        ticks,ticks_per_second)
                    SELECT revision_id,'MP4','video/mp4','READY',JSON_ARRAY(),0,7201,1 FROM recording_sources
                    """)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(db.update("""
                    INSERT INTO recording_inspections(revision_id,media_format,mime,state,tracks)
                    SELECT revision_id,'MP4','video/mp4','INSPECTING',JSON_ARRAY() FROM recording_sources
                    """)).isEqualTo(3);
            var closed = Flyway.configure().dataSource(source).target("189").load();
            assertThat(closed.migrate().migrationsExecuted).isOne();
            assertThat(closed.migrate().migrationsExecuted).isZero();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM recording_inspections WHERE state='INSPECTING' " +
                    "AND due_at IS NOT NULL", Integer.class)).isEqualTo(3);
            assertThat(db.update("UPDATE recording_inspections SET state='CLOSED',stage_version=1 ORDER BY seq LIMIT 1"))
                    .isOne();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM recording_inspections WHERE due_at IS NULL",
                    Integer.class)).isOne();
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
                AND disposal <> 'GONE'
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
        // Move the most recent GONE receipt inside the expiry range alongside the live upload.
        assertThat(rows.occupied(anna.id, START.minusSeconds(2), 3)).isOne();
        assertThat(cleanup.sweep(null, 10).deleted()).isOne();
        assertThat(rows.due(null, EXPIRY, 11)).hasSize(11);
        sql.update("""
                INSERT INTO recording_inspections(revision_id,media_format,mime,state,tracks)
                SELECT revision_id,'MP4','video/mp4','INSPECTING',JSON_ARRAY()
                FROM recording_sources WHERE disposal='KEEP'
                """);
        sql.queryForList("ANALYZE TABLE recording_inspections");
        var scan = sql.queryForList("""
                EXPLAIN SELECT BIN_TO_UUID(s.owner_id), BIN_TO_UUID(s.installation_id), BIN_TO_UUID(s.organization_id),
                    BIN_TO_UUID(s.recording_id), BIN_TO_UUID(i.revision_id), i.due_at, i.seq
                FROM recording_inspections i FORCE INDEX (ix_inspection_due)
                STRAIGHT_JOIN recording_sources s ON s.revision_id=i.revision_id
                WHERE i.due_at<=? ORDER BY i.due_at, i.seq LIMIT 11
                """, START.getEpochSecond());
        assertThat(scan.get(0).get("key")).isEqualTo("ix_inspection_due");
        assertThat(String.valueOf(scan.get(0).get("Extra"))).doesNotContain("filesort");
        assertThat(scan.get(1).get("type")).isEqualTo("eq_ref");
        var page = jobs.due(null, START, 11);
        assertThat(page).hasSize(11);
        assertThat(jobs.due(page.get(10).cursor(), START, 11)).hasSize(11).doesNotContainAnyElementsOf(page);
    }

    private static final Media VIDEO = new Media(Format.MP4, "video/mp4");

    private byte[] lecture(int count) throws Exception {
        var args = new ArrayList<>(List.of("ffmpeg", "-nostdin", "-v", "error",
                "-f", "lavfi", "-i", "color=s=32x32:d=0.5"));
        if (count > 0) args.addAll(List.of("-f", "lavfi", "-i", "sine=duration=0.5:sample_rate=16000"));
        if (count > 1) args.addAll(List.of("-f", "lavfi", "-i", "sine=duration=0.75:sample_rate=16000"));
        for (int i = 0; i <= count; i++) args.addAll(List.of("-map", Integer.toString(i)));
        if (count > 0) args.addAll(List.of("-metadata:s:a:0", "language=eng"));
        if (count > 1) args.addAll(List.of("-metadata:s:a:1", "language=rus"));
        String name = "synthetic-" + count + ".mp4";
        args.addAll(List.of("-c:v", "mpeg4", "-threads", "1", "-metadata", "title=private-lecture", name));
        return generate(args, name);
    }

    private byte[] generate(List<String> args, String name) throws Exception {
        var builder = new ProcessBuilder(args).directory(mediaRoot.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();
        Process process = builder.start();
        try {
            assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).isZero();
            return Files.readAllBytes(mediaRoot.resolve(name));
        } finally {
            if (process.isAlive()) process.destroyForcibly().onExit().join();
        }
    }

    private Receipt inspectUpload(byte[] bytes) {
        return admissions.admitForInspection(UUID.randomUUID(), new ByteArrayInputStream(bytes), VIDEO);
    }

    private RecordingInspectionService.Evidence quote(Receipt source, long version) {
        return tx.execute(status -> inspections.forQuote(id(source), source.source().revisionId(), version));
    }

    private String job(Receipt receipt) {
        return observer().queryForObject("""
                SELECT CONCAT(state,':',stage_version,':',IF(claim_id IS NULL,'free','claimed'))
                FROM recording_inspections WHERE revision_id=UUID_TO_BIN(?)
                """, String.class, receipt.source().revisionId().toString());
    }

    private Receipt ready(boolean video) throws Exception {
        if (!video) {
            byte[] wav = generate(List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                    "sine=duration=0.5:sample_rate=16000", "lecture.wav"), "lecture.wav");
            var source = admissions.admitForInspection(UUID.randomUUID(), new ByteArrayInputStream(wav),
                    new Media(Format.WAV, "audio/wav"));
            assertThat(worker.inspect(null, 1).published()).isOne();
            return source;
        }
        var source = inspectUpload(lecture(2));
        assertThat(worker.inspect(null, 1).published()).isOne();
        inspections.select(id(source), source.source().revisionId(), 1, 1);
        assertThat(worker.inspect(null, 1).published()).isOne();
        return source;
    }

    private Execution confirm(Receipt receipt) {
        long version = inspections.read(id(receipt)).version();
        var selected = quote(receipt, version);
        var offer = TranscriptionQuote.issue(selected.source(), START, 10);
        var consent = new TranscriptionQuote.Confirmation(UUID.randomUUID(), offer, clock.instant());
        var hold = new OpenReservation(UUID.randomUUID(), consent);
        stage(receipt, version + 1, RUNNING, false, null);
        fixture.located = receipt.source();
        fixture.execution = new Execution(new Claim(UUID.randomUUID(), UUID.randomUUID()),
                fixture.facts.get(id(receipt)), version, consent, hold.id(), hold, CONFIGURATION, clock.instant());
        SecurityContextHolder.clearContext();
        return fixture.execution;
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void confirmedRouteSendsTheInspectedAudioOnceEvenAcrossUploadExpiry(boolean video) throws Exception {
        assertThat(tx.execute(status -> access.requireReader()).quizCreator()).isFalse();
        var receipt = ready(video);
        time(EXPIRY.minusSeconds(1));
        var execution = confirm(receipt);
        var claim = execution.claim();
        var dispatch = UUID.randomUUID();
        var deadline = EXPIRY.plusSeconds(599);
        var expected = new RecordingConverter.Stage(id(receipt), receipt.source().revisionId(),
                video ? Format.MP4 : Format.WAV, video ? "video/mp4" : "audio/wav",
                video ? 1 : 0, claim.stageId(), CONFIGURATION, deadline);
        fixture.plan = segment -> {
            assertThat(segment.stage()).isEqualTo(expected);
            assertThat(segment.ordinal()).isOne();
            return new RecordingConverter.Dispatch(dispatch);
        };
        doAnswer(call -> {
            Fixture.outsideTransaction();
            MediaTranscriptionService.Request request = call.getArgument(0);
            assertThat(request.chunk().recordingId()).isEqualTo(id(receipt));
            assertThat(request.chunk().duration()).isEqualTo(Duration.ofMillis(video ? 750 : 500));
            assertThat(request.invocation().stageId()).isEqualTo(claim.stageId());
            assertThat(request.invocation().dispatchId()).isEqualTo(dispatch);
            assertThat(request.deadline()).isEqualTo(deadline);
            return new MediaTranscriptionService.Result(request.invocation(),
                    MediaTranscriptionService.DispatchState.DISPATCHED,
                    new MediaTranscriptionService.ProviderTranscript("Private lecture output"));
        }).when(transcription).transcribe(any());
        time(EXPIRY.plusSeconds(10));
        var timer = metrics.timer("recording.routing", "outcome", "COMPLETE");
        long before = timer.count();
        var result = traceConfirmedRoute(receipt, execution);
        verify(converter).convert(eq(expected), any(), any());
        verify(transcription).transcribe(any());
        assertThat(result.text()).isEqualTo("Private lecture output");
        assertThat(result.parts()).hasSize(1);
        assertThat(stored(receipt)).isEqualTo("RUNNING:" + (execution.inspectionVersion() + 1) + ":KEEP");
        assertThat(timer.count()).isEqualTo(before + 1);
        assertThat(claim + " " + execution + " " + execution.funding() + " " + result)
                .doesNotContain(anna.id().toString(), id(receipt).toString(), claim.claimId().toString(),
                        execution.reservationId().toString(), "Private lecture output");
    }

    private RecordingConverter.Conversion traceConfirmedRoute(Receipt receipt, Execution execution) {
        Logger log = (Logger) LoggerFactory.getLogger("org.springframework.jdbc.core");
        var events = new ListAppender<ILoggingEvent>();
        Level level = log.getLevel();
        events.start();
        log.addAppender(events);
        log.setLevel(Level.TRACE);
        RecordingConverter.Conversion result;
        try {
            result = confirmed.convert(execution.claim());
            fixture.execution = null;
            denied(DENIED, () -> confirmed.convert(execution.claim()));
        } finally {
            log.setLevel(level);
            log.detachAppender(events);
            events.stop();
        }
        String logs = events.list.stream().map(ILoggingEvent::getFormattedMessage)
                .collect(java.util.stream.Collectors.joining("\n"));
        var request = result.parts().get(0).request();
        assertThat(logs).contains("FROM recording_sources", "FROM recording_inspections")
                .doesNotContain(anna.id().toString(), id(receipt).toString(), receipt.source().revisionId().toString(),
                        request.invocation().dispatchId().toString(), request.invocation().stageId().toString(),
                        execution.claim().claimId().toString(), execution.reservationId().toString(), result.text());
        assertThat(metrics.find("recording.routing").timers()).isNotEmpty().allSatisfy(timer ->
                assertThat(timer.getId().getTags()).extracting(io.micrometer.core.instrument.Tag::getKey)
                        .containsExactly("outcome"));
        return result;
    }

    @Test void confirmedRouteDoesNotTreatAdmissionSelectionOrAnOfferAsFunding() throws Exception {
        var source = inspectUpload(lecture(2));
        var claim = new Claim(UUID.randomUUID(), UUID.randomUUID());
        denied(DENIED, () -> confirmed.convert(claim));
        fixture.located = source.source();
        denied(CONFLICT, () -> confirmed.convert(claim));
        assertThat(worker.inspect(null, 1).published()).isOne();
        assertThat(inspections.read(id(source)).state()).isEqualTo(State.TRACK_SELECTION_REQUIRED);
        denied(CONFLICT, () -> confirmed.convert(claim));
        inspections.select(id(source), source.source().revisionId(), 1, 1);
        denied(CONFLICT, () -> confirmed.convert(claim));
        assertThat(worker.inspect(null, 1).published()).isOne();
        assertThat(TranscriptionQuote.issue(quote(source, 3).source(), START, 10).amount()).isPositive();
        denied(CONFLICT, () -> confirmed.convert(claim));
        assertThat(stored(source)).isEqualTo("PENDING:3:KEEP");
        stage(source, 4, RUNNING, false, null);
        denied(DENIED, () -> confirmed.convert(claim));
        verifyNoInteractions(converter);
    }

    @Test void confirmedRouteChecksTheActualOwnerCurrentMembershipAndGrantAgainAfterOpening() throws Exception {
        var other = account();
        var organization = new Scope(PERSONAL.installationId(), UUID.randomUUID());
        fixture.scope = organization;
        var receipt = ready(true);
        var execution = confirm(receipt);
        var source = receipt.source();
        fixture.located = new Source(id(receipt), source.revisionId(), other.id(), organization, START);
        denied(DENIED, () -> confirmed.convert(execution.claim()));
        fixture.located = new Source(id(receipt), UUID.randomUUID(), anna.id(), organization, START);
        denied(DENIED, () -> confirmed.convert(execution.claim()));
        fixture.located = source;
        fixture.scope = new Scope(organization.installationId(), UUID.randomUUID());
        denied(DENIED, () -> confirmed.convert(execution.claim()));
        fixture.scope = new Scope(UUID.randomUUID(), organization.organizationId());
        denied(DENIED, () -> confirmed.convert(execution.claim()));
        fixture.scope = organization;
        fixture.beforeOpen = () -> assertThat(observer().update(
                "DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", anna.id.toString())).isOne();
        denied(DENIED, () -> confirmed.convert(execution.claim()));
        assertThat(observer().queryForObject("SELECT COUNT(*) FROM user_roles WHERE user_id=UUID_TO_BIN(?)",
                Integer.class, anna.id.toString())).isZero();
        denied(DENIED, () -> confirmed.convert(execution.claim()));
        assertThat(stored(receipt)).isEqualTo("RUNNING:4:KEEP");
        verifyNoInteractions(converter);
    }

    @Test void confirmedRouteRejectsStaleSelectionsEvenAfterReturningToTheSameTrack() throws Exception {
        var receipt = ready(true);
        var revision = receipt.source().revisionId();
        var original = quote(receipt, 3);
        inspections.select(id(receipt), revision, 3, 0);
        assertThat(worker.inspect(null, 1).published()).isOne();
        var other = quote(receipt, 5);
        inspections.select(id(receipt), revision, 5, 1);
        assertThat(worker.inspect(null, 1).published()).isOne();
        var current = confirm(receipt);
        var claim = current.claim();
        assertThat(current.confirmation().quote().source()).isEqualTo(original.source());
        assertThat(current.inspectionVersion()).isEqualTo(7);
        fixture.execution = new Execution(claim, current.lifecycle(), original.version(), current.confirmation(),
                current.reservationId(), current.funding(), CONFIGURATION, START);
        denied(INVALID_EVIDENCE, () -> confirmed.convert(claim));

        var different = new TranscriptionQuote.Confirmation(UUID.randomUUID(),
                TranscriptionQuote.issue(other.source(), START, 10), START);
        fixture.execution = new Execution(claim, current.lifecycle(), 7, different, current.reservationId(),
                new OpenReservation(current.reservationId(), different), CONFIGURATION, START);
        denied(INVALID_EVIDENCE, () -> confirmed.convert(claim));
        fixture.execution = new Execution(claim, current.lifecycle(), 7, current.confirmation(), current.reservationId(),
                new OpenReservation(current.reservationId(), different), CONFIGURATION, START);
        denied(INVALID_EVIDENCE, () -> confirmed.convert(claim));
        fixture.execution = new Execution(claim, current.lifecycle(), 7, current.confirmation(), UUID.randomUUID(),
                current.funding(), CONFIGURATION, START);
        denied(INVALID_EVIDENCE, () -> confirmed.convert(claim));
        fixture.execution = new Execution(claim, current.lifecycle(), 7, current.confirmation(), current.reservationId(),
                null, CONFIGURATION, START);
        denied(INVALID_EVIDENCE, () -> confirmed.convert(claim));
        fixture.execution = current;
        denied(INVALID_EVIDENCE, () -> confirmed.convert(new Claim(claim.stageId(), UUID.randomUUID())));
        denied(INVALID_EVIDENCE, () -> confirmed.convert(new Claim(UUID.randomUUID(), claim.claimId())));
        verifyNoInteractions(converter);
        assertThat(stored(receipt)).isEqualTo("RUNNING:8:KEEP");
    }

    private void successfulTranscription() {
        doAnswer(call -> {
            Fixture.outsideTransaction();
            MediaTranscriptionService.Request request = call.getArgument(0);
            return new MediaTranscriptionService.Result(request.invocation(),
                    MediaTranscriptionService.DispatchState.DISPATCHED,
                    new MediaTranscriptionService.ProviderTranscript("Recorded lecture"));
        }).when(transcription).transcribe(any());
    }

    @ParameterizedTest
    @CsvSource({"-1,COMPLETE", "0,DEADLINE", "1,DEADLINE"})
    void confirmedRouteKeepsTheOriginalReceiptWhenResolutionReachesTheDeadline(long nanos, Status expected)
            throws Exception {
        var receipt = ready(false);
        var claim = confirm(receipt).claim();
        successfulTranscription();
        fixture.plan = segment -> new RecordingConverter.Dispatch(UUID.randomUUID());
        var initial = confirmed.convert(claim);
        assertThat(initial.status()).isEqualTo(Status.COMPLETE);
        var saved = initial.parts().get(0);
        var resolved = new AtomicBoolean();
        fixture.plan = segment -> {
            assertThat(segment).isEqualTo(saved.segment());
            assertThat(resolved.compareAndSet(false, true)).isTrue();
            time(START.plusSeconds(600).plusNanos(nanos));
            return saved;
        };

        var resumed = confirmed.convert(claim);

        assertThat(resolved).isTrue();
        verify(transcription).transcribe(saved.request());
        assertThat(resumed.status()).isEqualTo(expected);
        assertThat(resumed.parts()).containsExactly(saved);
        if (expected == Status.DEADLINE) {
            assertThatThrownBy(resumed::text).isInstanceOf(IllegalStateException.class);
        } else {
            assertThat(resumed.text()).isEqualTo(initial.text());
        }
        assertThat(stored(receipt)).isEqualTo("RUNNING:2:KEEP");
    }

    @ParameterizedTest
    @CsvSource({"-1,COMPLETE", "0,DEADLINE", "1,DEADLINE"})
    void confirmedRouteChecksTheBudgetBeforeSendingANewDispatch(long nanos, Status expected) throws Exception {
        var receipt = ready(false);
        var claim = confirm(receipt).claim();
        var dispatch = new RecordingConverter.Dispatch(UUID.randomUUID());
        var resolved = new AtomicBoolean();
        fixture.plan = segment -> {
            assertThat(resolved.compareAndSet(false, true)).isTrue();
            time(START.plusSeconds(600).plusNanos(nanos));
            return dispatch;
        };
        successfulTranscription();

        var result = confirmed.convert(claim);

        assertThat(resolved).isTrue();
        assertThat(result.status()).isEqualTo(expected);
        if (expected == Status.DEADLINE) {
            verifyNoInteractions(transcription);
            assertThat(result.parts()).isEmpty();
        } else {
            assertThat(result.parts()).hasSize(1);
            var request = result.parts().get(0).request();
            assertThat(request.invocation().dispatchId()).isEqualTo(dispatch.id());
            verify(transcription).transcribe(request);
        }
        assertThat(stored(receipt)).isEqualTo("RUNNING:2:KEEP");
    }

    @Test void confirmedRouteReportsDeadlineWhenTheSecondSegmentWaitsForTheSourceLock() throws Exception {
        // 805 seconds exceed one provider request after conversion to mono 16 kHz PCM.
        var wav = generate(List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                "sine=duration=805:sample_rate=8000", "-c:a", "pcm_u8", "lecture.wav"), "lecture.wav");
        var receipt = admissions.admitForInspection(UUID.randomUUID(), new ByteArrayInputStream(wav),
                new Media(Format.WAV, "audio/wav"));
        assertThat(worker.inspect(null, 1).published()).isOne();
        var claim = confirm(receipt).claim();
        var first = new CompletableFuture<MediaTranscriptionService.Request>();
        var locked = new CompletableFuture<Void>();
        fixture.plan = segment -> {
            assertThat(segment.ordinal()).isOne();
            return new RecordingConverter.Dispatch(UUID.randomUUID());
        };
        doAnswer(call -> {
            Fixture.outsideTransaction();
            MediaTranscriptionService.Request request = call.getArgument(0);
            assertThat(first.complete(request)).isTrue();
            await(locked);
            return new MediaTranscriptionService.Result(request.invocation(),
                    MediaTranscriptionService.DispatchState.DISPATCHED,
                    new MediaTranscriptionService.ProviderTranscript("First part"));
        }).when(transcription).transcribe(any());
        var deadline = metrics.timer("recording.routing", "outcome", "DEADLINE");
        var unavailable = metrics.timer("recording.routing", "outcome", "UNAVAILABLE");
        long deadlines = deadline.count();
        long outages = unavailable.count();
        var pool = Executors.newSingleThreadExecutor();
        try {
            var conversion = pool.submit(() -> confirmed.convert(claim));
            var request = first.get(60, TimeUnit.SECONDS);
            assertThat(request.chunk().ordinal()).isOne();
            assertThat(request.deadline()).isEqualTo(START.plusSeconds(600));
            tx.executeWithoutResult(status -> {
                assertThat(rows.lock(anna.id(), id(receipt))).isPresent();
                locked.complete(null);
                awaitLock("recording_sources");
                time(request.deadline());
            });

            var result = await(conversion);
            verify(transcription).transcribe(request);
            assertThat(result.parts()).singleElement().satisfies(part -> {
                assertThat(part.request()).isEqualTo(request);
                assertThat(part.result().outcome()).isEqualTo(new MediaTranscriptionService.ProviderTranscript("First part"));
            });
            assertThat(result.status()).isEqualTo(Status.DEADLINE);
            assertThatThrownBy(result::text).isInstanceOf(IllegalStateException.class);
            assertThat(deadline.count()).isEqualTo(deadlines + 1);
            assertThat(unavailable.count()).isEqualTo(outages);
            assertThat(stored(receipt)).isEqualTo("RUNNING:2:KEEP");
        } finally {
            locked.complete(null);
            pool.shutdownNow();
            assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest
    @CsvSource({"EXPIRED,DEADLINE", "UNAVAILABLE,UNAVAILABLE"})
    void confirmedRouteRollsBackResolutionBeforeClassifyingItsFailure(Failure reason, Status expected)
            throws Exception {
        var receipt = ready(false);
        var claim = confirm(receipt).claim();
        var wrote = new AtomicBoolean();
        fixture.plan = segment -> {
            assertThat(sql.update("""
                    UPDATE recording_sources SET stage_version=stage_version+1
                    WHERE recording_id=UUID_TO_BIN(?) AND phase='RUNNING' AND stage_version=2
                    """, id(receipt).toString())).isOne();
            wrote.set(true);
            // A coincident outage must keep its own classification even at the deadline.
            time(segment.stage().deadline());
            throw new Rejected(reason);
        };

        var result = confirmed.convert(claim);

        assertThat(wrote).isTrue();
        assertThat(stored(receipt)).isEqualTo("RUNNING:2:KEEP");
        assertThat(result.status()).isEqualTo(expected);
        assertThat(result.parts()).isEmpty();
        verifyNoInteractions(transcription);
    }

    @Test void confirmedRouteHonorsTheOriginalExecutionWindowAndRejectsOuterTransactions() throws Exception {
        var receipt = ready(false);
        var execution = confirm(receipt);
        var claim = execution.claim();
        tx.executeWithoutResult(status -> denied(CALLER_TRANSACTION, () -> confirmed.convert(claim)));
        denied(INVALID_INPUT, () -> confirmed.convert(new Claim(null, claim.claimId())));
        var deadline = START.plusSeconds(600);
        var opened = new AtomicInteger();
        fixture.beforeOpen = () -> {
            opened.incrementAndGet();
            time(deadline);
        };
        time(deadline.minusNanos(1));
        denied(EXPIRED, () -> confirmed.convert(claim));
        assertThat(opened).hasValue(1);
        time(deadline.plusNanos(1));
        denied(EXPIRED, () -> confirmed.convert(claim));
        assertThat(opened).hasValue(1);
        verifyNoInteractions(converter);
        assertThat(stored(receipt)).isEqualTo("RUNNING:2:KEEP");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void confirmedRouteRechecksCancellationDuringStorageOpenWithoutBlockingAnotherUpload(boolean recovery)
            throws Exception {
        var other = account();
        var receipt = ready(false);
        var claim = confirm(receipt).claim();
        var pool = Executors.newSingleThreadExecutor();
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try {
            fixture.beforeOpen = () -> {
                reached.countDown();
                try {
                    assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                }
            };
            // A delete intent denies the revision itself. A retained original still has a cancelled stage.
            var blocked = pool.submit(() -> denied(recovery ? CONFLICT : DENIED, () -> confirmed.convert(claim)));
            assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
            denied(BUSY, () -> confirmed.convert(claim));
            login(other);
            var independent = upload();
            assertThat(stored(independent)).isEqualTo("PENDING:0:KEEP");
            stage(receipt, 3, CANCELLED, recovery, null);
            assertThat(stored(receipt)).isEqualTo(recovery ? "CANCELLED:3:KEEP" : "CANCELLED:3:DELETE");
            release.countDown();
            await(blocked);
            verifyNoInteractions(converter);
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest
    @EnumSource(value = Status.class, names = {"INVALID_SOURCE", "UNAVAILABLE", "FAILED", "UNKNOWN_ACCEPTANCE"})
    void confirmedRoutePreservesConverterFailuresAndOriginalPartsEvenIfClosingFails(Status status) throws Exception {
        var receipt = ready(false);
        var execution = confirm(receipt);
        var claim = execution.claim();
        var returned = new AtomicReference<RecordingConverter.Conversion>();
        var closed = new AtomicBoolean();
        fixture.afterGuard = () -> {
            closed.set(true);
            throw new IllegalStateException("private storage path");
        };
        fixture.plan = segment -> new RecordingConverter.Dispatch(UUID.randomUUID());
        doAnswer(call -> {
            Fixture.outsideTransaction();
            RecordingConverter.Stage stage = call.getArgument(0);
            InputStream input = call.getArgument(1);
            RecordingConverter.StagePlan plan = call.getArgument(2);
            assertThat(input.readAllBytes()).isEqualTo(fixture.objects.get(receipt.source().revisionId()));
            var parts = new ArrayList<RecordingConverter.Part>();
            if (status == Status.FAILED || status == Status.UNKNOWN_ACCEPTANCE) {
                var segment = new RecordingConverter.Segment(stage, 1, Duration.ZERO, Duration.ofMillis(500), 16044);
                var dispatch = (RecordingConverter.Dispatch) plan.resolve(segment);
                var invocation = new MediaTranscriptionService.Invocation(MediaTranscriptionService.CONTRACT_VERSION,
                        claim.stageId(), dispatch.id());
                var chunk = new MediaTranscriptionService.AudioChunk(id(receipt), 1, UUID.randomUUID(),
                        segment.encodedBytes(), segment.duration());
                var request = new MediaTranscriptionService.Request(invocation, chunk, CONFIGURATION, stage.deadline());
                var result = new MediaTranscriptionService.Result(invocation,
                        MediaTranscriptionService.DispatchState.DISPATCHED, status == Status.FAILED
                        ? MediaTranscriptionService.Failure.TEMPORARY_FAILURE
                        : MediaTranscriptionService.UnknownAcceptance.INSTANCE);
                parts.add(new RecordingConverter.Part(segment, request, result));
            }
            returned.set(new RecordingConverter.Conversion(status, parts));
            return returned.get();
        }).when(converter).convert(any(), any(), any());
        var result = confirmed.convert(claim);
        assertThat(closed).isTrue();
        assertThat(result).isSameAs(returned.get());
        assertThat(result.status()).isEqualTo(status);
        assertThatThrownBy(result::text).isInstanceOf(IllegalStateException.class);
        verify(converter).convert(any(), any(), any());
        assertThat(stored(receipt)).isEqualTo("RUNNING:2:KEEP");
    }

    @Test void confirmedRouteRechecksTheGrantAfterDecodingBeforeResolvingAnyPart() throws Exception {
        var receipt = ready(false);
        var claim = confirm(receipt).claim();
        var reached = new AtomicBoolean();
        fixture.readView = bytes -> new ByteArrayInputStream(bytes) {
            @Override public int read(byte[] b, int off, int len) {
                Fixture.outsideTransaction();
                int count = super.read(b, off, len);
                if (count == -1 && reached.compareAndSet(false, true)) {
                    assertThat(observer().update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)",
                            anna.id.toString())).isOne();
                }
                return count;
            }
        };
        var result = confirmed.convert(claim);
        assertThat(reached).isTrue();
        assertThat(result.status()).isEqualTo(Status.UNAVAILABLE);
        assertThat(result.parts()).isEmpty();
        verify(converter).convert(any(), any(), any());
        assertThat(stored(receipt)).isEqualTo("RUNNING:2:KEEP");
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 1})
    void confirmedRouteStopsOnIncompleteOrOversizedStorageReads(int delta) throws Exception {
        var receipt = ready(false);
        var claim = confirm(receipt).claim();
        fixture.readView = bytes -> new ByteArrayInputStream(java.util.Arrays.copyOf(bytes, bytes.length + delta));
        var result = confirmed.convert(claim);
        assertThat(result.status()).isEqualTo(Status.UNAVAILABLE);
        assertThat(result.parts()).isEmpty();
        verify(converter).convert(any(), any(), any());
        assertThat(stored(receipt)).isEqualTo("RUNNING:2:KEEP");
    }

    @Test void confirmedRouteDoesNotRetargetAReplacedClaimDuringStorageOpen() throws Exception {
        var receipt = ready(false);
        var execution = confirm(receipt);
        fixture.beforeOpen = () -> fixture.execution = new Execution(execution.claim(), execution.lifecycle(),
                execution.inspectionVersion(), execution.confirmation(), execution.reservationId(), execution.funding(),
                new MediaTranscriptionService.ConfigurationRef(UUID.randomUUID(), 1), START);
        denied(CONFLICT, () -> confirmed.convert(execution.claim()));
        assertThat(fixture.execution).isNotEqualTo(execution);
        verifyNoInteractions(converter);
    }

    @ParameterizedTest
    @CsvSource({"MP3,audio/mpeg", "M4A,audio/mp4", "WAV,audio/wav", "MP4,video/mp4",
            "MP4,audio/mp4", "WEBM,video/webm", "WEBM,audio/webm"})
    void ingestionRoutesOnlyTheVerifiedSingleTrack(Format format, String mime) throws Exception {
        byte[] body = RecordingSamples.recording(mediaRoot, format, mime.startsWith("video/"), 1);
        var receipt = admissions.admitForInspection(UUID.randomUUID(), new ByteArrayInputStream(body),
                new Media(format, mime));
        assertThat(job(receipt)).isEqualTo("INSPECTING:0:free");
        assertThat(worker.inspect(null, 1).published()).isOne();
        assertThat(job(receipt)).isEqualTo("READY:1:free");
        assertThat(inspections.read(id(receipt)).selectedStream()).isZero();
        var evidence = quote(receipt, 1);
        assertThat(evidence.media()).isEqualTo(new Media(format, mime));
        assertThat(evidence.source().duration().ticks() * 2).isEqualTo(evidence.source().duration().ticksPerSecond());
        verifyNoInteractions(transcription, converter);
        var execution = confirm(receipt);
        successfulTranscription();
        var dispatch = UUID.randomUUID();
        fixture.plan = segment -> new RecordingConverter.Dispatch(dispatch);
        var result = confirmed.convert(execution.claim());
        assertThat(result.status()).isEqualTo(Status.COMPLETE);
        assertThat(result.text()).isEqualTo("Recorded lecture");
        assertThat(result.parts()).singleElement().satisfies(part -> {
            var stage = new RecordingConverter.Stage(id(receipt), receipt.source().revisionId(), format, mime,
                    0, execution.claim().stageId(), CONFIGURATION, START.plusSeconds(600));
            assertThat(part.segment()).isEqualTo(new RecordingConverter.Segment(stage, 1, Duration.ZERO,
                    Duration.ofMillis(500), 16_044));
            assertThat(part.request().invocation().dispatchId()).isEqualTo(dispatch);
            verify(transcription).transcribe(part.request());
        });
        assertThat(stored(receipt)).isEqualTo("RUNNING:2:KEEP");
    }

    private Receipt admitWave(Path path) throws IOException {
        try (var input = Files.newInputStream(path)) {
            return admissions.admitForInspection(UUID.randomUUID(), input, new Media(Format.WAV, "audio/wav"));
        }
    }

    @Test void ingestionAcceptsBothExactLimitsAndKeepsEveryPartBoundToOneExecution() throws Exception {
        fixture.storageDirectory = Files.createDirectory(mediaRoot.resolve("storage"));
        Path wave = mediaRoot.resolve("limit.wav");
        int samples = 7_200 * 16_000;
        RecordingSamples.writeWave(wave, 250_000_000, samples);
        var receipt = admitWave(wave);
        assertThat(receipt.bytes()).isEqualTo(250_000_000);
        assertThat(worker.inspect(null, 1).published()).isOne();
        assertThat(quote(receipt, 1).source().duration()).isEqualTo(new AudioDuration(115_200_000, 16_000));
        verifyNoInteractions(converter, transcription);

        var execution = confirm(receipt);
        fixture.plan = segment -> new RecordingConverter.Dispatch(UUID.randomUUID());
        var sent = new ArrayList<MediaTranscriptionService.Request>();
        RecordingConverter.Conversion result;
        // Read the original PCM continuously, independent of the converter's offsets and split points.
        try (var expected = Files.newInputStream(wave)) {
            expected.skipNBytes(Files.size(wave) - 2L * samples);
            doAnswer(call -> {
                Fixture.outsideTransaction();
                MediaTranscriptionService.Request request = call.getArgument(0);
                sent.add(request);
                try (var audio = prepared.open(request).orElseThrow()) {
                    assertThat(audio.format()).isEqualTo(Format.WAV);
                    assertPartAudio(expected, audio.stream(), request.chunk());
                }
                return new MediaTranscriptionService.Result(request.invocation(),
                        MediaTranscriptionService.DispatchState.DISPATCHED,
                        new MediaTranscriptionService.ProviderTranscript("Part " + sent.size()));
            }).when(transcription).transcribe(any());
            result = confirmed.convert(execution.claim());
            assertThat(expected.read()).as("All original PCM must reach the port").isEqualTo(-1);
        }
        assertThat(result.status()).isEqualTo(Status.COMPLETE);
        assertThat(result.parts()).extracting(RecordingConverter.Part::request).containsExactlyElementsOf(sent);
        assertThat(sent).hasSizeGreaterThan(1).extracting(request -> request.invocation().dispatchId())
                .doesNotHaveDuplicates();
        var stage = new RecordingConverter.Stage(id(receipt), receipt.source().revisionId(), Format.WAV, "audio/wav",
                0, execution.claim().stageId(), CONFIGURATION, START.plusSeconds(600));
        Duration offset = Duration.ZERO;
        int ordinal = 0;
        for (var part : result.parts()) {
            var segment = part.segment();
            assertThat(segment.stage()).isEqualTo(stage);
            ordinal++;
            assertThat(segment.ordinal()).isEqualTo(ordinal);
            assertThat(segment.offset()).isEqualTo(offset);
            // Mono 16-bit PCM at 16 kHz plus the WAV header.
            assertThat(segment.encodedBytes() - 44).isEqualTo(segment.duration().toNanos() * 32_000 / 1_000_000_000);
            offset = offset.plus(segment.duration());
        }
        assertThat(offset).isEqualTo(Duration.ofMinutes(120));
        assertThat(result.text().lines().toList()).containsExactlyElementsOf(
                IntStream.rangeClosed(1, ordinal).mapToObj(i -> "Part " + i).toList());
        verify(transcription, times(sent.size())).transcribe(any());
        assertThat(stored(receipt)).isEqualTo("RUNNING:2:KEEP");
    }

    private static void assertPartAudio(InputStream expected, InputStream wave,
                                        MediaTranscriptionService.AudioChunk chunk) throws IOException {
        assertThat(chunk.encodedBytes()).isBetween(46L, 25_000_000L);
        wave.skipNBytes(44); // Each prepared WAV has its own header.
        byte[] original = new byte[32 * 1024];
        byte[] actual = new byte[original.length];
        long offset = 0;
        int count;
        while ((count = wave.read(actual)) != -1) {
            int available = expected.readNBytes(original, 0, count);
            int mismatch = Arrays.mismatch(original, 0, available, actual, 0, count);
            if (mismatch >= 0) {
                fail("Part %d differs from original PCM at byte %d within the part", chunk.ordinal(), offset + mismatch);
            }
            offset += count;
        }
        assertThat(offset + 44).isEqualTo(chunk.encodedBytes());
    }

    @Test void ingestionRejectsOneExcessByteOrSampleWithoutDispatchOrAnOffer() throws Exception {
        fixture.storageDirectory = Files.createDirectory(mediaRoot.resolve("storage"));
        Path wave = mediaRoot.resolve("limit.wav");
        RecordingSamples.writeWave(wave, 250_000_000, 7_200 * 16_000);
        Files.write(wave, new byte[]{1}, StandardOpenOption.APPEND);
        denied(TOO_LARGE, () -> admitWave(wave));
        assertThat(fixture.storageDirectory).isEmptyDirectory();
        assertThat(slots(anna)).isZero();
        assertThat(worker.inspect(null, 1).examined()).isZero();

        RecordingSamples.writeWave(wave, 250_000_000, 7_200 * 16_000 + 1);
        var receipt = admitWave(wave);
        assertThat(receipt.bytes()).isEqualTo(250_000_000);
        assertThat(job(receipt)).isEqualTo("INSPECTING:0:free");
        assertThat(worker.inspect(null, 1).published()).isOne();
        assertThat(stored(receipt)).isEqualTo("INVALID:1:DELETE");
        assertThat(slots(anna)).isZero();
        denied(CONFLICT, () -> quote(receipt, 1));
        var rejected = project(inspections.read(id(receipt)).beforeOffer().orElseThrow());
        assertThat(rejected.status().state()).isEqualTo(RecordingStatus.State.INVALID_SOURCE);
        assertThat(rejected.status().actions()).isEmpty();
        assertThat(rejected.status().tracks()).isEmpty();
        assertThat(rejected.status().transcriptionOffer()).isNull();
        assertThat(rejected.activity()).isEqualTo(Activity.FAILED);
        verifyNoInteractions(converter, transcription);
    }

    @Test void ingestionRequiresCurrentAccessEvenForExactReplayAndAnAlreadySelectedTrack() throws Exception {
        byte[] body = lecture(2);
        var command = UUID.randomUUID();
        SecurityContextHolder.clearContext();
        denied(DENIED, () -> admissions.admitForInspection(command, new ByteArrayInputStream(body), VIDEO));
        assertThat(fixture.objects).isEmpty();
        login(anna);
        var receipt = admissions.admitForInspection(command, new ByteArrayInputStream(body), VIDEO);
        assertThat(worker.inspect(null, 1).published()).isOne();
        var recording = id(receipt);
        var revision = receipt.source().revisionId();
        var boris = account();
        login(boris);
        assertThat(tx.execute(ignored -> access.requireReader()).userId()).isEqualTo(boris.id());
        denied(DENIED, () -> inspections.read(recording));
        denied(DENIED, () -> inspections.select(recording, revision, 1, 1));
        assertThat(job(receipt)).isEqualTo("TRACK_SELECTION_REQUIRED:1:free");

        login(anna);
        inspections.select(recording, revision, 1, 1);
        assertThat(worker.inspect(null, 1).published()).isOne();
        var execution = confirm(receipt);
        login(anna);
        assertThat(admissions.admitForInspection(command, new ByteArrayInputStream(body), VIDEO)).isEqualTo(receipt);
        assertThat(observer().update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", anna.id().toString())).isOne();
        denied(DENIED, () -> admissions.admitForInspection(command, new ByteArrayInputStream(body), VIDEO));
        denied(DENIED, () -> confirmed.convert(execution.claim()));
        assertThat(fixture.objects).containsOnlyKeys(revision);
        assertThat(job(receipt)).isEqualTo("READY:3:free");
        assertThat(stored(receipt)).isEqualTo("RUNNING:4:KEEP");
        verifyNoInteractions(converter, transcription);
    }

    private static final MediaTranscriptionService.ProviderTranscript TRANSCRIPT =
            new MediaTranscriptionService.ProviderTranscript("Synthetic lecture text",
                    new MediaTranscriptionService.ProviderProvenance("test-model", "private-dispatch-reference"));

    // #846 owns the stage writer. Supply its read-side fact separately from the port's response.
    private static Stream<Arguments> ingestionOutcomes() {
        return Stream.of(
                Arguments.of(TRANSCRIPT, Status.COMPLETE, Step.PUBLISHING, Activity.RUNNING),
                Arguments.of(MediaTranscriptionService.Failure.TEMPORARY_FAILURE, Status.FAILED,
                        Step.PROVIDER_UNAVAILABLE, Activity.UNAVAILABLE),
                Arguments.of(MediaTranscriptionService.Failure.PERMANENT_FAILURE, Status.FAILED,
                        Step.DEFINITIVE_FAILURE, Activity.FAILED),
                Arguments.of(MediaTranscriptionService.UnknownAcceptance.INSTANCE, Status.UNKNOWN_ACCEPTANCE,
                        Step.RECONCILIATION_PENDING, Activity.RECONCILING));
    }

    @ParameterizedTest(name = "{index}: {2}")
    @MethodSource("ingestionOutcomes")
    void ingestionPreservesTheSelectedAudioAndTypedOutcomeAcrossOwnerReads(
            MediaTranscriptionService.Outcome outcome, Status expected, Step step, Activity activity) throws Exception {
        var receipt = selectRussianTrack();
        var source = receipt.source();
        var recording = id(receipt);
        var execution = confirm(receipt);
        var dispatch = UUID.randomUUID();
        fixture.plan = segment -> new RecordingConverter.Dispatch(dispatch);
        stubRussianTranscription(outcome);

        var result = confirmed.convert(execution.claim());
        assertThat(result.status()).isEqualTo(expected);
        assertThat(result.parts()).hasSize(1);
        var part = result.parts().get(0);
        var claim = execution.claim();
        var stage = new RecordingConverter.Stage(recording, source.revisionId(), Format.MP4, "video/mp4",
                1, claim.stageId(), CONFIGURATION, START.plusSeconds(600));
        assertThat(part.segment()).isEqualTo(new RecordingConverter.Segment(stage, 1, Duration.ZERO,
                Duration.ofMillis(750), 24_044));
        assertThat(part.request().invocation().dispatchId()).isEqualTo(dispatch);
        assertThat(part.result().outcome()).isEqualTo(outcome);
        assertThat(part.result().dispatchState()).isEqualTo(MediaTranscriptionService.DispatchState.DISPATCHED);
        assertThat(prepared.open(part.request())).isEmpty();
        if (outcome instanceof MediaTranscriptionService.ProviderTranscript transcript) {
            assertThat(result.text()).isEqualTo(transcript.text());
        } else {
            assertThatThrownBy(result::text).isInstanceOf(IllegalStateException.class);
        }

        login(anna);
        assertOwnerProgress(source, step, activity, execution, dispatch);
        assertThat(stored(receipt)).isEqualTo("RUNNING:4:KEEP");
        verify(transcription).transcribe(part.request());
    }

    private Receipt selectRussianTrack() throws Exception {
        byte[] body = RecordingSamples.recording(mediaRoot, Format.MP4, true, 2);
        var command = UUID.randomUUID();
        var receipt = admissions.admitForInspection(command, new ByteArrayInputStream(body), VIDEO);
        var source = receipt.source();
        var recording = id(receipt);
        assertThat(job(receipt)).isEqualTo("INSPECTING:0:free");
        assertThat(worker.inspect(null, 1).published()).isOne();
        var choices = inspections.read(recording);
        assertThat(choices.state()).isEqualTo(State.TRACK_SELECTION_REQUIRED);
        assertThat(choices.choices()).containsExactly(new Track(0, "eng"), new Track(1, "rus"));
        var selection = project(choices.beforeOffer().orElseThrow());
        assertThat(selection.status().actions()).containsExactly(RecordingStatus.Action.SELECT_TRACK);
        assertThat(selection.activity()).isEqualTo(Activity.ACTION_REQUIRED);
        inspections.select(recording, source.revisionId(), choices.version(), 1);
        assertThat(worker.inspect(null, 1).published()).isOne();
        assertThat(admissions.admitForInspection(command, new ByteArrayInputStream(body), VIDEO)).isEqualTo(receipt);
        assertThat(job(receipt)).isEqualTo("READY:3:free");
        assertThat(slots(anna)).isOne();
        verifyNoInteractions(converter, transcription, billing, generation);
        return receipt;
    }

    private void stubRussianTranscription(MediaTranscriptionService.Outcome outcome) throws Exception {
        byte[] russian = generate(List.of("ffmpeg", "-nostdin", "-v", "error", "-i", "synthetic.mp4",
                "-map", "0:a:1", "-t", "0.75", "-ac", "1", "-ar", "16000", "-f", "s16le", "selected.pcm"),
                "selected.pcm");
        assertThat(russian).hasSize(24_000);
        doAnswer(call -> {
            Fixture.outsideTransaction();
            MediaTranscriptionService.Request request = call.getArgument(0);
            try (var wave = prepared.open(request).orElseThrow()) {
                assertThat(wave.format()).isEqualTo(Format.WAV);
                assertThat(wave.chunk()).isEqualTo(request.chunk());
                wave.stream().skipNBytes(44);
                assertThat(wave.stream().readNBytes(russian.length + 1)).isEqualTo(russian);
            }
            return new MediaTranscriptionService.Result(request.invocation(),
                    MediaTranscriptionService.DispatchState.DISPATCHED, outcome);
        }).when(transcription).transcribe(any());
    }

    private void assertOwnerProgress(Source source, Step step, Activity activity,
                                     Execution execution, UUID dispatch) throws IOException {
        var snapshot = new RecordingStateReader.Snapshot(1, source.scope(), source,
                source.revisionId(), execution.lifecycle().version() + 1, step);
        var progress = project(snapshot);
        assertThat(project(snapshot)).isEqualTo(progress);
        assertThat(progress.step()).isEqualTo(SourceProgress.Step.TRANSCRIPTION);
        assertThat(progress.activity()).isEqualTo(activity);
        var status = progress.status();
        assertThat(status.state().name()).isEqualTo(step.name());
        assertThat(status.recordingId()).isEqualTo(source.recordingId());
        assertThat(status.sourceRevisionId()).isEqualTo(source.revisionId());
        assertThat(status.stageVersion()).isEqualTo(snapshot.stageVersion());
        assertThat(status.expiresAt()).isEqualTo(EXPIRY);
        assertThat(status.reuseUntil()).isEqualTo(step == Step.DEFINITIVE_FAILURE ? EXPIRY : null);
        assertThat(status.transcriptId()).isNull();
        assertThat(status.generationOffer()).isNull();
        assertThat(status.transcriptionOffer()).isNull();
        assertThat(status.actions()).isEmpty();
        assertThat(context.getBean(ObjectMapper.class).writeValueAsString(status))
                .doesNotContain(TRANSCRIPT.text(), TRANSCRIPT.provenance().providerRequestId(),
                        TRANSCRIPT.provenance().reportedModel(), dispatch.toString(), execution.claim().stageId().toString(),
                        execution.reservationId().toString(), anna.id().toString());
    }

    private void assertStatusUnavailable(RecordingStateReader.Snapshot snapshot) {
        assertThatThrownBy(() -> project(snapshot)).isInstanceOfSatisfying(SourceProgressService.ReadFailure.class,
                failure -> assertThat(failure.reason()).isEqualTo(SourceProgressService.Failure.UNAVAILABLE));
    }

    private SourceProgress.Recording project(RecordingStateReader.Snapshot snapshot) {
        RecordingStateReader reader = (actor, recording) -> {
            assertThat(actor).isEqualTo(snapshot.source().ownerId());
            assertThat(recording).isEqualTo(snapshot.source().recordingId());
            return Optional.of(snapshot);
        };
        // Reconstruct only the projections, with the transaction needed by the real grant check.
        var status = new RecordingStatusServiceImpl(access, reader, clock, recovery);
        var progress = new SourceProgressServiceImpl(status, null, users);
        return tx.execute(ignored -> progress.recording(snapshot.source().recordingId()));
    }

    @Test void bilingualSelectionSurvivesReconnectAndChangingItInvalidatesTheOldEvidence() throws Exception {
        assertThat(tx.execute(status -> access.requireReader()).quizCreator()).isFalse();
        byte[] body = lecture(2);
        UUID command = UUID.randomUUID();
        var receipt = admissions.admitForInspection(command, new ByteArrayInputStream(body), VIDEO);
        UUID recording = id(receipt);
        UUID revision = receipt.source().revisionId();
        assertThat(job(receipt)).isEqualTo("INSPECTING:0:free");
        assertThat(inspections.read(recording).state()).isEqualTo(State.INSPECTING);
        denied(CONFLICT, () -> quote(receipt, 0));
        SecurityContextHolder.clearContext();
        assertThat(worker.inspect(null, 1).published()).isOne();
        login(anna);
        var choices = inspections.read(recording);
        assertThat(choices.state()).isEqualTo(State.TRACK_SELECTION_REQUIRED);
        assertThat(choices.choices()).containsExactly(new Track(0, "eng"), new Track(1, "rus"));
        assertThat(choices.selectedStream()).isNull();
        assertThat(choices.beforeOffer().orElseThrow().stage()).isEqualTo(new RecordingStateReader.Selection(
                List.of(new RecordingStateReader.Track(0, "eng"), new RecordingStateReader.Track(1, "rus"))));
        assertThat(inspections.read(recording)).isEqualTo(choices);
        denied(CONFLICT, () -> quote(receipt, choices.version()));
        denied(INVALID_INPUT, () -> inspections.select(recording, revision, choices.version(), 2));
        denied(CONFLICT, () -> inspections.select(recording, UUID.randomUUID(), choices.version(), 1));
        var pending = inspections.select(recording, revision, choices.version(), 1);
        assertThat(pending.state()).isEqualTo(State.INSPECTING);
        assertThat(inspections.select(recording, revision, choices.version(), 1)).isEqualTo(pending);
        denied(CONFLICT, () -> inspections.select(recording, revision, choices.version(), 0));
        assertThat(worker.inspect(null, 5).published()).isOne();
        var ready = inspections.read(recording);
        assertThat(ready.state()).isEqualTo(State.READY);
        assertThat(ready.beforeOffer()).isEmpty();
        assertThat(inspections.select(recording, revision, choices.version(), 1)).isEqualTo(ready);
        assertThat(worker.inspect(null, 5).examined()).isZero();
        var evidence = quote(receipt, ready.version());
        assertThat(evidence.media()).isEqualTo(VIDEO);
        assertThat(evidence.source().ownerId()).isEqualTo(anna.id());
        assertThat(evidence.source().sourceRevisionId()).isEqualTo(revision);
        assertThat(evidence.source().audioStream()).isOne();
        assertThat(evidence.source().duration()).isEqualTo(new AudioDuration(12000, 16000));
        assertThat(evidence.source().expiresAt()).isEqualTo(EXPIRY);
        time(START.plusSeconds(3600));
        inspections.select(recording, revision, ready.version(), 0);
        denied(CONFLICT, () -> quote(receipt, ready.version()));
        denied(CONFLICT, () -> inspections.select(recording, revision, choices.version(), 1));
        assertThat(worker.inspect(null, 5).published()).isOne();
        var changed = inspections.read(recording);
        assertThat(changed.selectedStream()).isZero();
        assertThat(quote(receipt, changed.version()).source().duration()).isEqualTo(new AudioDuration(8000, 16000));
        assertThat(admissions.admitForInspection(command, new ByteArrayInputStream(body), VIDEO)).isEqualTo(receipt);
        denied(CONFLICT, () -> admissions.admitForInspection(command, new ByteArrayInputStream(body),
                new Media(Format.MP4, "audio/mp4")));
        assertThat(worker.inspect(null, 5).examined()).isZero();
        assertThat(slots(anna)).isOne();
        time(EXPIRY.minusNanos(1));
        assertThat(quote(receipt, changed.version()).source().expiresAt()).isEqualTo(EXPIRY);
        time(EXPIRY);
        denied(EXPIRED, () -> quote(receipt, changed.version()));
        denied(EXPIRED, () -> inspections.select(recording, revision, ready.version(), 0));
        assertThat(inspections.read(recording).choices()).isEmpty();
        assertThat(cleanup.sweep(null, 10).deleted()).isOne();
        time(EXPIRY.plusNanos(1));
        assertThat(inspections.read(recording).state()).isEqualTo(State.EXPIRED);
        assertThat(fixture.objects).isEmpty();
    }

    @Test void onlyAnUnusableSourceIsDisposedAndTheSingleTrackIsMeasuredAutomatically() throws Exception {
        var silent = inspectUpload(lecture(0));
        var single = inspectUpload(lecture(1));
        byte[] broken = lecture(2);
        var truncated = inspectUpload(java.util.Arrays.copyOf(broken, broken.length / 2));
        assertThat(worker.inspect(null, 10).published()).isEqualTo(3);
        for (var invalid : List.of(silent, truncated)) {
            assertThat(inspections.read(id(invalid)).state()).isEqualTo(State.INVALID_SOURCE);
            assertThat(stored(invalid)).isEqualTo("INVALID:1:DELETE");
            denied(CONFLICT, () -> quote(invalid, 1));
        }
        assertThat(slots(anna)).isOne();
        assertThat(quote(single, 1).source().audioStream()).isZero();
        assertThat(quote(single, 1).source().duration()).isEqualTo(new AudioDuration(8000, 16000));
        assertThat(cleanup.sweep(null, 10).deleted()).isEqualTo(2);
        assertThat(fixture.objects).containsOnlyKeys(single.source().revisionId());
    }

    @Test void committedClaimSurvivesProcessLossAndAnotherOwnerCanFinishWhileItIsHeld() throws Exception {
        byte[] one = lecture(1);
        Receipt first = inspectUpload(one);
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        try {
            fixture.beforeOpen = () -> {
                fixture.beforeOpen = () -> {};
                reached.countDown();
                try {
                    assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                throw new SimulatedCrash();
            };
            var blocked = pool.submit(() -> worker.inspect(null, 1));
            assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
            assertThat(job(first)).isEqualTo("INSPECTING:0:claimed");
            SecurityContextHolder.clearContext();
            login(anna);
            assertThat(inspections.read(id(first)).state()).isEqualTo(State.INSPECTING);
            var boris = account();
            login(boris);
            var second = inspectUpload(one);
            assertThat(worker.inspect(null, 5).published()).isOne();
            assertThat(job(second)).isEqualTo("READY:1:free");
            assertThat(job(first)).isEqualTo("INSPECTING:0:claimed");
            release.countDown();
            assertThatThrownBy(() -> blocked.get(15, TimeUnit.SECONDS)).hasCauseInstanceOf(SimulatedCrash.class);
            time(CLAIM_UNTIL.minusNanos(1));
            assertThat(worker.inspect(null, 5).examined()).isZero();
            time(CLAIM_UNTIL);
            // Reconstruct an independent service instance from the production dependencies.
            var restarted = context.getAutowireCapableBeanFactory()
                    .createBean(uk.gegc.quizmaker.features.recording.application.impl.RecordingInspectionWorkerImpl.class);
            SecurityContextHolder.clearContext();
            assertThat(restarted.inspect(null, 5).published()).isOne();
            login(anna);
            assertThat(job(first)).isEqualTo("READY:1:free");
            assertThat(quote(first, 1).source().expiresAt()).isEqualTo(EXPIRY);
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void wrongAccountScopeAndRevocationCannotObserveOrChangeARecording() throws Exception {
        var source = inspectUpload(lecture(2));
        UUID recording = id(source);
        UUID revision = source.source().revisionId();
        assertThat(worker.inspect(null, 5).published()).isOne();
        assertThat(inspections.read(recording).choices()).hasSize(2);
        Runnable deny = () -> {
            denied(DENIED, () -> inspections.read(recording));
            denied(DENIED, () -> inspections.select(recording, revision, 1, 1));
            denied(DENIED, () -> inspections.retry(recording, revision, 1));
            denied(DENIED, () -> quote(source, 1));
            assertThat(job(source)).isEqualTo("TRACK_SELECTION_REQUIRED:1:free");
        };
        SecurityContextHolder.clearContext();
        deny.run();
        login(account());
        deny.run();
        login(anna);
        fixture.scope = new Scope(PERSONAL.installationId(), UUID.randomUUID());
        deny.run();
        fixture.scope = PERSONAL;
        inspections.select(recording, revision, 1, 1);
        fixture.beforeOpen = () -> assertThat(observer().update(
                "DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", anna.id.toString())).isOne();
        assertThat(worker.inspect(null, 5).published()).isZero();
        assertThat(job(source)).isEqualTo("INSPECTING:2:claimed");
        denied(DENIED, () -> inspections.read(recording));
        denied(DENIED, () -> inspections.select(recording, revision, 1, 1));
        denied(DENIED, () -> quote(source, 2));
        time(CLAIM_UNTIL.plusSeconds(1));
        assertThat(worker.inspect(null, 5).published()).isZero();
        assertThat(stored(source)).isEqualTo("PENDING:2:KEEP");
    }

    @Test void unavailableRequiresAnExplicitRepeatAndKeepsTheOriginalExpiry() throws Exception {
        Receipt source = inspectUpload(lecture(1));
        UUID recording = id(source);
        UUID revision = source.source().revisionId();
        fixture.beforeOpen = () -> { throw new IllegalStateException("private-lecture"); };
        assertThat(worker.inspect(null, 5).published()).isOne();
        assertThat(inspections.read(recording).state()).isEqualTo(State.PROCESSING_UNAVAILABLE);
        assertThat(job(source)).isEqualTo("PROCESSING_UNAVAILABLE:1:free");
        denied(CONFLICT, () -> quote(source, 1));
        fixture.beforeOpen = () -> {};
        time(START.plusSeconds(1800));
        assertThat(worker.inspect(null, 5).examined()).isZero();
        assertThat(slots(anna)).isOne();
        var pending = inspections.retry(recording, revision, 1);
        assertThat(inspections.retry(recording, revision, 1)).isEqualTo(pending);
        assertThat(worker.inspect(null, 5).published()).isOne();
        assertThat(inspections.retry(recording, revision, 1).state()).isEqualTo(State.READY);
        assertThat(quote(source, 3).source().expiresAt()).isEqualTo(EXPIRY);
        assertThat(worker.inspect(null, 5).examined()).isZero();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void resultAfterExpiryOrAnInterruptedPublicationCannotBecomeEvidence(boolean expire) throws Exception {
        Receipt source = inspectUpload(lecture(1));
        var reached = new AtomicBoolean();
        doAnswer(call -> {
            Object result = call.callRealMethod();
            reached.set(true);
            if (expire) time(EXPIRY);
            else throw new IllegalStateException("private-diagnostics");
            return result;
        }).doCallRealMethod().when(rows).apply(any(), any(), anyBoolean());
        assertThat(worker.inspect(null, 5).published()).isZero();
        assertThat(reached).isTrue();
        assertThat(job(source)).isEqualTo("INSPECTING:0:claimed");
        assertThat(stored(source)).isEqualTo("PENDING:0:KEEP");
        if (expire) {
            denied(EXPIRED, () -> quote(source, 1));
            assertThat(inspections.read(id(source)).state()).isEqualTo(State.EXPIRED);
            assertThat(cleanup.sweep(null, 10).deleted()).isOne();
            assertThat(worker.inspect(null, 5).examined()).isZero();
        } else {
            time(CLAIM_UNTIL);
            assertThat(worker.inspect(null, 5).published()).isOne();
            assertThat(job(source)).isEqualTo("READY:1:free");
        }
    }

    @ParameterizedTest
    @CsvSource({"1,-2,false", "1,0,false", "0,0,false", "1,0,true", "0,0,true"})
    void damagedPacketStillRequiresExplicitConsentForTheHealthyTrack(
            int damaged, int packetIndex, boolean startWithHealthy) throws Exception {
        byte[] body = lecture(2);
        damagePacket(body, "synthetic-2.mp4", damaged, packetIndex);
        assertHealthyChoice(inspectUpload(body), damaged, startWithHealthy,
                new AudioDuration(damaged == 1 ? 8000 : 12000, 16000));
    }

    @ParameterizedTest
    @CsvSource({"0,16000", "1,16000", "0,48000", "1,48000"})
    void damagedFirstWebmPacketPreservesOtherLanguageAndOpusTrimming(int damaged, int rate) throws Exception {
        String name = "bilingual.webm";
        byte[] body = generate(List.of("ffmpeg", "-nostdin", "-v", "error",
                "-f", "lavfi", "-i", "color=s=32x32:d=0.5",
                "-f", "lavfi", "-i", "sine=duration=0.505:sample_rate=" + rate,
                "-f", "lavfi", "-i", "sine=frequency=800:duration=0.755:sample_rate=" + rate,
                "-map", "0:v", "-map", "1:a", "-map", "2:a", "-metadata:s:a:0", "language=eng",
                "-metadata:s:a:1", "language=rus", "-c:v", "libvpx-vp9", "-c:a", "libopus",
                "-threads", "1", name), name);
        damagePacket(body, name, damaged, 0);
        Receipt source = admissions.admitForInspection(UUID.randomUUID(), new ByteArrayInputStream(body),
                new Media(Format.WEBM, "video/webm"));
        // 505 ms and 755 ms require end trimming. Opus decodes at 48 kHz for either input rate.
        assertHealthyChoice(source, damaged, true, new AudioDuration(damaged == 1 ? 24240 : 36240, 48000));
        assertThat(fixture.objects.get(source.source().revisionId())).containsExactly(body);
    }

    private void damagePacket(byte[] body, String name, int damaged, int packetIndex) throws Exception {
        var builder = new ProcessBuilder("ffprobe", "-v", "error", "-select_streams", "a:" + damaged,
                "-show_entries", "packet=pos,size", "-of", "csv=p=0", name)
                .directory(mediaRoot.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();
        var probe = builder.start();
        try {
            assertThat(probe.waitFor(30, TimeUnit.SECONDS)).isTrue();
            assertThat(probe.exitValue()).isZero();
            // AAC priming has side data, so its CSV row can have a trailing comma.
            var packets = probe.inputReader().lines().filter(line -> !line.isBlank()).toList();
            var packet = packets.get(packetIndex < 0 ? packets.size() + packetIndex : packetIndex).split(",");
            int position = Integer.parseInt(packet[1]);
            if (name.endsWith(".webm")) {
                // FFprobe points at the block header. Keep the track, timestamp and flags intact.
                assertThat(Byte.toUnsignedInt(body[position])).isEqualTo(0x82 + damaged);
                assertThat(body[position + 3] & 0x06).isZero(); // one packet, no lacing
                position += 4;
            }
            java.util.Arrays.fill(body, position, position + Integer.parseInt(packet[0]), (byte) 0xff);
        } finally {
            if (probe.isAlive()) probe.destroyForcibly().onExit().join();
        }
    }

    private void assertHealthyChoice(Receipt source, int damaged, boolean startWithHealthy, AudioDuration duration) {
        UUID recording = id(source);
        UUID revision = source.source().revisionId();
        assertThat(worker.inspect(null, 1).published()).isOne();
        assertThat(inspections.read(recording).choices()).containsExactly(new Track(0, "eng"), new Track(1, "rus"));
        int healthy = 1 - damaged;
        String language = healthy == 0 ? "eng" : "rus";
        if (startWithHealthy) {
            inspections.select(recording, revision, 1, healthy);
            assertThat(worker.inspect(null, 1).published()).isOne();
            assertThat(quote(source, 3).source().duration()).isEqualTo(duration);
        }
        inspections.select(recording, revision, inspections.read(recording).version(), damaged);
        assertThat(worker.inspect(null, 1).published()).isOne();
        var remaining = inspections.read(recording);
        assertThat(remaining.state()).isEqualTo(State.TRACK_SELECTION_REQUIRED);
        assertThat(remaining.choices()).containsExactly(new Track(healthy, language));
        assertThat(remaining.selectedStream()).isNull();
        assertThat(remaining.beforeOffer().orElseThrow().stage()).isEqualTo(
                new RecordingStateReader.Selection(List.of(new RecordingStateReader.Track(healthy, language)), true));
        denied(CONFLICT, () -> quote(source, remaining.version()));
        denied(INVALID_INPUT, () -> inspections.select(recording, revision, remaining.version(), damaged));
        assertThat(worker.inspect(null, 1).examined()).isZero();
        assertThat(cleanup.sweep(null, 5).deleted()).isZero();
        inspections.select(recording, revision, remaining.version(), healthy);
        assertThat(worker.inspect(null, 1).published()).isOne();
        var verified = quote(source, remaining.version() + 2).source();
        assertThat(verified.audioStream()).isEqualTo(healthy);
        assertThat(verified.duration()).isEqualTo(duration);
        assertThat(fixture.objects).containsOnlyKeys(revision);
    }

    @Test void laterChoiceFencesInFlightDecoderAndBusyOriginalDoesNotBlockThePage() throws Exception {
        Receipt source = inspectUpload(lecture(2));
        UUID recording = id(source);
        UUID revision = source.source().revisionId();
        worker.inspect(null, 1);
        inspections.select(recording, revision, 1, 0);
        var reached = new AtomicBoolean();
        fixture.beforeOpen = () -> {
            fixture.beforeOpen = () -> {};
            assertThat(job(source)).isEqualTo("INSPECTING:2:claimed");
            inspections.select(recording, revision, 2, 1);
            reached.set(true);
            Receipt peer = inspectUpload(fixture.objects.get(revision));
            var first = worker.inspect(null, 1);
            assertThat(first.published()).isZero();
            assertThat(first.next()).isNotNull();
            assertThat(worker.inspect(first.next(), 1).published()).isOne();
            assertThat(job(peer)).isEqualTo("TRACK_SELECTION_REQUIRED:1:free");
        };
        assertThat(worker.inspect(null, 1).published()).isZero();
        assertThat(reached).isTrue();
        assertThat(job(source)).isEqualTo("INSPECTING:3:free");
        assertThat(worker.inspect(null, 1).published()).isOne();
        assertThat(quote(source, 4).source().audioStream()).isOne();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void lostSelectionReplyConvergesOnOneVersionWithTheSameRequest(boolean commit) throws Exception {
        var source = inspectUpload(lecture(2));
        UUID revision = source.source().revisionId();
        assertThat(worker.inspect(null, 1).published()).isOne();
        var reached = new AtomicBoolean();
        doAnswer(call -> {
            Object result = call.callRealMethod();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                private void fault() {
                    reached.set(true);
                    throw new IllegalStateException("private-commit-details");
                }
                @Override public void beforeCommit(boolean readOnly) { if (!commit) fault(); }
                @Override public void afterCommit() { if (commit) fault(); }
            });
            return result;
        }).doCallRealMethod().when(rows).apply(any(), any(), anyBoolean());
        denied(UNAVAILABLE, () -> inspections.select(id(source), revision, 1, 1));
        assertThat(reached).isTrue();
        assertThat(job(source)).isEqualTo(commit ? "INSPECTING:2:free" : "TRACK_SELECTION_REQUIRED:1:free");
        assertThat(stored(source)).isEqualTo(commit ? "PENDING:2:KEEP" : "PENDING:1:KEEP");
        assertThat(inspections.select(id(source), revision, 1, 1).version()).isEqualTo(2);
        assertThat(worker.inspect(null, 2).published()).isOne();
        assertThat(inspections.select(id(source), revision, 1, 1).version()).isEqualTo(3);
        assertThat(worker.inspect(null, 2).examined()).isZero();
        assertThat(job(source)).isEqualTo("READY:3:free");
    }

    @Test void inspectionAndReplayKeepIdentifiersAndTagsOutOfJdbcTraceAndMeters() throws Exception {
        byte[] input = lecture(2);
        Logger log = (Logger) LoggerFactory.getLogger("org.springframework.jdbc.core");
        var events = new ListAppender<ILoggingEvent>();
        Level level = log.getLevel();
        events.start();
        log.addAppender(events);
        log.setLevel(Level.TRACE);
        Receipt receipt;
        var timer = metrics.timer("recording.inspection", "outcome", "TRACK_SELECTION_REQUIRED");
        long before = timer.count();
        try {
            receipt = inspectUpload(input);
            assertThat(worker.inspect(null, 1).published()).isOne();
            var pending = inspections.select(id(receipt), receipt.source().revisionId(), 1, 1);
            assertThat(inspections.select(id(receipt), receipt.source().revisionId(), 1, 1)).isEqualTo(pending);
            withConflictingMeter("recording.inspection", "READY", () -> {
                assertThat(worker.inspect(null, 1).published()).isOne();
                assertThat(quote(receipt, 3).source().audioStream()).isOne();
            });
        } finally {
            log.setLevel(level);
            log.detachAppender(events);
            events.stop();
        }
        assertThat(timer.count()).isEqualTo(before + 1);
        String logs = events.list.stream().map(ILoggingEvent::getFormattedMessage)
                .collect(java.util.stream.Collectors.joining("\n"));
        assertThat(logs).contains("INSERT INTO recording_inspections", "UPDATE recording_inspections", "command_version")
                .doesNotContain(anna.id().toString(), id(receipt).toString(), receipt.source().revisionId().toString(),
                        "private-lecture", "\"language\"", "synthetic-2.mp4");
        assertThat(metrics.find("recording.inspection").timers()).allSatisfy(meter ->
                assertThat(meter.getId().getTags()).noneMatch(tag -> tag.getValue().contains(anna.id().toString())));
    }

    @Test void failedEnqueueRollsBackAdmissionAndRetryCreatesOnlyOnePendingInspection() throws Exception {
        var command = UUID.randomUUID();
        byte[] bytes = lecture(1);
        var reached = new AtomicBoolean();
        doAnswer(call -> {
            call.callRealMethod();
            reached.set(true);
            throw new IllegalStateException("private-diagnostics");
        }).doCallRealMethod().when(jobs).enqueue(any(), any());
        denied(UNAVAILABLE, () -> admissions.admitForInspection(command, new ByteArrayInputStream(bytes), VIDEO));
        assertThat(reached).isTrue();
        assertThat(observer().queryForObject("SELECT COUNT(*) FROM recording_inspections", Integer.class)).isZero();
        assertThat(slots(anna)).isZero();
        assertThat(fixture.objects).isEmpty();
        Receipt retry = admissions.admitForInspection(command, new ByteArrayInputStream(bytes), VIDEO);
        assertThat(job(retry)).isEqualTo("INSPECTING:0:free");
        assertThat(slots(anna)).isOne();
        assertThat(worker.inspect(null, 10).published()).isOne();
    }

    @Test void losingAccessAfterDecodePreventsPublicationEvenWithAValidClaim() throws Exception {
        var source = inspectUpload(lecture(1));
        AtomicInteger opened = new AtomicInteger();
        fixture.beforeOpen = opened::incrementAndGet;
        fixture.afterGuard = () -> {
            assertThat(opened).hasValue(2);
            assertThat(observer().update("UPDATE users SET is_active=FALSE WHERE user_id=UUID_TO_BIN(?)",
                    anna.id.toString())).isOne();
        };
        assertThat(worker.inspect(null, 10).published()).isZero();
        assertThat(opened).hasValue(2);
        assertThat(job(source)).isEqualTo("INSPECTING:0:claimed");
        assertThat(stored(source)).isEqualTo("PENDING:0:KEEP");
        denied(DENIED, () -> inspections.read(id(source)));
        denied(DENIED, () -> quote(source, 0));
    }

    @Test void confirmationPreventsReselectionAndUseOfSupersededQuoteEvidence() throws Exception {
        var receipt = inspectUpload(lecture(2));
        assertThat(worker.inspect(null, 1).published()).isOne();
        var revision = receipt.source().revisionId();
        inspections.select(id(receipt), revision, 1, 0);
        assertThat(worker.inspect(null, 1).published()).isOne();
        assertThat(quote(receipt, 3).source().audioStream()).isZero();
        stage(receipt, 4, RUNNING, false, null);
        denied(CONFLICT, () -> inspections.select(id(receipt), revision, 3, 1));
        denied(CONFLICT, () -> quote(receipt, 3));
        assertThat(stored(receipt)).isEqualTo("RUNNING:4:KEEP");
        assertThat(worker.inspect(null, 10).examined()).isZero();
    }

    @ParameterizedTest
    @CsvSource({"1,1,HALF", "1,2,HALF", "2,1,HALF", "1,1,EMPTY", "2,1,EXTRA"})
    void incompleteStoragePassNeverDiscardsTheOriginalOrTheChoice(int tracks, int faultAt, String mode)
            throws Exception {
        byte[] body = lecture(tracks);
        Receipt source = inspectUpload(body);
        UUID recording = id(source);
        UUID revision = source.source().revisionId();
        if (tracks == 2) {
            assertThat(worker.inspect(null, 1).published()).isOne();
            inspections.select(recording, revision, 1, 1);
        }
        var pending = inspections.read(recording);
        var opens = new AtomicInteger();
        fixture.readView = original -> {
            if (opens.incrementAndGet() != faultAt) return new ByteArrayInputStream(original);
            return new ByteArrayInputStream(java.util.Arrays.copyOf(original, switch (mode) {
                case "HALF" -> original.length / 2;
                case "EMPTY" -> 0;
                case "EXTRA" -> original.length + 1;
                default -> throw new AssertionError();
            }));
        };
        assertThat(worker.inspect(null, 1).published()).isOne();
        assertThat(opens).hasValue(faultAt);
        var failed = inspections.read(recording);
        assertThat(failed.state()).isEqualTo(State.PROCESSING_UNAVAILABLE);
        assertThat(failed.choices()).isEqualTo(pending.choices());
        assertThat(failed.selectedStream()).isEqualTo(pending.selectedStream());
        assertThat(failed.receipt()).isEqualTo(source);
        assertThat(stored(source)).isEqualTo("PENDING:" + failed.version() + ":KEEP");
        denied(CONFLICT, () -> quote(source, failed.version()));
        assertThat(slots(anna)).isOne();
        assertThat(cleanup.sweep(null, 5).deleted()).isZero();
        assertThat(fixture.objects.get(revision)).containsExactly(body);
        fixture.readView = ByteArrayInputStream::new;
        time(START.plusSeconds(1800));
        assertThat(worker.inspect(null, 1).examined()).isZero();
        inspections.retry(recording, revision, failed.version());
        assertThat(worker.inspect(null, 1).published()).isOne();
        var selected = quote(source, inspections.read(recording).version()).source();
        assertThat(selected.audioStream()).isEqualTo(tracks - 1);
        assertThat(selected.duration()).isEqualTo(new AudioDuration(tracks == 1 ? 8000 : 12000, 16000));
        assertThat(selected.expiresAt()).isEqualTo(EXPIRY);
    }

    @ParameterizedTest
    @CsvSource({"1,1,600", "1,2,600", "2,1,601", "2,1,629"})
    void decoderTimeoutStopsFurtherReadsUntilExplicitRetry(int tracks, int slowPass, int elapsed) throws Exception {
        byte[] body = lecture(tracks);
        Receipt source = inspectUpload(body);
        UUID recording = id(source);
        UUID revision = source.source().revisionId();
        if (tracks == 2) {
            assertThat(worker.inspect(null, 1).published()).isOne();
            inspections.select(recording, revision, 1, 1);
        }
        var pending = inspections.read(recording);
        var opens = new AtomicInteger();
        var reached = new AtomicBoolean();
        fixture.readView = original -> {
            if (opens.incrementAndGet() != slowPass) {
                // Discovery and validation must share one budget.
                time(START.plusSeconds(300));
                return new ByteArrayInputStream(original);
            }
            return new ByteArrayInputStream(original) {
                @Override public int read(byte[] buffer, int offset, int length) {
                    int count = super.read(buffer, offset, length);
                    if (count > 0) {
                        reached.set(true);
                        time(START.plusSeconds(elapsed));
                    }
                    return count;
                }
            };
        };
        var run = worker.inspect(null, 1);
        assertThat(reached).isTrue();
        assertThat(run.published()).isOne();
        var failed = inspections.read(recording);
        assertThat(failed.state()).isEqualTo(State.PROCESSING_UNAVAILABLE);
        assertThat(failed.choices()).isEqualTo(pending.choices());
        assertThat(failed.selectedStream()).isEqualTo(pending.selectedStream());
        assertThat(job(source)).isEqualTo("PROCESSING_UNAVAILABLE:" + failed.version() + ":free");
        assertThat(stored(source)).isEqualTo("PENDING:" + failed.version() + ":KEEP");
        denied(CONFLICT, () -> quote(source, failed.version()));
        for (int seconds : List.of(630, 1260, 1890)) {
            time(START.plusSeconds(seconds));
            assertThat(worker.inspect(null, 1).examined()).isZero();
        }
        assertThat(opens).hasValue(slowPass);
        assertThat(cleanup.sweep(null, 1).deleted()).isZero();
        assertThat(fixture.objects.get(revision)).containsExactly(body);
        fixture.readView = ByteArrayInputStream::new;
        var retry = inspections.retry(recording, revision, failed.version());
        assertThat(inspections.retry(recording, revision, failed.version())).isEqualTo(retry);
        assertThat(worker.inspect(null, 1).published()).isOne();
        var selected = quote(source, retry.version() + 1).source();
        assertThat(selected.audioStream()).isEqualTo(tracks - 1);
        assertThat(selected.expiresAt()).isEqualTo(EXPIRY);
    }

    @Test void lastSecondsOfOriginalLifetimeAreAvailableToTheDecoderButNeverExtendTheClaim() throws Exception {
        Receipt source = inspectUpload(lecture(1));
        time(EXPIRY.minusSeconds(15));
        var reached = new AtomicBoolean();
        fixture.beforeOpen = () -> {
            var job = tx.execute(status -> jobs.lock(source.source().revisionId()).orElseThrow());
            assertThat(job.until()).isEqualTo(EXPIRY);
            reached.set(true);
        };
        assertThat(worker.inspect(null, 1).published()).isOne();
        assertThat(reached).isTrue();
        assertThat(quote(source, 1).source().expiresAt()).isEqualTo(EXPIRY);
        time(EXPIRY);
        denied(EXPIRED, () -> quote(source, 1));
        assertThat(cleanup.sweep(null, 1).deleted()).isOne();
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 0, 1_000_000_000})
    void claimDeadlineIsExclusiveEvenBeforeTakeover(long offsetNanos) throws Exception {
        Receipt source = inspectUpload(lecture(1));
        var reached = new AtomicBoolean();
        fixture.afterGuard = () -> {
            assertThat(job(source)).isEqualTo("INSPECTING:0:claimed");
            reached.set(true);
            time(CLAIM_UNTIL.plusNanos(offsetNanos));
        };
        var run = worker.inspect(null, 1);
        assertThat(reached).isTrue();
        assertThat(run.published()).isEqualTo(offsetNanos < 0 ? 1 : 0);
        if (offsetNanos >= 0) {
            assertThat(job(source)).isEqualTo("INSPECTING:0:claimed");
            assertThat(stored(source)).isEqualTo("PENDING:0:KEEP");
            denied(CONFLICT, () -> quote(source, 1));
            fixture.afterGuard = () -> {};
            assertThat(worker.inspect(null, 1).published()).isOne();
        }
        assertThat(job(source)).isEqualTo("READY:1:free");
        assertThat(quote(source, 1).source().expiresAt()).isEqualTo(EXPIRY);
    }

    @Test void crossingClaimDeadlineAfterWritingRollsBackBothVersions() throws Exception {
        Receipt source = inspectUpload(lecture(1));
        var reached = new AtomicBoolean();
        doAnswer(call -> {
            Object result = call.callRealMethod();
            reached.set(true);
            time(CLAIM_UNTIL);
            return result;
        }).doCallRealMethod().when(rows).apply(any(), any(), anyBoolean());
        assertThat(worker.inspect(null, 1).published()).isZero();
        assertThat(reached).isTrue();
        assertThat(job(source)).isEqualTo("INSPECTING:0:claimed");
        assertThat(stored(source)).isEqualTo("PENDING:0:KEEP");
        assertThat(worker.inspect(null, 1).published()).isOne();
        assertThat(job(source)).isEqualTo("READY:1:free");
    }

    @LocalServerPort int port;
    @Autowired AuthSessionService sessions;
    @Autowired ObjectMapper json;

    private static final String UPLOAD = "/api/v1/recordings";
    private static final String BOUNDARY = "QuizMakerRecording317";

    private String authorization() {
        return sessions.issueTokens(SecurityContextHolder.getContext().getAuthentication()).accessToken();
    }

    private HttpResponse<String> send(String path, String token, String command, String fileName,
                                      String type, HttpRequest.BodyPublisher content) throws Exception {
        return post(path, token, "multipart/form-data; boundary=" + BOUNDARY,
                form(command, fileName, type, content, "\r\n--" + BOUNDARY + "--\r\n"));
    }

    private static HttpRequest.BodyPublisher form(String command, String fileName, String type,
                                                  HttpRequest.BodyPublisher content, String ending) {
        String prefix = "--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"commandId\"\r\n\r\n"
                + command + "\r\n--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                + fileName + "\"\r\nContent-Type: " + type + "\r\n\r\n";
        return BodyPublishers.concat(BodyPublishers.ofString(prefix), content, BodyPublishers.ofString(ending));
    }

    private HttpResponse<String> post(String path, String token, String contentType,
                                      HttpRequest.BodyPublisher body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(100))
                .header("Content-Type", contentType).POST(body);
        if (token != null) request.header("Authorization", "Bearer " + token);
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode expect(HttpResponse<String> response, int status) throws Exception {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow())
                .startsWith(status == 202 ? "application/json" : "application/problem+json");
        var result = json.readTree(response.body());
        if (status != 202) assertThat(result.path("status").asInt()).isEqualTo(status);
        return result;
    }

    @Test void httpAdmissionQueuesOnePrivateInspectionEvenWhenTheResponseIsLost() throws Exception {
        var command = UUID.randomUUID().toString();
        // Issue and validate a real session against the wall clock used by the JWT parser.
        var uploaded = Instant.now();
        time(uploaded);
        var token = authorization();
        assertThat(sessions.authenticateAccessToken(token)).isNotNull();
        assertThat(tx.execute(status -> access.requireReader()).quizCreator()).isFalse();
        sql.update("INSERT INTO balances(user_id,version) VALUES(UUID_TO_BIN(?),0)", anna.id.toString());
        var bytes = lecture(2);
        var content = BodyPublishers.ofByteArray(bytes);
        var first = send(UPLOAD, token, command, "private-lecture.mp4", "video/mp4", content);
        var receipt = expect(first, 202);
        assertThat(first.headers().firstValue("Cache-Control").orElseThrow()).contains("private", "no-store");
        assertThat(receipt.size()).isEqualTo(4);
        var id = UUID.fromString(receipt.path("recordingId").asText());
        assertThat(receipt.path("bytes").asLong()).isEqualTo(bytes.length);
        assertThat(Instant.parse(receipt.path("uploadedAt").asText())).isEqualTo(uploaded);
        assertThat(Instant.parse(receipt.path("expiresAt").asText())).isEqualTo(uploaded.plusSeconds(86400));
        assertThat(inspections.read(id).state()).isEqualTo(State.INSPECTING);
        assertThat(job(admissions.available(id))).isEqualTo("INSPECTING:0:free");
        assertThat(expect(send(UPLOAD, token, command, "private-lecture.mp4", "video/mp4", content), 202))
                .isEqualTo(receipt);
        assertThat(slots(anna)).isOne();
        assertThat(fixture.objects).hasSize(1);
        verifyNoInteractions(converter, transcription);
    }

    private HttpResponse<String> upload(String token, String command, byte[] bytes) throws Exception {
        return send(UPLOAD, token, command, "private-lecture.mp4", "video/mp4", BodyPublishers.ofByteArray(bytes));
    }

    private int queued() {
        return observer().queryForObject("SELECT COUNT(*) FROM recording_inspections", Integer.class);
    }

    private static Stream<Arguments> malformedForms() {
        String end = "\r\n--" + BOUNDARY + "--\r\n";
        String type = "multipart/form-data; boundary=";
        return Stream.of(
                Arguments.of("multipart/form-data", end),
                Arguments.of(type, end),
                Arguments.of(type + "\"\"", end),
                Arguments.of(type + "\"   \"", end),
                Arguments.of(type + BOUNDARY, ""),
                Arguments.of(type + BOUNDARY, "\r\n--QuizMaker"));
    }

    @ParameterizedTest
    @MethodSource("malformedForms")
    void httpAdmissionRejectsMalformedFormsBeforeStaging(String type, String ending) throws Exception {
        time(Instant.now());
        var token = authorization();
        var command = UUID.randomUUID().toString();
        var input = BodyPublishers.ofByteArray(BODY);
        var response = post(UPLOAD, token, type, form(command, "private-lecture.mp4", "video/mp4", input, ending));
        var problem = expect(response, 400);
        assertThat(problem.path("type").asText()).endsWith("/invalid-argument");
        assertThat(response.body()).doesNotContain(command, "private-lecture", BOUNDARY, "Exception");
        assertThat(observer().queryForObject("SELECT COUNT(*) FROM recording_sources", Integer.class)).isZero();
        assertThat(queued()).isZero();
        assertThat(slots(anna)).isZero();
        assertThat(fixture.objects).isEmpty();
        verifyNoInteractions(converter, transcription);
        assertThat(expect(upload(token, command, BODY), 202).path("bytes").asLong()).isEqualTo(BODY.length);
        assertThat(queued()).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "-", "--\r\n"})
    void httpAdmissionPreservesEveryWavByteWhenTomcatReturnsBothParts(String suffix) throws Exception {
        time(Instant.now());
        var token = authorization();
        var command = UUID.randomUUID().toString();
        var bytes = RecordingSamples.recording(mediaRoot, Format.WAV, false, 1);
        var input = BodyPublishers.ofByteArray(bytes);
        var body = form(command, "lecture.wav", "audio/wav", input, "\r\n--" + BOUNDARY + suffix);
        var receipt = expect(post(UPLOAD, token, "multipart/form-data; boundary=\"" + BOUNDARY + "\"", body), 202);
        assertThat(receipt.path("bytes").asLong()).isEqualTo(bytes.length);
        var id = UUID.fromString(receipt.path("recordingId").asText());
        var revision = admissions.available(id).source().revisionId();
        assertThat(fixture.objects.get(revision)).containsExactly(bytes);
        assertThat(expect(send(UPLOAD, token, command, "lecture.wav", "audio/wav", input), 202)).isEqualTo(receipt);
        assertThat(fixture.objects).hasSize(1);
        assertThat(queued()).isOne();
        assertThat(slots(anna)).isOne();
        verifyNoInteractions(converter, transcription);
    }

    @Test void httpAdmissionValidatesTheDeclarationAndShapeBeforeStaging() throws Exception {
        time(Instant.now());
        var token = authorization();
        var command = UUID.randomUUID().toString();
        var input = BodyPublishers.ofByteArray(BODY);
        var unsupported = expect(post(UPLOAD, token, "audio/wav", input), 415);
        assertThat(unsupported.path("type").asText()).endsWith("/unsupported-file-type");
        expect(upload(null, command, BODY), 401);
        expect(upload(token, "not-a-uuid", BODY), 400);
        expect(upload(token, command, new byte[0]), 400);
        expect(send(UPLOAD + "?ownerId=" + account().id(), token, command, "x.mp4", "video/mp4", input), 400);
        for (var field : List.of("ownerId", "organizationId", "commandId", "file")) {
            String extra = command + "\r\n--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\""
                    + field + "\"\r\n\r\n" + UUID.randomUUID();
            expect(upload(token, extra, BODY), 400);
        }
        for (var type : List.of("text/plain", "audio/mpeg", "video/*", "video/mp4; codecs=avc1")) {
            var response = send(UPLOAD, token, command, "private-name.mp4", type, input);
            var problem = expect(response, 415);
            assertThat(problem.path("type").asText()).endsWith("/unsupported-file-type");
            assertThat(problem.path("instance").asText()).isEqualTo(UPLOAD);
            assertThat(response.body()).doesNotContain("private-name", type, command, "private-lecture");
        }
        expect(send(UPLOAD, token, command, "private-name.exe", "video/mp4", input), 415);
        assertThat(queued()).isZero();
        assertThat(slots(anna)).isZero();
        assertThat(fixture.objects).isEmpty();
        verifyNoInteractions(converter, transcription);

        // A declared MP4 with malformed content is an asynchronous invalidity, never a retroactive 415.
        var accepted = expect(upload(token, command, BODY), 202);
        var id = UUID.fromString(accepted.path("recordingId").asText());
        assertThat(inspections.read(id).state()).isEqualTo(State.INSPECTING);
        assertThat(worker.inspect(null, 1).published()).isOne();
        assertThat(inspections.read(id).state()).isEqualTo(State.INVALID_SOURCE);
        assertThat(expect(upload(token, command, BODY), 202)).isEqualTo(accepted);
        assertThat(queued()).isOne();
        verifyNoInteractions(converter, transcription);
    }

    @Test void httpAdmissionEnforcesCurrentAuthorityAndDistinguishesRetriesAtQuota() throws Exception {
        var now = Instant.now();
        time(now);
        var token = authorization();
        var command = UUID.randomUUID().toString();
        var first = expect(upload(token, command, BODY), 202);
        for (int i = 1; i < 3; i++) expect(upload(token, UUID.randomUUID().toString(), BODY), 202);
        assertThat(expect(upload(token, UUID.randomUUID().toString(), BODY), 429).path("type").asText())
                .endsWith("/recording-limit-reached");
        assertThat(expect(upload(token, command, BODY), 202)).isEqualTo(first);
        assertThat(expect(upload(token, command, new byte[]{1, 2}), 409).path("type").asText())
                .endsWith("/idempotency-conflict");
        expect(send(UPLOAD, token, command, "x.mp4", "audio/mp4", BodyPublishers.ofByteArray(BODY)), 409);
        fixture.scope = new Scope(PERSONAL.installationId(), UUID.randomUUID());
        expect(upload(token, command, BODY), 403);
        fixture.scope = PERSONAL;
        time(now.plusSeconds(86400));
        assertThat(expect(upload(token, command, BODY), 202)).isEqualTo(first);
        time(now);
        assertThat(observer().update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", anna.id.toString())).isOne();
        assertThat(sessions.authenticateAccessToken(token)).isNotNull();
        expect(upload(token, command, BODY), 403);
        expect(upload(token, UUID.randomUUID().toString(), BODY), 403);
        assertThat(slots(anna)).isEqualTo(3);
        assertThat(queued()).isEqualTo(3);
        assertThat(fixture.objects).hasSize(3);
        verifyNoInteractions(converter, transcription);
    }

    @Test void httpAdmissionRejectsAnInFlightDuplicateAndRecoversAfterFailedPublication() throws Exception {
        time(Instant.now());
        var token = authorization();
        var command = UUID.randomUUID().toString();
        var busy = new AtomicBoolean();
        fixture.beforeClose = () -> {
            try {
                assertThat(expect(upload(token, command, BODY), 409).path("type").asText()).endsWith("/recording-upload-busy");
                busy.set(true);
            } catch (Exception error) {
                throw new AssertionError(error);
            }
        };
        var reached = new AtomicBoolean();
        doAnswer(call -> {
            call.callRealMethod();
            reached.set(true);
            throw new IllegalStateException("private-enqueue-failure");
        }).doCallRealMethod().when(jobs).enqueue(any(), any());
        var failed = upload(token, command, BODY);
        expect(failed, 503);
        assertThat(failed.body()).doesNotContain("private-enqueue-failure", command);
        assertThat(busy).isTrue();
        assertThat(reached).isTrue();
        assertThat(queued()).isZero();
        assertThat(slots(anna)).isZero();
        assertThat(fixture.objects).isEmpty();
        fixture.beforeClose = () -> {};
        var receipt = expect(upload(token, command, BODY), 202);
        assertThat(expect(upload(token, command, BODY), 202)).isEqualTo(receipt);
        assertThat(queued()).isOne();
        assertThat(slots(anna)).isOne();
        assertThat(fixture.objects).hasSize(1);
    }

    @Test void httpAdmissionStreamsTheExactFileLimitAndRejectsOneExtraByte() throws Exception {
        time(Instant.now());
        var token = authorization();
        fixture.storageDirectory = Files.createDirectory(mediaRoot.resolve("storage"));
        Path wave = mediaRoot.resolve("limit.wav");
        RecordingSamples.writeWave(wave, 250_000_000, 7_200 * 16_000);
        var command = UUID.randomUUID().toString();
        // The regular servlet still enforces the test profile's original 10 MiB request ceiling.
        var notes = mediaRoot.resolve("notes.txt");
        try (var file = new RandomAccessFile(notes.toFile(), "rw")) {
            file.setLength(10 * 1024 * 1024);
        }
        // Stream without Content-Length so the old servlet reaches its limit while reading.
        // Early header rejection can reset an in-flight client before it sees the 413 body.
        var document = send("/api/documents/upload", token, command, "notes.txt", "text/plain",
                BodyPublishers.fromPublisher(BodyPublishers.ofFile(notes)));
        assertThat(document.statusCode()).isEqualTo(413);
        assertThat(json.readTree(document.body()).path("type").asText()).endsWith("/document-size-limit-exceeded");
        var body = BodyPublishers.ofFile(wave);
        var receipt = expect(send(UPLOAD, token, command, "limit.wav", "audio/wav", body), 202);
        assertThat(receipt.path("bytes").asLong()).isEqualTo(250_000_000);
        var id = UUID.fromString(receipt.path("recordingId").asText());
        var source = admissions.available(id).source();
        assertThat(Files.size(fixture.storageDirectory.resolve(source.revisionId().toString()))).isEqualTo(250_000_000);
        var excess = BodyPublishers.concat(BodyPublishers.ofFile(wave), BodyPublishers.ofByteArray(new byte[]{1}));
        var problem = expect(send(UPLOAD, token, UUID.randomUUID().toString(), "limit.wav", "audio/wav", excess), 413);
        assertThat(problem.path("type").asText()).endsWith("/recording-size-limit-exceeded");
        assertThat(queued()).isOne();
        assertThat(slots(anna)).isOne();
        assertThat(fixture.storageDirectory.toFile().list()).containsExactly(source.revisionId().toString());
        verifyNoInteractions(converter, transcription);
    }

    @Test void httpAdmissionPublishesOnlyInMediaAndValidatesExamples() throws Exception {
        time(Instant.now());
        var token = authorization();
        var matcher = new org.springframework.util.AntPathMatcher();
        assertThat(context.getBeansOfType(org.springdoc.core.models.GroupedOpenApi.class).values().stream()
                .filter(g -> g.getPathsToMatch().stream().anyMatch(pattern -> matcher.match(pattern, UPLOAD)))
                .map(org.springdoc.core.models.GroupedOpenApi::getGroup)).containsExactly("media");
        var summary = document("/api/v1/api-summary", token);
        assertThat(summary.path("groups").findValuesAsText("specUrl")).contains("/v3/api-docs/media");
        assertThat(summary.toString()).contains("upload private recordings").doesNotContain("read private recording status");
        for (String path : List.of("/v3/api-docs/media", "/v3/api-docs")) {
            var spec = document(path, token);
            var operation = spec.path("paths").path(UPLOAD).path("post");
            assertThat(operation.path("operationId").asText()).isEqualTo("uploadRecording");
            assertThat(operation.at("/security/0").has("bearerAuth")).isTrue();
            assertThat(operation.at("/requestBody/required").asBoolean()).isTrue();
            assertThat(operation.at("/requestBody/content/multipart~1form-data/schema/$ref").asText())
                    .isEqualTo("#/components/schemas/RecordingUploadRequest");
            var input = spec.at("/components/schemas/RecordingUploadRequest");
            assertThat(input.path("required")).extracting(JsonNode::asText).containsExactlyInAnyOrder("commandId", "file");
            assertThat(input.at("/properties/commandId/format").asText()).isEqualTo("uuid");
            assertThat(input.at("/properties/file/format").asText()).isEqualTo("binary");
            var ok = operation.at("/responses/202/content/application~1json");
            assertThat(ok.at("/schema/$ref").asText()).isEqualTo("#/components/schemas/RecordingUploadReceipt");
            var receipt = json.treeToValue(ok.path("example"),
                    uk.gegc.quizmaker.features.recording.api.RecordingUploadController.RecordingUploadReceipt.class);
            assertThat(receipt.expiresAt()).isEqualTo(receipt.uploadedAt().plusSeconds(86400));
            assertThat(receipt.bytes()).isEqualTo(200_000_000);
            assertThat(json.readTree(json.writeValueAsBytes(receipt))).isEqualTo(ok.path("example"));
            for (String code : List.of("400", "401", "403", "409", "413", "415", "429", "503")) {
                var error = operation.at("/responses/" + code + "/content/application~1problem+json");
                assertThat(error.at("/schema/$ref").asText()).isEqualTo("#/components/schemas/RecordingProblem");
                if (code.equals("415")) {
                    var example = json.treeToValue(error.path("example"),
                            uk.gegc.quizmaker.features.recording.api.RecordingStatusController.RecordingProblem.class);
                    assertThat(example.status()).isEqualTo(415);
                    assertThat(example.type().toString()).endsWith("/unsupported-file-type");
                    assertThat(example.instance().toString()).isEqualTo(UPLOAD);
                }
            }
        }
    }

    private JsonNode document(String path, String token) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + token).GET().build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return json.readTree(response.body());
    }

    @Test void httpAdmissionLogsSafeMvcOutcomesForSuccessReplayAndFailure() throws Exception {
        time(Instant.now());
        var token = authorization();
        var command = UUID.randomUUID().toString();
        var loggers = Stream.of("org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor",
                "org.springframework.web.method.HandlerMethod",
                "org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver",
                "uk.gegc.quizmaker.features.recording.api")
                .map(name -> (Logger) LoggerFactory.getLogger(name)).toList();
        var levels = loggers.stream().map(Logger::getLevel).toList();
        var additive = loggers.stream().map(Logger::isAdditive).toList();
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        loggers.forEach(log -> { log.setAdditive(false); log.addAppender(captured); log.setLevel(Level.TRACE); });
        try {
            expect(send(UPLOAD + "?commandId=private-query", token, command, "private-filename.mp4", "video/mp4",
                    BodyPublishers.ofByteArray(BODY)), 400);
            var actual = expect(upload(token, command, BODY), 202);
            assertThat(expect(upload(token, command, BODY), 202)).isEqualTo(actual);
            expect(send(UPLOAD, token, command, "private-filename.mp4", "private/mime", BodyPublishers.ofByteArray(BODY)), 415);
            fixture.refuseWrite = true;
            var unavailable = expect(upload(token, UUID.randomUUID().toString(), BODY), 503);
            assertThat(unavailable.path("type").asText()).endsWith("/processing-failed");
            var messages = captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages.stream().filter(message -> message.contains("Writing [RecordingUploadReceipt[redacted]]"))
                    .count()).isEqualTo(2);
            assertThat(messages.stream().anyMatch(message -> message.contains("Completed 415"))).isTrue();
            assertThat(messages.stream().anyMatch(message -> message.contains("Completed 503"))).isTrue();
            for (String value : List.of(command, actual.path("recordingId").asText(), "private-filename", "private/mime",
                    "private-query", "private-lecture", "private-object-key", token)) {
                assertThat(messages.stream().anyMatch(message -> message.contains(value))).isFalse();
            }
        } finally {
            for (int i = 0; i < loggers.size(); i++) {
                var logger = loggers.get(i);
                logger.detachAppender(captured);
                logger.setAdditive(additive.get(i));
                logger.setLevel(levels.get(i));
            }
            captured.stop();
        }
    }

    @ParameterizedTest
    @CsvSource({"MP3,audio/mpeg", "M4A,audio/mp4", "MP4,video/mp4", "WEBM,video/webm", "WAV,audio/wav"})
    void httpAdmissionAcceptsTheSupportedDeclarations(Format format, String mime) throws Exception {
        time(Instant.now());
        var token = authorization();
        var bytes = RecordingSamples.recording(mediaRoot, format, format == Format.MP4 || format == Format.WEBM, 1);
        var command = UUID.randomUUID().toString();
        var ok = expect(send(UPLOAD, token, command, "lecture." + format, mime, BodyPublishers.ofByteArray(bytes)), 202);
        var id = UUID.fromString(ok.path("recordingId").asText());
        assertThat(inspections.read(id).state()).isEqualTo(State.INSPECTING);
        assertThat(worker.inspect(null, 1).published()).isOne();
        assertThat(inspections.read(id).state()).isEqualTo(State.READY);
        assertThat(expect(send(UPLOAD, token, command, "lecture." + format, mime, BodyPublishers.ofByteArray(bytes)), 202))
                .isEqualTo(ok);
        assertThat(inspections.read(id).state()).isEqualTo(State.READY);
        verifyNoInteractions(converter, transcription);
    }
}
