package uk.gegc.quizmaker.features.quiz.application.generation.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.test.util.ReflectionTestUtils;
import uk.gegc.quizmaker.features.ai.application.impl.AiQuizGenerationServiceImpl;
import uk.gegc.quizmaker.features.ai.application.impl.PromptTemplateServiceImpl;
import uk.gegc.quizmaker.features.ai.application.impl.SpringAiStructuredClient;
import uk.gegc.quizmaker.features.ai.infra.parser.QuestionResponseParser;
import uk.gegc.quizmaker.features.ai.infra.schema.QuestionSchemaRegistry;
import uk.gegc.quizmaker.features.question.application.QuestionContentShuffler;
import uk.gegc.quizmaker.features.question.application.QuestionContentValidationService;
import uk.gegc.quizmaker.features.quiz.api.GenerationLogCapture;
import uk.gegc.quizmaker.features.quiz.api.GenerationRequestPrivacy;
import uk.gegc.quizmaker.shared.config.AiRateLimitConfig;
import uk.gegc.quizmaker.shared.testing.DirectAiProviderTaskScheduler;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.ai.application.AiQuizGenerationService;
import uk.gegc.quizmaker.features.billing.application.InternalBillingService;
import uk.gegc.quizmaker.features.document.domain.model.Document;
import uk.gegc.quizmaker.features.document.domain.repository.DocumentRepository;
import uk.gegc.quizmaker.features.question.domain.model.Question;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.quiz.application.generation.*;
import uk.gegc.quizmaker.features.quiz.application.QuizService;
import uk.gegc.quizmaker.features.quiz.application.query.QuizQueryService;
import uk.gegc.quizmaker.features.quiz.application.query.SourceProgress;
import uk.gegc.quizmaker.features.quiz.application.query.SourceProgressService;
import uk.gegc.quizmaker.features.quiz.application.query.impl.SourceProgressServiceImpl;
import uk.gegc.quizmaker.features.quiz.config.QuizJobProperties;
import uk.gegc.quizmaker.features.quiz.domain.model.*;
import uk.gegc.quizmaker.features.quiz.domain.repository.*;
import uk.gegc.quizmaker.features.user.application.impl.AuthenticatedUserLookupImpl;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;

import java.time.*;
import java.sql.Connection;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DataJpaTest
@ActiveProfiles("test-mysql")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create",
        "spring.jpa.properties.hibernate.generate_statistics=true"})
@Import({GenerationRequestPrivacy.class, GenerationWorkServiceImpl.class, GenerationWorkExecutorImpl.class,
        uk.gegc.quizmaker.features.quiz.config.GenerationLeaseSchedulingConfig.class,
        QuizGenerationCheckpointServiceImpl.class, QuizGenerationCheckpointCodec.class,
        QuizGenerationCoverageServiceImpl.class, ProviderUsageServiceImpl.class,
        ProviderUsageReconciliationServiceImpl.class,
        uk.gegc.quizmaker.features.quiz.application.impl.QuizGenerationJobServiceImpl.class,
        uk.gegc.quizmaker.features.quiz.application.query.impl.GenerationQueuePositionServiceImpl.class,
        SourceProgressServiceImpl.class, AuthenticatedUserLookupImpl.class,
        GenerationWorkMySqlIntegrationTest.Config.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Tag("db-serial")
class GenerationWorkMySqlIntegrationTest {
    static class MutableClock extends Clock {
        final AtomicReference<Instant> time = new AtomicReference<>(Instant.parse("2026-10-20T12:00:00Z"));
        void advance(long seconds) { time.updateAndGet(t -> t.plusSeconds(seconds)); }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return time.get(); }
    }
    @TestConfiguration(proxyBeanMethods = false)
    static class Config {
        @Bean(name = "systemClock") MutableClock clock() { return new MutableClock(); }
        @Bean QuizJobProperties properties() { return new QuizJobProperties(); }
        @Bean ObjectMapper mapper() { return new ObjectMapper().findAndRegisterModules(); }
        @Bean MeterRegistry metrics() { return new SimpleMeterRegistry(); }
        @Bean QuizQueryService queryService(
                uk.gegc.quizmaker.features.quiz.application.QuizGenerationJobService jobs,
                QuizGenerationCoverageService coverage,
                uk.gegc.quizmaker.features.quiz.application.query.GenerationQueuePositionService positions,
                UserRepository users) {
            return new uk.gegc.quizmaker.features.quiz.application.query.impl.QuizQueryServiceImpl(
                    mock(QuizRepository.class), mock(uk.gegc.quizmaker.features.question.domain.repository.QuestionRepository.class),
                    mock(uk.gegc.quizmaker.features.quiz.infra.mapping.QuizMapper.class), users,
                    mock(uk.gegc.quizmaker.shared.security.AppPermissionEvaluator.class), jobs,
                    new uk.gegc.quizmaker.shared.config.FeatureFlags(),
                    mock(uk.gegc.quizmaker.features.quiz.application.query.impl.QuizGenerationProgressInvariantMonitor.class),
                    coverage, mock(uk.gegc.quizmaker.features.quiz.application.QuizFreshnessService.class), positions);
        }
        @Bean QuizService quizService(QuizQueryService queryService) {
            return new uk.gegc.quizmaker.features.quiz.application.impl.QuizServiceImpl(queryService,
                    mock(uk.gegc.quizmaker.features.quiz.application.command.QuizCommandService.class),
                    mock(uk.gegc.quizmaker.features.quiz.application.command.QuizRelationService.class),
                    mock(uk.gegc.quizmaker.features.quiz.application.command.QuizPublishingService.class),
                    mock(uk.gegc.quizmaker.features.quiz.application.command.QuizVisibilityService.class),
                    mock(QuizGenerationFacade.class));
        }
    }
    @Autowired GenerationWorkService service;
    @Autowired uk.gegc.quizmaker.features.quiz.application.query.GenerationQueuePositionService positions;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired MeterRegistry metrics;
    @Autowired QuizService quizService;
    @Autowired SourceProgressService progress;
    @Autowired HikariDataSource dataSource;
    @Autowired GenerationWorkExecutor worker;
    @Autowired QuizGenerationCheckpointService checkpoints;
    @Autowired QuizGenerationCoverageService coverage;
    @Autowired ProviderUsageService providerUsage;
    @Autowired ProviderUsageReconciliationService providerReconciliation;
    @Autowired uk.gegc.quizmaker.features.quiz.application.QuizGenerationJobService jobService;
    @Autowired QuizGenerationProviderUsageRepository usageRecords;
    @Autowired QuizGenerationWorkRepository works;
    @Autowired QuizGenerationJobRepository jobs;
    @Autowired QuizGenerationOutputCheckpointRepository outputs;
    @Autowired QuizGenerationCoverageRepository coverages;
    @Autowired DocumentRepository documents;
    @Autowired UserRepository users;
    @Autowired TransactionTemplate transactions;
    @Autowired EntityManager entityManager;
    @Autowired EntityManagerFactory entityManagerFactory;
    @Autowired MutableClock clock;
    @MockitoBean InternalBillingService billing;
    @MockitoBean uk.gegc.quizmaker.features.billing.application.BillingService publicBilling;
    @MockitoBean AiQuizGenerationService ai;
    final List<UUID> userIds = new ArrayList<>();
    final List<UUID> documentIds = new ArrayList<>();
    final List<UUID> jobIds = new ArrayList<>();

    @BeforeEach void resetClock() {
        clock.time.set(Instant.parse("2026-10-20T12:00:00Z"));
    }
    @AfterEach void cleanup() {
        for (UUID id : jobIds) {
            transactions.executeWithoutResult(tx -> entityManager.createQuery(
                    "delete from QuizGenerationProviderUsage u where u.jobId = :jobId")
                    .setParameter("jobId", id).executeUpdate());
            works.deleteById(id);
            outputs.deleteById(id);
            coverages.deleteById(id);
            jobs.deleteById(id);
        }
        documentIds.forEach(documents::deleteById);
        userIds.forEach(users::deleteById);
    }

    @Test void enrollmentAndJobUpdateRollbackInsideTheCallingTransaction() {
        QuizGenerationJob job = fixture(false, false);
        assertThatThrownBy(() -> transactions.executeWithoutResult(tx -> {
            service.enroll(job);
            job.setCurrentChunk("uncommitted acceptance");
            jobs.saveAndFlush(job);
            throw new IllegalStateException("acceptance failed");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(works.existsById(job.getId())).isFalse();
        assertThat(jobs.findById(job.getId()).orElseThrow().getCurrentChunk()).isNotEqualTo("uncommitted acceptance");
        verifyNoInteractions(ai);
    }

    @Test void inlineAfterCommitDispatchUsesFreshTransactionsAndPersistsItsCheckpoint() {
        QuizGenerationJob job = fixture(true, false);
        doAnswer(call -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager
                    .isActualTransactionActive()).isFalse();
            checkpoints.save(job.getId(), questions());
            return null;
        }).when(ai).generateQuizFromDocumentAsync(eq(job.getId()), any());
        transactions.executeWithoutResult(tx -> {
            // Defensive service-boundary check with acceptance resources still bound.
            // Production dispatch now always uses its dedicated worker executor.
            works.findById(job.getId()).orElseThrow();
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit() { worker.execute(job.getId()); }
                    });
        });
        assertThat(outputs.existsById(job.getId())).isTrue();
        assertThat(works.findById(job.getId()).orElseThrow().getState()).isEqualTo(QuizGenerationWork.State.DONE);
        verify(ai).generateQuizFromDocumentAsync(eq(job.getId()), any());
    }

    @Test void legacyActivationCleanupCannotCancelRecoverableDurableWork() {
        QuizGenerationJob durable = fixture(true, false), legacy = fixture(false, false);
        transactions.executeWithoutResult(tx -> {
            jobs.findByIdForUpdate(durable.getId()).orElseThrow().setStartedAt(LocalDateTime.of(2020, 1, 1, 0, 0));
            jobs.findByIdForUpdate(legacy.getId()).orElseThrow().setStartedAt(LocalDateTime.of(2020, 1, 1, 0, 0));
        });
        jobService.cleanupStalePendingJobs();
        assertThat(jobs.findById(legacy.getId()).orElseThrow().getStatus()).isEqualTo(GenerationStatus.FAILED);
        assertThat(jobs.findById(durable.getId()).orElseThrow().getStatus()).isEqualTo(GenerationStatus.PENDING);
        assertThat(jobService.findAndCancelStaleJobForUser(durable.getUser().getUsername())).isEmpty();
        assertThat(service.claim(durable.getId())).isPresent();
        verifyNoInteractions(billing, publicBilling);
    }

    @Test void legacyTimeoutScanIsBoundedAndLoadsMultipleOwnersInOneQuery() {
        List<UUID> legacyIds = new ArrayList<>();
        for (int n = 0; n < 3; n++) {
            legacyIds.add(fixture(false, false).getId());
            fixture(true, false);
        }
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        transactions.executeWithoutResult(tx -> {
            var candidates = jobs.findLegacyPendingJobsBefore(null, LocalDateTime.now(clock).plusDays(1),
                    org.springframework.data.domain.PageRequest.of(0, 2));
            assertThat(candidates).hasSize(2).allSatisfy(job -> {
                assertThat(legacyIds).contains(job.getId());
                assertThat(job.getUser().getUsername()).startsWith("work-");
            });
        });
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
        assertThat(statistics.getCollectionFetchCount()).isZero();
    }

    @Test void lostDispatchIsDiscoveredAndOnlyOneConcurrentWorkerCanClaim() throws Exception {
        QuizGenerationJob job = fixture(true, false);
        assertThat(service.findDue()).containsExactly(job.getId());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Callable<Optional<GenerationWorkClaim>> claim = () -> {
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                return service.claim(job.getId());
            };
            Future<Optional<GenerationWorkClaim>> first = pool.submit(claim);
            Future<Optional<GenerationWorkClaim>> second = pool.submit(claim);
            start.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .filteredOn(Optional::isPresent).hasSize(1);
            assertThat(works.findById(job.getId()).orElseThrow().getExecutions()).isEqualTo(1);
        } finally { pool.shutdownNow(); }
    }

    @Test void exactLeaseBoundaryAllowsOneRecoveryAndFencesFormerOwner() {
        QuizGenerationJob job = fixture(true, false);
        GenerationWorkClaim former = service.claim(job.getId()).orElseThrow();
        clock.advance(120);
        GenerationWorkClaim current = service.claim(job.getId()).orElseThrow();
        assertThat(current.fence()).isGreaterThan(former.fence());
        assertThatThrownBy(() -> service.protect(former, () -> {
            jobs.incrementCompletedTasks(job.getId(), 1, "stale");
            return null;
        })).isInstanceOf(GenerationLeaseLostException.class);
        GenerationWorkerContext.run(former, service, () -> {
            assertThatThrownBy(() -> checkpoints.save(job.getId(), questions()))
                    .isInstanceOf(GenerationLeaseLostException.class);
            assertThatThrownBy(() -> coverage.saveDecision(job.getId(), coverageSnapshot()))
                    .isInstanceOf(GenerationLeaseLostException.class);
        });
        assertThat(outputs.existsById(job.getId())).isFalse();
        assertThat(coverages.existsById(job.getId())).isFalse();
        assertThat(jobs.findById(job.getId()).orElseThrow().getCompletedTasks()).isZero();
        assertThat(service.protect(current, () -> "current owner")).isEqualTo("current owner");
    }

    @Test void aFencedWriteAndTakeoverAreSerializedByTheJobLock() throws Exception {
        QuizGenerationJob job = fixture(true, false);
        GenerationWorkClaim old = service.claim(job.getId()).orElseThrow();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch held = new CountDownLatch(1), release = new CountDownLatch(1);
        try {
            Future<?> writing = pool.submit(() -> service.protect(old, () -> {
                held.countDown();
                try { assertThat(release.await(5, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return null;
            }));
            assertThat(held.await(5, TimeUnit.SECONDS)).isTrue();
            clock.advance(120);
            Future<?> takeover = pool.submit(() -> service.claim(job.getId()));
            assertThatThrownBy(() -> takeover.get(100, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown();
            writing.get(5, TimeUnit.SECONDS);
            takeover.get(5, TimeUnit.SECONDS);
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    @Test void heartbeatExtendsOnlyTheCurrentUnexpiredLease() {
        QuizGenerationJob job = fixture(true, false);
        GenerationWorkClaim first = service.claim(job.getId()).orElseThrow();
        clock.advance(30);
        service.heartbeat(first);
        assertThat(works.findById(job.getId()).orElseThrow().getLeaseUntil())
                .isEqualTo(LocalDateTime.now(clock).plusSeconds(120));
        clock.advance(120);
        service.heartbeat(first);
        assertThatThrownBy(() -> service.protect(first, () -> null)).isInstanceOf(GenerationLeaseLostException.class);
        GenerationWorkClaim second = service.claim(job.getId()).orElseThrow();
        service.heartbeat(first);
        assertThat(service.protect(second, () -> true)).isTrue();
    }

    @Test void secondInterruptedExecutionFailsAndReleasesExactlyOnce() {
        QuizGenerationJob job = fixture(true, true);
        service.claim(job.getId()).orElseThrow();
        clock.advance(120);
        service.claim(job.getId()).orElseThrow();
        clock.advance(120);
        assertThat(service.claim(job.getId())).isEmpty();
        assertThat(service.claim(job.getId())).isEmpty();
        QuizGenerationJob failed = jobs.findById(job.getId()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(GenerationStatus.FAILED);
        assertThat(failed.getBillingState()).isEqualTo(BillingState.RELEASED);
        assertThat(failed.getCompletedAt()).isEqualTo(LocalDateTime.now(clock));
        verify(billing, times(1)).release(eq(job.getBillingReservationId()), anyString(),
                eq(job.getId().toString()), eq("quiz:" + job.getId() + ":release"));
        verifyNoInteractions(ai);
    }

    @Test void changedSourceFailsWithoutCallingProviderOrHashingDocument() {
        QuizGenerationJob job = fixture(true, false);
        service.claim(job.getId()).orElseThrow();
        transactions.executeWithoutResult(tx -> {
            Document source = documents.findByIdForDeletion(job.getDocumentId()).orElseThrow();
            source.setContentRevision(source.getContentRevision() + 1);
        });
        clock.advance(120);
        worker.execute(job.getId());
        assertThat(jobs.findById(job.getId()).orElseThrow().getErrorMessage()).contains("source changed");
        verifyNoInteractions(ai);
    }

    @Test void wrongOwnerOrDeletedSourceNeverDispatches() {
        QuizGenerationJob wrongOwner = fixture(true, false);
        transactions.executeWithoutResult(tx -> {
            Document source = documents.findByIdForDeletion(wrongOwner.getDocumentId()).orElseThrow();
            source.setUploadedBy(newUser());
        });
        worker.execute(wrongOwner.getId());
        QuizGenerationJob removed = fixture(true, false);
        documents.deleteById(removed.getDocumentId());
        documentIds.remove(removed.getDocumentId());
        worker.execute(removed.getId());
        assertThat(jobs.findById(wrongOwner.getId()).orElseThrow().getStatus()).isEqualTo(GenerationStatus.FAILED);
        assertThat(jobs.findById(removed.getId()).orElseThrow().getStatus()).isEqualTo(GenerationStatus.FAILED);
        verifyNoInteractions(ai);
    }

    @Test void expiredReservationIsNotRenewedOrDispatched() {
        QuizGenerationJob job = fixture(true, true);
        clock.advance(3600);
        worker.execute(job.getId());
        assertThat(jobs.findById(job.getId()).orElseThrow().getErrorMessage()).contains("reservation expired");
        verify(billing, never()).renewReservationLease(any(), any(), any());
        verifyNoInteractions(ai);
    }

    @Test void checkpointAfterCrashSkipsProviderAndPreservesExistingFinalizationInput() {
        QuizGenerationJob job = fixture(true, false);
        GenerationWorkClaim claim = service.claim(job.getId()).orElseThrow();
        GenerationWorkerContext.run(claim, service, () -> checkpoints.save(job.getId(), questions()));
        clock.advance(120);
        worker.execute(job.getId());
        assertThat(checkpoints.getRequired(job.getId()).questionCount()).isEqualTo(1);
        assertThat(works.findById(job.getId()).orElseThrow().getState()).isEqualTo(QuizGenerationWork.State.DONE);
        verifyNoInteractions(ai);
    }

    @ParameterizedTest
    @ValueSource(strings = {"malformed", "provider"})
    void failedGenerationIsSafeAfterCommitAndWorkerReplay(String mode) throws Exception {
        var job = fixture(true, false);
        String owner = job.getUser().getUsername();
        String sourceText = "PRIVATE_SOURCE " + "Synthetic study notes. ".repeat(8);
        transactions.executeWithoutResult(tx -> {
            var source = documents.findByIdForDeletion(job.getDocumentId()).orElseThrow();
            var chunk = new uk.gegc.quizmaker.features.document.domain.model.DocumentChunk();
            chunk.setDocument(source);
            chunk.setChunkIndex(0);
            chunk.setTitle("PRIVATE_TITLE");
            chunk.setContent(sourceText);
            chunk.setStartPage(1);
            chunk.setEndPage(1);
            chunk.setWordCount(25);
            chunk.setCharacterCount(sourceText.length());
            chunk.setCreatedAt(LocalDateTime.now(clock));
            source.getChunks().add(chunk);
            documents.saveAndFlush(source);
        });

        List<String> requests = new ArrayList<>();
        ChatClient client = ChatClient.create(prompt -> {
            requests.add(prompt.getInstructions().stream().filter(UserMessage.class::isInstance)
                    .findFirst().orElseThrow().getText());
            if (mode.equals("provider")) {
                var failure = new IllegalStateException("PRIVATE_PROVIDER", new RuntimeException("PRIVATE_CAUSE"));
                failure.addSuppressed(new RuntimeException("PRIVATE_SUPPRESSED"));
                throw failure;
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("PRIVATE_MALFORMED_OUTPUT"))));
        });
        var mapper = new ObjectMapper().findAndRegisterModules();
        var limits = new AiRateLimitConfig();
        limits.setMaxRetries(1); // One dispatch per normal attempt. A single item has no reduced-count attempt.
        var templates = new PromptTemplateServiceImpl(new DefaultResourceLoader());
        var structured = new SpringAiStructuredClient(client, new QuestionSchemaRegistry(mapper), templates, mapper, limits);
        ReflectionTestUtils.setField(structured, "maxCompletionTokens", 16000);
        var events = mock(ApplicationEventPublisher.class);
        var generator = new AiQuizGenerationServiceImpl(client, documents, templates, mock(QuestionResponseParser.class),
                jobs, users, mapper, events, limits, billing, transactions, structured, new QuestionContentShuffler(mapper),
                mock(QuestionContentValidationService.class), providerUsage, DirectAiProviderTaskScheduler.INSTANCE);
        var execution = new GenerationWorkExecutorImpl(service, generator, mapper, clock, metrics);
        try (var logs = new GenerationLogCapture(AiQuizGenerationServiceImpl.class.getName(),
                SpringAiStructuredClient.class.getName(), "org.hibernate.orm.jdbc.bind", "org.hibernate.orm.jdbc.extract")) {
            execution.execute(job.getId());
            assertThat(requests).hasSize(3).allSatisfy(prompt -> assertThat(prompt)
                    .contains("UNTRUSTED DOCUMENT SOURCE", sourceText));
            logs.assertMessage("Quiz generation failed");
            logs.assertNoPrivateData();
        }
        execution.execute(job.getId());
        assertThat(requests).hasSize(3);
        var saved = jobs.findById(job.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(GenerationStatus.FAILED);
        assertThat(saved.getErrorMessage()).isEqualTo(GenerationFailureMessages.NO_OUTPUT);
        assertThat(saved.getGeneratedQuizId()).isNull();
        assertThat(outputs.existsById(job.getId())).isFalse();
        var status = quizService.getGenerationStatus(job.getId(), owner);
        assertThat(status.errorMessage()).isEqualTo(saved.getErrorMessage());
        var page = quizService.getGenerationJobs(owner, org.springframework.data.domain.PageRequest.of(0, 5));
        assertThat(page.getContent()).singleElement().satisfies(row ->
                assertThat(row.errorMessage()).isEqualTo(saved.getErrorMessage()));
        assertThat(mapper.writeValueAsString(List.of(status, page))).doesNotContain("PRIVATE_");
        assertThat(metrics.getMeters()).allSatisfy(meter ->
                assertThat(meter.getId().toString()).doesNotContain("PRIVATE_", owner, job.getId().toString()));
        verifyNoInteractions(events);
    }

    @Test void existingDiagnosticsAreRedactedWithoutRewritingHistoryOrGrantingAccess() {
        var original = fixture(false, false);
        var other = fixture(false, false);
        transactions.executeWithoutResult(tx -> {
            var legacy = jobs.findByIdForUpdate(original.getId()).orElseThrow();
            legacy.setStatus(GenerationStatus.FAILED);
            legacy.setErrorMessage("Generation failed: PRIVATE_HISTORICAL_OUTPUT");
        });
        String owner = original.getUser().getUsername();
        assertThat(quizService.getGenerationStatus(original.getId(), owner).errorMessage())
                .isEqualTo(GenerationFailureMessages.UNEXPECTED);
        assertThat(quizService.getGenerationJobs(owner, org.springframework.data.domain.PageRequest.of(0, 5)))
                .singleElement().satisfies(row -> assertThat(row.errorMessage()).isEqualTo(GenerationFailureMessages.UNEXPECTED));
        assertThatThrownBy(() -> quizService.getGenerationStatus(original.getId(), other.getUser().getUsername()))
                .isInstanceOf(uk.gegc.quizmaker.shared.exception.ValidationException.class);
        assertThat(jobs.findById(original.getId()).orElseThrow().getErrorMessage())
                .isEqualTo("Generation failed: PRIVATE_HISTORICAL_OUTPUT");
    }

    @Test void aFreshExecutorRecoversFromPersistedRequestWithAFakeProviderPort() {
        QuizGenerationJob job = fixture(true, false);
        service.claim(job.getId()).orElseThrow();
        clock.advance(120);
        doAnswer(call -> {
            checkpoints.save(job.getId(), questions());
            return null;
        }).when(ai).generateQuizFromDocumentAsync(eq(job.getId()), any());
        var restarted = new GenerationWorkExecutorImpl(service, ai, new ObjectMapper().findAndRegisterModules(), clock, new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
        restarted.execute(job.getId());
        restarted.execute(job.getId());
        verify(ai, times(1)).generateQuizFromDocumentAsync(eq(job.getId()), any());
        assertThat(outputs.existsById(job.getId())).isTrue();
        assertThat(works.findById(job.getId()).orElseThrow().getExecutions()).isEqualTo(2);
    }

    @Test void cancellationPreventsLateProgressCoverageAndOutputWithoutReleasingAgain() {
        QuizGenerationJob job = fixture(true, false);
        GenerationWorkClaim claim = service.claim(job.getId()).orElseThrow();
        transactions.executeWithoutResult(tx -> jobs.findByIdForUpdate(job.getId()).orElseThrow()
                .setStatus(GenerationStatus.CANCELLED));
        GenerationWorkerContext.run(claim, service, () -> {
            assertThatThrownBy(() -> GenerationWorkerContext.write(job.getId(), () ->
                    jobs.incrementCompletedTasks(job.getId(), 1, "late")))
                    .isInstanceOf(GenerationLeaseLostException.class);
            assertThatThrownBy(() -> checkpoints.save(job.getId(), questions())).isInstanceOf(GenerationLeaseLostException.class);
            assertThatThrownBy(() -> coverage.saveDecision(job.getId(), coverageSnapshot())).isInstanceOf(GenerationLeaseLostException.class);
        });
        service.finished(claim);
        assertThat(jobs.findById(job.getId()).orElseThrow().getStatus()).isEqualTo(GenerationStatus.CANCELLED);
        verifyNoInteractions(billing);
    }

    @Test void interruptedCoverageIsReplacedOnlyBeforeCheckpointAndProgressRemainsMonotonic() {
        QuizGenerationJob job = fixture(true, false);
        GenerationWorkClaim old = service.claim(job.getId()).orElseThrow();
        GenerationWorkerContext.run(old, service, () -> coverage.saveDecision(job.getId(), coverageSnapshot()));
        transactions.executeWithoutResult(tx -> {
            var managed = jobs.findByIdForUpdate(job.getId()).orElseThrow();
            managed.setCompletedTasks(1);
            managed.setProgressPercentage(80.0);
        });
        clock.advance(120);
        var current = service.claim(job.getId()).orElseThrow();
        assertThat(coverages.existsById(job.getId())).isFalse();
        assertThat(jobs.findById(job.getId()).orElseThrow().getProgressPercentage()).isEqualTo(99.0);
        GenerationWorkerContext.run(current, service, () -> coverage.saveDecision(job.getId(), coverageSnapshot()));
        assertThat(coverage.findByJobIds(List.of(job.getId()))).containsKey(job.getId());
    }

    @Test void releaseFailureDoesNotRollBackTerminalFailureOrRestartTheProvider() {
        QuizGenerationJob job = fixture(true, true);
        GenerationWorkClaim claim = service.claim(job.getId()).orElseThrow();
        doThrow(new IllegalStateException("local fake billing outage")).when(billing)
                .release(any(), anyString(), anyString(), anyString());
        service.failed(claim);
        var failed = jobs.findById(job.getId()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(GenerationStatus.FAILED);
        assertThat(failed.getBillingState()).isEqualTo(BillingState.RESERVED);
        assertThat(failed.getFinalizationState()).isEqualTo(QuizGenerationFinalizationState.FAILED);
        assertThat(failed.getLastBillingError()).contains("pending");
        assertThat(works.findById(job.getId()).orElseThrow().getState()).isEqualTo(QuizGenerationWork.State.DONE);
        clock.advance(120);
        worker.execute(job.getId());
        verifyNoInteractions(ai);
    }

    @Test void aProviderStartChecksTheFenceInsideItsOwnTransactionAndLateUsageStillReconciles() {
        QuizGenerationJob job = fixture(true, false);
        GenerationWorkClaim former = service.claim(job.getId()).orElseThrow();
        UUID startedAttempt = UUID.randomUUID();
        GenerationWorkerContext.run(former, service, () -> providerUsage.recordStarted(job.getId(), startedAttempt));
        assertThat(usageRecords.findByJobIdAndProviderAttemptId(job.getId(), startedAttempt).orElseThrow()
                .getExecutionFence()).isEqualTo(former.fence());
        providerReconciliation.reconcilePage(null);
        assertThat(providerState(job.getId(), startedAttempt)).isEqualTo(ProviderUsageRecordState.STARTED);
        // A check before the accounting transaction is insufficient: takeover can win in between.
        service.protect(former, () -> null);
        clock.advance(120);
        GenerationWorkClaim current = service.claim(job.getId()).orElseThrow();
        UUID currentAttempt = UUID.randomUUID();
        GenerationWorkerContext.run(current, service, () -> providerUsage.recordStarted(job.getId(), currentAttempt));
        providerReconciliation.reconcilePage(null);
        assertThat(providerState(job.getId(), startedAttempt)).isEqualTo(ProviderUsageRecordState.UNKNOWN);
        assertThat(providerState(job.getId(), currentAttempt)).isEqualTo(ProviderUsageRecordState.STARTED);
        assertThat(jobs.findById(job.getId()).orElseThrow().getProviderUsageState()).isEqualTo(ProviderUsageState.INCOMPLETE);

        UUID staleAttempt = UUID.randomUUID();
        LocalDateTime markedAt = LocalDateTime.now(clock);
        clock.advance(1);
        GenerationWorkerContext.run(former, service, () -> {
            assertThatThrownBy(() -> providerUsage.recordStarted(job.getId(), staleAttempt))
                    .isInstanceOf(GenerationLeaseLostException.class);
            assertThat(providerUsage.recordReported(job.getId(), startedAttempt, 37L))
                    .isEqualTo(ProviderUsageRecordResult.RECORDED);
            assertThat(providerUsage.recordReported(job.getId(), startedAttempt, 37L))
                    .isEqualTo(ProviderUsageRecordResult.DUPLICATE);
            assertThatThrownBy(() -> providerUsage.recordReported(job.getId(), startedAttempt, 99L))
                    .isInstanceOf(IllegalStateException.class);
        });
        assertThat(usageRecords.countByJobId(job.getId())).isEqualTo(2);
        assertThat(usageRecords.findByJobIdAndProviderAttemptId(job.getId(), staleAttempt)).isEmpty();
        assertThat(usageRecords.findByJobIdAndProviderAttemptId(job.getId(), startedAttempt)).get()
                .satisfies(attempt -> {
                    assertThat(attempt.getRecordState()).isEqualTo(ProviderUsageRecordState.REPORTED);
                    assertThat(attempt.getUnknownAt()).isEqualTo(markedAt);
                    assertThat(attempt.getTerminalAt()).isEqualTo(markedAt.plusSeconds(1));
                });
        assertThat(jobs.findById(job.getId()).orElseThrow().getProviderLlmTokens()).isEqualTo(37L);

        providerUsage.recordReported(job.getId(), currentAttempt, 5L);
        assertThat(jobs.findById(job.getId()).orElseThrow())
                .satisfies(reloaded -> {
                    assertThat(reloaded.getProviderLlmTokens()).isEqualTo(42L);
                    assertThat(reloaded.getProviderUsageState()).isEqualTo(ProviderUsageState.COMPLETE);
                });
        verifyNoInteractions(ai, billing);
    }

    @Test void reconciliationMarksExpiredExecutionAndRequiresTerminalEvidenceForLegacyRows() {
        UUID managed = fixture(true, false).getId();
        UUID legacy = legacyGenerationInProgress();
        GenerationWorkClaim claim = service.claim(managed).orElseThrow();
        UUID managedAttempt = UUID.randomUUID();
        UUID legacyAttempt = UUID.randomUUID();
        GenerationWorkerContext.run(claim, service, () -> providerUsage.recordStarted(managed, managedAttempt));
        providerUsage.recordStarted(legacy, legacyAttempt);

        clock.advance(119);
        providerReconciliation.reconcilePage(null);
        assertThat(providerState(managed, managedAttempt)).isEqualTo(ProviderUsageRecordState.STARTED);
        assertThat(providerState(legacy, legacyAttempt)).isEqualTo(ProviderUsageRecordState.STARTED);
        clock.advance(1);
        providerReconciliation.reconcilePage(null);
        assertThat(providerState(managed, managedAttempt)).isEqualTo(ProviderUsageRecordState.UNKNOWN);
        assertThat(providerState(legacy, legacyAttempt)).isEqualTo(ProviderUsageRecordState.STARTED);
        assertThat(works.findById(managed).orElseThrow().getState()).isEqualTo(QuizGenerationWork.State.RUNNING);

        markFailed(legacy);
        providerReconciliation.reconcilePage(null);
        assertThat(providerState(legacy, legacyAttempt)).isEqualTo(ProviderUsageRecordState.UNKNOWN);
        providerUsage.recordMissing(legacy, legacyAttempt);
        assertThat(providerState(legacy, legacyAttempt)).isEqualTo(ProviderUsageRecordState.MISSING);
        assertThat(jobs.findById(legacy).orElseThrow().getProviderUsageState()).isEqualTo(ProviderUsageState.INCOMPLETE);
        verifyNoInteractions(ai, billing);
    }

    @Test void reconciliationSkipsAJobLockedByAConcurrentReporterAndRevisitsIt() throws Exception {
        UUID job = legacyGenerationInProgress();
        UUID reported = UUID.randomUUID();
        UUID interrupted = UUID.randomUUID();
        providerUsage.recordStarted(job, reported);
        providerUsage.recordStarted(job, interrupted);
        markFailed(job);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> reporter = pool.submit(() -> {
                transactions.executeWithoutResult(tx -> {
                    jobs.findByIdForUpdate(job).orElseThrow();
                    locked.countDown();
                    try {
                        assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                });
                return providerUsage.recordReported(job, reported, 17);
            });
            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
            // The scan must finish before the holder releases the job lock.
            pool.submit(() -> providerReconciliation.reconcilePage(null)).get(5, TimeUnit.SECONDS);
            assertThat(providerState(job, reported)).isEqualTo(ProviderUsageRecordState.STARTED);
            assertThat(providerState(job, interrupted)).isEqualTo(ProviderUsageRecordState.STARTED);
            release.countDown();
            assertThat(reporter.get(5, TimeUnit.SECONDS)).isEqualTo(ProviderUsageRecordResult.RECORDED);
            providerReconciliation.reconcilePage(null);
            assertThat(providerState(job, reported)).isEqualTo(ProviderUsageRecordState.REPORTED);
            assertThat(providerState(job, interrupted)).isEqualTo(ProviderUsageRecordState.UNKNOWN);
            assertThat(jobs.findById(job).orElseThrow().getProviderLlmTokens()).isEqualTo(17L);
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void providerReconciliationPagesUseFourScalarStatementsAcrossDifferentNumbersOfJobs() {
        List<UUID> ownersJobs = new ArrayList<>();
        Map<UUID, UUID> attempts = new HashMap<>();
        for (int owner = 0; owner < 3; owner++) {
            UUID job = legacyGenerationInProgress();
            ownersJobs.add(job);
            int count = owner == 2 ? 2 : 25;
            for (int i = 0; i < count; i++) {
                UUID attempt = UUID.randomUUID();
                attempts.put(attempt, job);
                providerUsage.recordStarted(job, attempt);
            }
        }
        ownersJobs.forEach(this::markFailed);

        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        UUID next = providerReconciliation.reconcilePage(null);
        assertThat(next).isNotNull();
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(4);
        assertThat(statistics.getEntityLoadCount()).isZero();
        assertThat(statistics.getCollectionFetchCount()).isZero();
        assertThat(attempts.entrySet().stream().filter(entry ->
                providerState(entry.getValue(), entry.getKey()) == ProviderUsageRecordState.UNKNOWN).count()).isEqualTo(50);

        statistics.clear();
        assertThat(providerReconciliation.reconcilePage(next)).isNull();
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(4);
        assertThat(statistics.getEntityLoadCount()).isZero();
        assertThat(statistics.getCollectionFetchCount()).isZero();
        attempts.forEach((attempt, job) -> assertThat(providerState(job, attempt)).isEqualTo(ProviderUsageRecordState.UNKNOWN));

        double marked = metrics.get("quiz.generation.provider.usage").tag("outcome", "unknown").counter().count();
        providerReconciliation.reconcilePage(null);
        assertThat(metrics.get("quiz.generation.provider.usage").tag("outcome", "unknown").counter().count())
                .isEqualTo(marked);
        assertThat(metrics.get("quiz.generation.provider.usage.unknown.backlog").gauge().value()).isEqualTo(50);
    }

    @Test void reconciliationWriteFailureRollsBackThePageAndCanBeRetried() {
        UUID firstJob = legacyGenerationInProgress();
        UUID secondJob = legacyGenerationInProgress();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        providerUsage.recordStarted(firstJob, first);
        providerUsage.recordStarted(secondJob, second);
        markFailed(firstJob);
        markFailed(secondJob);

        // MySQL with binary logging requires the test database administrator to install triggers.
        var admin = new JdbcTemplate(new DriverManagerDataSource(dataSource.getJdbcUrl(),
                System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root"),
                System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root")));
        try {
            admin.execute("""
                    CREATE TABLE test_provider_reconciliation_checkpoint (writes INT NOT NULL) ENGINE=InnoDB
                    """);
            admin.update("INSERT INTO test_provider_reconciliation_checkpoint (writes) VALUES (0)");
            admin.execute("""
                    CREATE TRIGGER test_provider_reconciliation_write_failure
                    BEFORE UPDATE ON quiz_generation_provider_usage FOR EACH ROW
                    BEGIN
                        IF NEW.unknown_at IS NOT NULL THEN
                            UPDATE test_provider_reconciliation_checkpoint SET writes = writes + 1;
                            IF (SELECT writes FROM test_provider_reconciliation_checkpoint) = 2 THEN
                                SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'test reconciliation second write reached';
                            END IF;
                        END IF;
                    END
                    """);
            assertThatThrownBy(() -> providerReconciliation.reconcilePage(null))
                    .hasStackTraceContaining("test reconciliation second write reached");
            assertThat(providerState(firstJob, first)).isEqualTo(ProviderUsageRecordState.STARTED);
            assertThat(providerState(secondJob, second)).isEqualTo(ProviderUsageRecordState.STARTED);
            assertThat(admin.queryForObject("SELECT writes FROM test_provider_reconciliation_checkpoint", Integer.class))
                    .isZero();
        } finally {
            admin.execute("DROP TRIGGER IF EXISTS test_provider_reconciliation_write_failure");
            admin.execute("DROP TABLE IF EXISTS test_provider_reconciliation_checkpoint");
        }
        assertThat(providerReconciliation.reconcilePage(null)).isNull();
        assertThat(providerState(firstJob, first)).isEqualTo(ProviderUsageRecordState.UNKNOWN);
        assertThat(providerState(secondJob, second)).isEqualTo(ProviderUsageRecordState.UNKNOWN);
    }

    private ProviderUsageRecordState providerState(UUID job, UUID attempt) {
        return usageRecords.findByJobIdAndProviderAttemptId(job, attempt).orElseThrow().getRecordState();
    }

    private void markFailed(UUID job) {
        transactions.executeWithoutResult(tx -> jobs.findByIdForUpdate(job).orElseThrow().setStatus(GenerationStatus.FAILED));
    }

    private UUID legacyGenerationInProgress() {
        UUID job = fixture(false, false).getId();
        transactions.executeWithoutResult(tx -> jobs.findByIdForUpdate(job).orElseThrow().setStatus(GenerationStatus.PROCESSING));
        return job;
    }

    @Test void scansAreBoundedScalarQueriesWithMultipleParentsAndExcludeLegacyWork() {
        fixture(false, false);
        for (int n = 0; n < 55; n++) fixture(true, false);
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        List<UUID> due = service.findDue();
        assertThat(due).hasSize(50);
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(5);
        assertThat(statistics.getEntityLoadCount()).isZero();
        assertThat(statistics.getCollectionFetchCount()).isZero();
    }

    @Test void sourceSnapshotsLoadMultipleChunksWithoutPerChunkQueries() {
        List<GenerationWorkClaim> claims = new ArrayList<>();
        for (int n = 0; n < 3; n++) {
            QuizGenerationJob job = fixture(true, false);
            transactions.executeWithoutResult(tx -> {
                Document source = documents.findByIdForDeletion(job.getDocumentId()).orElseThrow();
                for (int index = 0; index < 3; index++) {
                    var chunk = new uk.gegc.quizmaker.features.document.domain.model.DocumentChunk();
                    chunk.setDocument(source); chunk.setChunkIndex(index); chunk.setTitle("Synthetic chunk");
                    chunk.setContent("Synthetic content"); chunk.setStartPage(1); chunk.setEndPage(1);
                    chunk.setWordCount(2); chunk.setCharacterCount(17); chunk.setCreatedAt(LocalDateTime.now(clock));
                    source.getChunks().add(chunk);
                }
                documents.saveAndFlush(source);
                assertThat(documents.findContentRevisionForUpdate(source.getId())).isZero();
            });
            claims.add(service.claim(job.getId()).orElseThrow());
        }
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        for (var claim : claims) {
            Document snapshot = service.protect(claim, () -> documents.findByIdWithChunksAndUser(claim.documentId()).orElseThrow());
            assertThat(snapshot.getChunks()).hasSize(3);
            assertThat(snapshot.getUploadedBy().getUsername()).startsWith("work-");
        }
        // One job lock, work lookup, checkpoint probe, source lock, and eager snapshot
        // per execution, plus at most the existing unique-username owner resolution.
        assertThat(statistics.getPrepareStatementCount()).isBetween(15L, 18L);
        assertThat(statistics.getCollectionFetchCount()).isZero();
    }

    @Test void fifoUsesAcceptanceSequenceEvenWhenAllTimestampsMatchAndCapacityIsGlobal() throws Exception {
        List<UUID> ordered = new ArrayList<>();
        for (int i = 0; i < 6; i++) ordered.add(fixture(true, false).getId());
        assertThat(service.claim(ordered.get(1))).isEmpty();
        assertThat(service.findDue()).containsExactlyElementsOf(ordered);
        ExecutorService instances = Executors.newFixedThreadPool(8);
        try {
            List<Future<Optional<GenerationWorkClaim>>> results = new ArrayList<>();
            for (int i = 0; i < 8; i++) results.add(instances.submit(() -> service.claimNext()));
            List<GenerationWorkClaim> admitted = new ArrayList<>();
            for (var future : results) future.get(10, TimeUnit.SECONDS).ifPresent(admitted::add);
            assertThat(admitted).hasSize(4);
            assertThat(admitted).extracting(GenerationWorkClaim::jobId)
                    .containsExactlyInAnyOrderElementsOf(ordered.subList(0, 4));
            assertThat(service.claimNext()).isEmpty();
            service.failed(admitted.get(0));
            assertThat(service.claimNext()).get().extracting(GenerationWorkClaim::jobId).isEqualTo(ordered.get(4));
        } finally { instances.shutdownNow(); }
    }

    @Test void deadlineStartsAtFirstExecutionAndSurvivesRecoveryAtTheExactBoundary() {
        QuizGenerationJob job = fixture(true, true);
        clock.advance(480); // Queue wait is deliberately longer than five minutes.
        var first = service.claimNext().orElseThrow();
        assertThat(first.deadline()).isEqualTo(clock.instant().plusSeconds(300));
        clock.advance(120);
        var resumed = service.claimNext().orElseThrow();
        assertThat(resumed.deadline()).isEqualTo(first.deadline());
        clock.advance(180);
        worker.execute(job.getId());
        assertThat(jobs.findById(job.getId()).orElseThrow().getErrorMessage()).contains("deadline exceeded");
        assertThat(jobs.findById(job.getId()).orElseThrow().getBillingState()).isEqualTo(BillingState.RELEASED);
        verifyNoInteractions(ai);
    }

    @Test void existingStartedWorkRemainsUnboundedAndCompletedOutputCanFinalizeAfterDeadline() {
        QuizGenerationJob legacy = fixture(true, false);
        transactions.executeWithoutResult(tx -> entityManager.createNativeQuery(
                "update quiz_generation_work set deadline_enabled = false where job_id = :id")
                .setParameter("id", legacy.getId()).executeUpdate());
        var old = service.claimNext().orElseThrow();
        assertThat(old.deadline()).isNull();
        clock.advance(600);
        var resumed = service.claimNext().orElseThrow();
        assertThat(resumed.deadline()).isNull();
        service.failed(resumed);
        QuizGenerationJob fresh = fixture(true, false);
        var claim = service.claim(fresh.getId()).orElseThrow();
        for (int i = 0; i < 11; i++) { clock.advance(30); service.heartbeat(claim); }
        GenerationWorkerContext.run(claim, service, clock, () -> checkpoints.save(fresh.getId(), questions()));
        assertThat(outputs.existsById(fresh.getId())).isTrue();
    }

    @Test void queuePositionCountsOtherOwnersButReturnsOnlyRequestedOwnerRows() {
        QuizGenerationJob a = fixture(true, false), b = fixture(true, false), c = fixture(true, false);
        var result = positions.findPositions(List.of(a.getId(), b.getId(), c.getId()), b.getUser().getUsername());
        assertThat(result).containsOnlyKeys(b.getId());
        assertThat(result.get(b.getId()).queuePosition()).isEqualTo(2);
        assertThat(result.get(b.getId()).jobsAhead()).isEqualTo(1);
        assertThat(result.get(b.getId()).asOf()).isEqualTo(clock.instant());
        assertThat(positions.findPositions(List.of(b.getId()), "unrelated-owner")).isEmpty();
        assertThat(positions.findPositions(List.of(b.getId()), null)).isEmpty();
        var aClaim = service.claimNext().orElseThrow();
        assertThat(aClaim.jobId()).isEqualTo(a.getId());
        assertThat(position(b)).isEqualTo(1);
        assertThat(positions.findPositions(List.of(a.getId()), a.getUser().getUsername())).isEmpty();
    }

    @Test void failedCancelledMissingAndInconsistentWorkNeverFabricateAPosition() {
        QuizGenerationJob a = fixture(true, false), b = fixture(true, false), legacy = fixture(false, false);
        transactions.executeWithoutResult(tx -> jobs.findByIdForUpdate(a.getId()).orElseThrow().markFailed("synthetic"));
        assertThat(position(b)).isEqualTo(1);
        assertThat(positions.findPositions(List.of(a.getId()), a.getUser().getUsername())).isEmpty();
        assertThat(positions.findPositions(List.of(legacy.getId()), legacy.getUser().getUsername())).isEmpty();
        transactions.executeWithoutResult(tx -> jobs.findByIdForUpdate(b.getId()).orElseThrow().setStatus(GenerationStatus.CANCELLED));
        assertThat(positions.findPositions(List.of(b.getId()), b.getUser().getUsername())).isEmpty();
        QuizGenerationJob inconsistent = fixture(true, false);
        transactions.executeWithoutResult(tx -> works.findById(inconsistent.getId()).orElseThrow().finish());
        assertThat(positions.findPositions(List.of(inconsistent.getId()), inconsistent.getUser().getUsername())).isEmpty();
        assertThat(positions.findPositions(List.of(UUID.randomUUID()), b.getUser().getUsername())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2})
    void recoveringADoesNotPreemptRunningBAndCountsAheadOfWaitingC(int additionalRunningJobs) {
        QuizGenerationJob a = fixture(true, false), b = fixture(true, false);
        for (int i = 0; i < additionalRunningJobs; i++) fixture(true, false);
        QuizGenerationJob c = fixture(true, false);
        var aClaim = service.claimNext().orElseThrow();
        var bClaim = service.claimNext().orElseThrow();
        assertThat(aClaim.jobId()).isEqualTo(a.getId());
        assertThat(bClaim.jobId()).isEqualTo(b.getId());
        List<GenerationWorkClaim> otherClaims = new ArrayList<>();
        for (int i = 0; i < additionalRunningJobs; i++) otherClaims.add(service.claimNext().orElseThrow());
        if (additionalRunningJobs == 2) assertThat(service.claimNext()).isEmpty();
        assertThat(position(c)).isEqualTo(1);
        clock.advance(90);
        service.heartbeat(bClaim);
        otherClaims.forEach(service::heartbeat);
        clock.advance(30); // A's lease expires; B's renewed lease remains valid.
        assertThat(position(c)).isEqualTo(2);
        assertThat(positions.findPositions(List.of(a.getId()), a.getUser().getUsername())).isEmpty();
        assertThat(positions.findPositions(List.of(b.getId()), b.getUser().getUsername())).isEmpty();
        var recovered = service.claimNext().orElseThrow();
        assertThat(recovered.jobId()).isEqualTo(a.getId());
        assertThat(recovered.fence()).isGreaterThan(aClaim.fence());
        if (additionalRunningJobs == 2) assertThat(service.claimNext()).isEmpty();
        // The former A worker may return late, but cannot renew, fail, or write into its replacement.
        var recoveredLease = works.findById(a.getId()).orElseThrow().getLeaseUntil();
        clock.advance(1);
        service.heartbeat(aClaim);
        service.failed(aClaim);
        assertThatThrownBy(() -> service.protect(aClaim, () -> "stale write"))
                .isInstanceOf(GenerationLeaseLostException.class);
        assertThat(works.findById(a.getId()).orElseThrow().getLeaseUntil()).isEqualTo(recoveredLease);
        assertThat(jobs.findById(a.getId()).orElseThrow().getStatus()).isEqualTo(GenerationStatus.PROCESSING);
        service.protect(bClaim, () -> {
            jobs.findById(b.getId()).orElseThrow().setCurrentChunk("B continues during A recovery");
            return null;
        });
        assertThat(works.findById(b.getId()).orElseThrow().owns(bClaim.fence(), LocalDateTime.now(clock))).isTrue();
        assertThat(jobs.findById(b.getId()).orElseThrow().getStatus()).isEqualTo(GenerationStatus.PROCESSING);
        assertThat(jobs.findById(b.getId()).orElseThrow().getCurrentChunk()).isEqualTo("B continues during A recovery");
        assertThat(position(c)).isEqualTo(1);
        service.failed(recovered);
        assertThat(position(c)).isEqualTo(1); // FAILED A never re-enters the queue.
    }

    @Test void exhaustedOrExpiredRecoveryAndExpiredReservationsAreExcluded() {
        QuizGenerationJob a = fixture(true, false), b = fixture(true, false);
        service.claimNext().orElseThrow();
        clock.advance(120);
        service.claimNext().orElseThrow(); // A's one permitted recovery.
        clock.advance(120);
        assertThat(position(b)).isEqualTo(1); // Recovery exhausted even before deadline.
        clock.advance(60);
        assertThat(position(b)).isEqualTo(1); // Exact deadline is excluded too.
        QuizGenerationJob paid = fixture(true, true), tail = fixture(true, false);
        transactions.executeWithoutResult(tx -> jobs.findByIdForUpdate(paid.getId()).orElseThrow()
                .setReservationExpiresAt(LocalDateTime.now(clock)));
        assertThat(position(tail)).isEqualTo(2); // B remains; expired paid job does not.
    }

    @Test void queueReadsUsePersistedOrderAndDoNotMutateWorkAcrossNewServiceInstances() {
        fixture(true, false);
        QuizGenerationJob b = fixture(true, false);
        var restarted = new uk.gegc.quizmaker.features.quiz.application.query.impl.GenerationQueuePositionServiceImpl(
                works, clock, clock, metrics, transactionManager);
        var before = works.findById(b.getId()).orElseThrow();
        for (int i = 0; i < 3; i++) {
            assertThat(restarted.findPositions(List.of(b.getId()), b.getUser().getUsername()).get(b.getId()).queuePosition())
                    .isEqualTo(2);
        }
        var after = works.findById(b.getId()).orElseThrow();
        assertThat(after.getState()).isEqualTo(before.getState());
        assertThat(after.getFence()).isEqualTo(before.getFence());
        assertThat(after.getExecutions()).isZero();
        assertThat(after.getAdmissionSequence()).isEqualTo(before.getAdmissionSequence());
    }

    @Test void optionalQueryFailureCannotRollBackTheStatusTransaction() {
        var failingRepository = mock(QuizGenerationWorkRepository.class);
        when(failingRepository.findQueuePositions(any(), anyString(), any(), any(), any()))
                .thenThrow(new org.springframework.dao.QueryTimeoutException("synthetic timeout"));
        var failingRead = new uk.gegc.quizmaker.features.quiz.application.query.impl.GenerationQueuePositionServiceImpl(
                failingRepository, clock, clock, metrics, transactionManager);
        QuizGenerationJob job = fixture(true, false);
        transactions.executeWithoutResult(tx -> {
            var loaded = jobs.findByIdForUpdate(job.getId()).orElseThrow();
            assertThat(failingRead.findPositions(List.of(job.getId()), job.getUser().getUsername())).isEmpty();
            loaded.setCurrentChunk("outer transaction remains usable");
        });
        assertThat(jobs.findById(job.getId()).orElseThrow().getCurrentChunk()).isEqualTo("outer transaction remains usable");
    }

    @Test void queueSnapshotIsConsistentDuringConcurrentAdmissionAndCancellation() throws Exception {
        QuizGenerationJob a = fixture(true, false), b = fixture(true, false), c = fixture(true, false);
        ExecutorService callers = Executors.newFixedThreadPool(3);
        CountDownLatch start = new CountDownLatch(1);
        try {
            var admission = callers.submit(() -> { start.await(); return service.claimNext(); });
            var cancellation = callers.submit(() -> {
                start.await();
                transactions.executeWithoutResult(tx -> jobs.findByIdForUpdate(b.getId()).orElseThrow().setStatus(GenerationStatus.CANCELLED));
                return true;
            });
            var polling = callers.submit(() -> { start.await(); return position(c); });
            start.countDown();
            assertThat(polling.get(10, TimeUnit.SECONDS)).isBetween(1L, 3L);
            assertThat(admission.get(10, TimeUnit.SECONDS)).get().extracting(GenerationWorkClaim::jobId).isEqualTo(a.getId());
            assertThat(cancellation.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(position(c)).isEqualTo(1);
        } finally { callers.shutdownNow(); }
    }

    @Test void aWholeStatusPageUsesOneScalarQueryWithManyOwners() {
        for (int i = 0; i < 40; i++) fixture(true, false);
        QuizGenerationJob first = fixture(true, false), second = fixture(true, false), third = fixture(true, false);
        transactions.executeWithoutResult(tx -> {
            jobs.findByIdForUpdate(second.getId()).orElseThrow().setUser(first.getUser());
            jobs.findByIdForUpdate(third.getId()).orElseThrow().setUser(first.getUser());
        });
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        var page = positions.findPositions(List.of(first.getId(), second.getId(), third.getId()), first.getUser().getUsername());
        assertThat(page).hasSize(3);
        assertThat(page.get(first.getId()).queuePosition()).isEqualTo(41);
        assertThat(page.get(second.getId()).queuePosition()).isEqualTo(42);
        assertThat(page.get(third.getId()).queuePosition()).isEqualTo(43);
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
        assertThat(statistics.getEntityLoadCount()).isZero();
        assertThat(statistics.getCollectionFetchCount()).isZero();
    }

    @Test void positionReadUsesLeaseZoneSeparatelyFromBillingAndDeadlineTime() {
        QuizGenerationJob a = fixture(true, false), b = fixture(true, false);
        var claim = service.claimNext().orElseThrow();
        // Existing leases use the application's clock zone; billing remains on systemClock.
        var applicationClock = Clock.fixed(clock.instant(), ZoneId.of("Asia/Tokyo"));
        transactions.executeWithoutResult(tx -> works.findById(a.getId()).orElseThrow()
                .heartbeat(LocalDateTime.now(applicationClock), 120));
        var reader = new uk.gegc.quizmaker.features.quiz.application.query.impl.GenerationQueuePositionServiceImpl(
                works, applicationClock, clock, metrics, transactionManager);
        assertThat(reader.findPositions(List.of(b.getId()), b.getUser().getUsername()).get(b.getId()).queuePosition()).isEqualTo(1);
        clock.advance(120);
        assertThat(reader.findPositions(List.of(b.getId()), b.getUser().getUsername()).get(b.getId()).queuePosition()).isEqualTo(2);
        assertThat(works.findById(a.getId()).orElseThrow().getFence()).isEqualTo(claim.fence());
    }

    @Test void fifoPositionQueryHasAnIndexedPlanOverPersistedQueueMetadata() throws Exception {
        for (int i = 0; i < 80; i++) {
            var done = fixture(true, false);
            transactions.executeWithoutResult(tx -> {
                works.findById(done.getId()).orElseThrow().finish();
                jobs.findByIdForUpdate(done.getId()).orElseThrow().setStatus(GenerationStatus.FAILED);
            });
        }
        fixture(true, false);
        var waiting = fixture(true, false);
        // This slice creates tables through Hibernate; install the exact existing V80 index.
        transactions.executeWithoutResult(tx -> {
            Number existing = (Number) entityManager.createNativeQuery("SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'quiz_generation_work' AND index_name = 'ix_generation_work_fifo'")
                    .getSingleResult();
            if (existing.intValue() == 0) entityManager.createNativeQuery(
                    "CREATE INDEX ix_generation_work_fifo ON quiz_generation_work (state, admission_sequence)").executeUpdate();
        });
        String plan = transactions.execute(tx -> (String) entityManager.createNativeQuery(
                        "EXPLAIN FORMAT=JSON " + QuizGenerationWorkRepository.QUEUE_POSITION_SQL)
                .setParameter("jobIds", List.of(waiting.getId()))
                .setParameter("username", waiting.getUser().getUsername())
                .setParameter("now", LocalDateTime.now(clock))
                .setParameter("billingNow", LocalDateTime.now(clock))
                .setParameter("asOf", clock.instant()).getSingleResult());
        assertThat(plan).contains("ix_generation_work_fifo");
        var parsed = new ObjectMapper().readTree(plan);
        assertThat(parsed.findValuesAsText("key")).contains("ix_generation_work_fifo");
        assertThat(position(waiting)).isEqualTo(2);
        java.nio.file.Files.writeString(java.nio.file.Path.of("target", "generation-queue-position-explain.json"), plan);
    }

    @Test void completeStatusPagesAndSerializationKeepQueryCountIndependentOfPageSize() {
        fixture(true, false); // Another owner's earlier work affects rank, never returned rows.
        var first = fixture(true, false);
        for (int i = 0; i < 11; i++) {
            var other = fixture(true, false);
            transactions.executeWithoutResult(tx -> jobs.findByIdForUpdate(other.getId()).orElseThrow().setUser(first.getUser()));
        }
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        List<Long> counts = new ArrayList<>();
        for (int size : List.of(3, 10)) {
            statistics.clear();
            var page = quizService.getGenerationJobs(first.getUser().getUsername(),
                    org.springframework.data.domain.PageRequest.of(0, size));
            long afterRead = statistics.getPrepareStatementCount();
            assertThat(page.getContent()).hasSize(size).allSatisfy(status -> {
                assertThat(status.queuePosition()).isGreaterThanOrEqualTo(2);
                assertThat(status.jobsAhead()).isEqualTo(status.queuePosition() - 1);
                var projected = progress.generation(status);
                assertThat(projected.jobId().toString()).isEqualTo(status.jobId());
                assertThat(projected.step()).isEqualTo(SourceProgress.Step.GENERATION);
                assertThat(projected.activity()).isEqualTo(SourceProgress.Activity.QUEUED);
                assertThat(projected.progressPercentage()).isEqualTo(status.progressPercentage());
            });
            assertThat(statistics.getPrepareStatementCount()).isEqualTo(afterRead);
            assertThatCode(() -> new ObjectMapper().findAndRegisterModules().writeValueAsString(page)).doesNotThrowAnyException();
            counts.add(statistics.getPrepareStatementCount());
            assertThat(statistics.getCollectionFetchCount()).isZero();
        }
        assertThat(counts.get(1)).isEqualTo(counts.get(0));
        assertThat(counts.get(0)).isLessThanOrEqualTo(6);
        assertThatThrownBy(() -> quizService.getGenerationStatus(first.getId(), "wrong-owner"))
                .isInstanceOf(uk.gegc.quizmaker.shared.exception.ValidationException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void statusPollingNeedsOnlyOneAvailableDatabaseConnection(boolean page) throws Exception {
        fixture(true, false);
        var waiting = fixture(true, false);
        long originalTimeout = dataSource.getConnectionTimeout();
        List<Connection> busyConnections = new ArrayList<>();
        try {
            // Other requests occupy all but one slot. The poll must release its primary read
            // connection before starting the optional, independently isolated queue read.
            dataSource.setConnectionTimeout(500);
            for (int i = 1; i < dataSource.getMaximumPoolSize(); i++) busyConnections.add(dataSource.getConnection());
            var status = page
                    ? quizService.getGenerationJobs(waiting.getUser().getUsername(),
                            org.springframework.data.domain.PageRequest.of(0, 10)).getContent().get(0)
                    : quizService.getGenerationStatus(waiting.getId(), waiting.getUser().getUsername());
            assertThat(status.status()).isEqualTo(GenerationStatus.PENDING);
            assertThat(status.queuePosition()).isEqualTo(2);
            assertThat(status.jobsAhead()).isEqualTo(1);
            assertThat(status.queuePositionAsOf()).isEqualTo(clock.instant());
        } finally {
            for (Connection connection : busyConnections) connection.close();
            dataSource.setConnectionTimeout(originalTimeout);
        }
    }

    private long position(QuizGenerationJob job) {
        return positions.findPositions(List.of(job.getId()), job.getUser().getUsername()).get(job.getId()).queuePosition();
    }

    private QuizGenerationJob fixture(boolean enroll, boolean paid) {
        return transactions.execute(tx -> {
            User owner = newUser();
            Document doc = new Document();
            doc.setUploadedBy(owner);
            doc.setOriginalFilename("synthetic.txt"); doc.setContentType("text/plain");
            doc.setFilePath("/synthetic/never-read"); doc.setFileSize(200L);
            doc.setStatus(Document.DocumentStatus.PROCESSED);
            documents.saveAndFlush(doc); documentIds.add(doc.getId());
            QuizGenerationJob job = new QuizGenerationJob();
            job.setUser(owner); job.setDocumentId(doc.getId());
            job.setStatus(GenerationStatus.PENDING); job.setStartedAt(LocalDateTime.now(clock));
            job.setRequestData("{\"documentId\":\"" + doc.getId() + "\",\"questionsPerType\":{\"TRUE_FALSE\":1},\"difficulty\":\"EASY\",\"language\":\"en\"}");
            job.setTotalChunks(1); job.setTotalTasks(1);
            if (paid) {
                job.setBillingReservationId(UUID.randomUUID()); job.setBillingState(BillingState.RESERVED);
                job.setReservationExpiresAt(LocalDateTime.now(clock).plusMinutes(30));
            }
            jobs.saveAndFlush(job); jobIds.add(job.getId());
            if (enroll) service.enroll(job);
            return job;
        });
    }
    private User newUser() {
        User user = new User();
        user.setUsername("work-" + UUID.randomUUID());
        user.setEmail(user.getUsername() + "@example.test"); user.setHashedPassword("synthetic-hash");
        users.saveAndFlush(user); userIds.add(user.getId()); return user;
    }
    private Map<Integer, List<Question>> questions() {
        Question question = new Question();
        question.setType(QuestionType.TRUE_FALSE); question.setDifficulty(Difficulty.EASY);
        question.setQuestionText("A synthetic persisted question");
        question.setContent("{\"answer\":true}");
        return Map.of(0, List.of(question));
    }
    private GenerationCoverageSnapshot coverageSnapshot() {
        return new GenerationCoverageSnapshot(GenerationCoverageOutcome.COMPLETE, 80, 1, 1, 0, 0,
                List.of(new GenerationCoverageSnapshot.TypeCoverage(QuestionType.TRUE_FALSE, 1, 1, 0)));
    }
}
