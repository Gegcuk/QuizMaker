package uk.gegc.quizmaker.features.quiz.application.generation.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.ai.application.AiQuizGenerationService;
import uk.gegc.quizmaker.features.ai.application.impl.AiQuizGenerationServiceImpl;
import uk.gegc.quizmaker.features.ai.application.impl.PromptTemplateServiceImpl;
import uk.gegc.quizmaker.features.ai.application.impl.SpringAiStructuredClient;
import uk.gegc.quizmaker.features.ai.infra.parser.QuestionResponseParser;
import uk.gegc.quizmaker.features.ai.infra.schema.QuestionSchemaRegistry;
import uk.gegc.quizmaker.features.document.domain.model.DocumentChunk;
import uk.gegc.quizmaker.features.question.application.QuestionContentShuffler;
import uk.gegc.quizmaker.features.question.application.impl.QuestionContentValidationServiceImpl;
import uk.gegc.quizmaker.features.question.infra.factory.QuestionHandlerFactory;
import uk.gegc.quizmaker.features.question.infra.handler.TrueFalseHandler;
import uk.gegc.quizmaker.features.quiz.application.impl.QuizFreshnessServiceImpl;
import uk.gegc.quizmaker.shared.config.AiRateLimitConfig;
import uk.gegc.quizmaker.shared.security.AppPermissionEvaluator;
import uk.gegc.quizmaker.shared.testing.DirectAiProviderTaskScheduler;
import uk.gegc.quizmaker.features.billing.application.*;
import uk.gegc.quizmaker.features.billing.application.impl.*;
import uk.gegc.quizmaker.features.billing.domain.model.*;
import uk.gegc.quizmaker.features.billing.infra.mapping.*;
import uk.gegc.quizmaker.features.billing.infra.repository.*;
import uk.gegc.quizmaker.features.category.domain.model.Category;
import uk.gegc.quizmaker.features.category.domain.repository.CategoryRepository;
import uk.gegc.quizmaker.features.document.application.DocumentProcessingService;
import uk.gegc.quizmaker.features.document.domain.model.Document;
import uk.gegc.quizmaker.features.document.domain.repository.DocumentRepository;
import uk.gegc.quizmaker.features.question.domain.model.*;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionRepository;
import uk.gegc.quizmaker.features.quiz.application.QuizGenerationJobService;
import uk.gegc.quizmaker.features.quiz.application.generation.*;
import uk.gegc.quizmaker.features.quiz.config.QuizJobProperties;
import uk.gegc.quizmaker.features.quiz.domain.model.*;
import uk.gegc.quizmaker.features.quiz.domain.repository.*;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.config.FeatureFlags;

import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real local ledger transactions. The selected-output scenarios also run generation and assembly. */
@DataJpaTest
@ActiveProfiles("test-mysql")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create",
        "quiz.jobs.finalization.recovery-grace-seconds=0",
        "spring.jpa.properties.hibernate.generate_statistics=true"})
@Import({GenerationWorkServiceImpl.class, GenerationWorkExecutorImpl.class,
        QuizGenerationFacadeImpl.class, QuizGenerationCheckpointServiceImpl.class,
        QuizAssemblyServiceImpl.class, QuizFreshnessServiceImpl.class,
        QuizGenerationCoverageServiceImpl.class, QuizGenerationCoverageEventListener.class,
        QuizGenerationCheckpointEventListener.class,
        QuizGenerationCheckpointCodec.class, ProviderUsageServiceImpl.class,
        BillingServiceImpl.class, InternalBillingServiceImpl.class, GenerationTariffServiceImpl.class,
        uk.gegc.quizmaker.features.quiz.config.GenerationLeaseSchedulingConfig.class,
        BalanceMapperImpl.class, ReservationMapperImpl.class, TokenTransactionMapperImpl.class,
        GenerationWorkBillingMySqlIntegrationTest.Config.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Tag("db-serial")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class GenerationWorkBillingMySqlIntegrationTest {
    static class TestClock extends Clock {
        final AtomicReference<Instant> time = new AtomicReference<>(Instant.now());
        void advance(long seconds) { time.updateAndGet(t -> t.plusSeconds(seconds)); }
        public ZoneId getZone() { return ZoneId.systemDefault(); }
        public Clock withZone(ZoneId zone) {
            var source = this;
            return new Clock() {
                public ZoneId getZone() { return zone; }
                public Clock withZone(ZoneId otherZone) { return source.withZone(otherZone); }
                public Instant instant() { return source.instant(); }
            };
        }
        public Instant instant() { return time.get(); }
    }
    @TestConfiguration(proxyBeanMethods = false)
    static class Config {
        @Bean TestClock systemClock() { return new TestClock(); }
        // Production has a configurable primary clock and a distinct billing/system clock.
        @Bean @Primary Clock applicationClock(TestClock systemClock) {
            return systemClock.withZone(ZoneOffset.ofHours(-12));
        }
        @Bean QuizJobProperties properties() {
            var properties = new QuizJobProperties();
            properties.getFinalization().setRecoveryGraceSeconds(0);
            return properties;
        }
        @Bean BillingProperties billingProperties() {
            var properties = new BillingProperties();
            properties.setReservationSweeperMs(Duration.ofDays(1).toMillis());
            return properties;
        }
        @Bean ObjectMapper mapper() { return new ObjectMapper().findAndRegisterModules(); }
        @Bean MeterRegistry metrics() { return new SimpleMeterRegistry(); }
        @Bean FeatureFlags flags() { return new FeatureFlags(); }
    }

    @Autowired GenerationWorkService work;
    @Autowired GenerationWorkExecutor worker;
    @Autowired QuizGenerationFacade facade;
    @MockitoBean QuizGenerationStartAllowance startAllowance;
    @MockitoSpyBean QuizGenerationCheckpointService checkpoints;
    @Autowired ProviderUsageService usage;
    @MockitoSpyBean InternalBillingService billing;
    @Autowired BillingService billingService;
    @Autowired TransactionTemplate transactions;
    @Autowired EntityManagerFactory entityManagerFactory;
    @Autowired TestClock clock;
    @Autowired Clock applicationClock;
    @Autowired FeatureFlags flags;
    @Autowired QuizGenerationJobRepository jobs;
    @Autowired QuizGenerationWorkRepository works;
    @Autowired QuizGenerationOutputCheckpointRepository outputs;
    @Autowired QuizRepository quizzes;
    @Autowired QuestionRepository questions;
    @Autowired CategoryRepository categories;
    @Autowired UserRepository users;
    @Autowired DocumentRepository documents;
    @Autowired BalanceRepository balances;
    @Autowired ReservationRepository reservations;
    @Autowired TokenTransactionRepository ledger;
    @Autowired QuizGenerationProviderUsageRepository usageRecords;
    @MockitoBean AiQuizGenerationService ai;
    @MockitoSpyBean QuizAssemblyService assembly;
    @MockitoBean AppPermissionEvaluator permissions;
    @Autowired ApplicationEventPublisher publisher;
    @Autowired QuizGenerationCoverageService coverage;
    @Autowired QuizGenerationCoverageRepository decisions;
    @Autowired QuizOwnerFreshnessRepository freshness;
    @Autowired ObjectMapper mapper;
    @MockitoBean QuizGenerationJobService jobService;
    @MockitoBean DocumentProcessingService documentProcessing;
    @MockitoBean EstimationService estimation;
    @MockitoBean QuizGenerationIdempotencyService idempotency;
    @MockitoBean QuizGenerationRequestCanonicalizer canonicalizer;
    @MockitoBean BillingMetricsService billingMetrics;
    final List<QuizGenerationJob> fixtures = new ArrayList<>();
    final List<UUID> categoryIds = new ArrayList<>();
    final List<UUID> generatedQuestionIds = new ArrayList<>();

    @BeforeEach void resetClock() {
        // MySQL DATETIME(6) persists microseconds; Linux Instant.now() can also include nanoseconds.
        clock.time.set(Instant.now().truncatedTo(ChronoUnit.MICROS));
    }

    @AfterEach void cleanup() {
        for (var job : fixtures) {
            usageRecords.findAll().stream().filter(u -> u.getJobId().equals(job.getId()))
                    .forEach(usageRecords::delete);
            var owned = quizzes.findByCreatorId(job.getUser().getId());
            freshness.deleteAllByIdInBatch(owned.stream().map(Quiz::getId).toList());
            quizzes.deleteAllInBatch(owned);
            decisions.deleteById(job.getId());
            ledger.findByUserId(job.getUser().getId()).forEach(ledger::delete);
            outputs.deleteById(job.getId());
            works.deleteById(job.getId());
            jobs.deleteById(job.getId());
            reservations.deleteById(job.getBillingReservationId());
            balances.deleteById(job.getUser().getId());
            documents.deleteById(job.getDocumentId());
            users.deleteById(job.getUser().getId());
        }
        questions.deleteAllByIdInBatch(generatedQuestionIds);
        categoryIds.forEach(categories::deleteById);
    }

    @Test void aReleaseTransactionRollbackCannotResurrectGenerationAndRecoveryReleasesOnce() {
        var job = fixture();
        var claim = work.claim(job.getId()).orElseThrow();
        doThrow(new IllegalStateException("local injected billing transaction failure")).doNothing()
                .when(billingMetrics).incrementTokensReleased(eq(job.getUser().getId()), anyLong(), anyString());
        work.failed(claim);
        var failed = jobs.findById(job.getId()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(GenerationStatus.FAILED);
        assertThat(failed.getFinalizationState()).isEqualTo(QuizGenerationFinalizationState.FAILED);
        assertThat(failed.getBillingState()).isEqualTo(BillingState.RESERVED);
        assertThat(works.findById(job.getId()).orElseThrow().getState()).isEqualTo(QuizGenerationWork.State.DONE);
        assertThat(reservations.findById(job.getBillingReservationId()).orElseThrow().getState())
                .isEqualTo(ReservationState.ACTIVE);
        assertBalance(job, 996, 4);
        assertThat(ledger.findByUserId(job.getUser().getId())).extracting(TokenTransaction::getType)
                .containsExactly(TokenTransactionType.RESERVE);
        clock.advance(120);
        worker.execute(job.getId());
        facade.recoverStalledQuizGenerationFinalizations();
        facade.recoverStalledQuizGenerationFinalizations();
        assertReleasedOnce(job);
        verifyNoInteractions(ai, assembly);
    }

    @Test void anExpiredReservationCannotStartGenerationWhenTheApplicationClockUsesAnotherZone() {
        var job = fixture();
        transactions.executeWithoutResult(tx -> {
            var expiredAt = LocalDateTime.now(clock).minusMinutes(1);
            jobs.findByIdForUpdate(job.getId()).orElseThrow().setReservationExpiresAt(expiredAt);
            reservations.findById(job.getBillingReservationId()).orElseThrow().setExpiresAt(expiredAt);
        });
        worker.execute(job.getId());
        var failed = jobs.findById(job.getId()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(GenerationStatus.FAILED);
        assertThat(failed.getErrorMessage()).isEqualTo("Generation reservation expired before recovery");
        assertThat(failed.getDurationSeconds()).isBetween(0L, 5L);
        assertThat(failed.getFinalizationCompletedAt())
                .isCloseTo(failed.getCompletedAt(), within(1, ChronoUnit.MILLIS));
        assertThat(works.findById(job.getId()).orElseThrow().getExecutions()).isZero();
        assertReleasedOnce(job);
        verifyNoInteractions(ai, assembly);
    }

    @Test void executionLeasesRetainTheirExistingClockWhileTheReservationRemainsValid() {
        var job = fixture();
        var first = work.claim(job.getId()).orElseThrow();
        assertThat(works.findById(job.getId()).orElseThrow().getLeaseUntil())
                .isCloseTo(LocalDateTime.now(applicationClock).plusSeconds(120), within(1, ChronoUnit.MILLIS));
        clock.advance(119);
        assertThat(work.claim(job.getId())).isEmpty();
        clock.advance(1);
        var recovered = work.claim(job.getId()).orElseThrow();
        assertThat(recovered.fence()).isGreaterThan(first.fence());
        assertThat(jobs.findById(job.getId()).orElseThrow().getBillingState()).isEqualTo(BillingState.RESERVED);
        assertBalance(job, 996, 4);
        verifyNoInteractions(ai, assembly);
    }

    @Test void recoveryUsesThePersistedLeaseBoundaryWhenTheClockHasNanosecondPrecision() {
        clock.time.set(Instant.now().truncatedTo(ChronoUnit.SECONDS).plusNanos(123_456_789));
        var job = fixture();
        var first = work.claim(job.getId()).orElseThrow();
        var persistedDeadline = works.findById(job.getId()).orElseThrow().getLeaseUntil();
        assertThat(persistedDeadline.getNano() % 1_000).isZero();
        assertThat(persistedDeadline).isCloseTo(LocalDateTime.now(applicationClock).plusSeconds(120),
                within(1, ChronoUnit.MICROS));
        var deadline = persistedDeadline.atZone(applicationClock.getZone()).toInstant();

        clock.time.set(deadline.minusNanos(1));
        assertThat(work.claim(job.getId())).isEmpty();
        assertThat(work.protect(first, () -> true)).isTrue();

        clock.time.set(deadline);
        var recovered = work.claim(job.getId()).orElseThrow();
        assertThat(recovered.fence()).isGreaterThan(first.fence());
        assertThatThrownBy(() -> work.protect(first, () -> true))
                .isInstanceOf(GenerationLeaseLostException.class);
        assertBalance(job, 996, 4);
        assertThat(ledger.findByUserId(job.getUser().getId())).extracting(TokenTransaction::getType)
                .containsExactly(TokenTransactionType.RESERVE);
        verifyNoInteractions(ai, assembly);
    }

    @Test void reservationRenewalAfterTheRecoveryScanPreventsStaleFailureAndRelease() throws Exception {
        var job = fixture();
        var claim = work.claim(job.getId()).orElseThrow();
        transactions.executeWithoutResult(tx -> {
            var expiredAt = LocalDateTime.now().minusMinutes(1);
            jobs.findByIdForUpdate(job.getId()).orElseThrow().setReservationExpiresAt(expiredAt);
            reservations.findById(job.getBillingReservationId()).orElseThrow().setExpiresAt(expiredAt);
        });
        CountDownLatch scanned = new CountDownLatch(1), resume = new CountDownLatch(1);
        doAnswer(call -> {
            var batch = (QuizGenerationCheckpointService.RecoveryBatch) call.callRealMethod();
            assertThat(batch.expiredUncheckpointed()).contains(job.getId());
            scanned.countDown();
            assertThat(resume.await(10, TimeUnit.SECONDS)).isTrue();
            return batch;
        }).when(checkpoints).findRecoveryBatch(anyInt(), anyInt());
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> recovery = executor.submit(facade::recoverStalledQuizGenerationFinalizations);
            assertThat(scanned.await(10, TimeUnit.SECONDS)).isTrue();
            work.protect(claim, () -> {
                var renewed = billing.renewReservationLease(job.getUser().getId(), job.getBillingReservationId(), job.getId());
                jobs.findByIdForUpdate(job.getId()).orElseThrow().setReservationExpiresAt(renewed.expiresAt());
                return null;
            });
            resume.countDown();
            assertThat(recovery.get(10, TimeUnit.SECONDS)).isZero();
            var running = jobs.findById(job.getId()).orElseThrow();
            assertThat(running.getStatus()).isEqualTo(GenerationStatus.PROCESSING);
            assertThat(running.getBillingState()).isEqualTo(BillingState.RESERVED);
            assertThat(reservations.findById(job.getBillingReservationId()).orElseThrow().getState())
                    .isEqualTo(ReservationState.ACTIVE);
            assertBalance(job, 996, 4);
            assertThat(ledger.findByUserId(job.getUser().getId())).extracting(TokenTransaction::getType)
                    .containsExactly(TokenTransactionType.RESERVE);
            assertThat(work.protect(claim, () -> true)).isTrue();
            verifyNoInteractions(ai, assembly);
        } finally {
            resume.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void recoveryScanAcrossSeveralOwnersUsesFourBoundedScalarQueries() {
        List<UUID> expiredIds = new ArrayList<>();
        for (int n = 0; n < 3; n++) {
            var job = fixture();
            work.claim(job.getId()).orElseThrow();
            transactions.executeWithoutResult(tx -> jobs.findByIdForUpdate(job.getId()).orElseThrow()
                    .setReservationExpiresAt(LocalDateTime.now(clock).minusMinutes(1)));
            expiredIds.add(job.getId());
        }
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        var batch = checkpoints.findRecoveryBatch(0, 2);
        assertThat(batch.expiredUncheckpointed()).hasSize(2).allMatch(expiredIds::contains);
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(4);
        assertThat(statistics.getEntityLoadCount()).isZero();
        assertThat(statistics.getCollectionFetchCount()).isZero();
    }

    @Test void concurrentFailureNotificationsReleaseTheRealReservationOnce() throws Exception {
        var job = fixture();
        var claim = work.claim(job.getId()).orElseThrow();
        CountDownLatch ready = new CountDownLatch(2), start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Callable<Void> fail = () -> {
                ready.countDown();
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                work.failed(claim);
                return null;
            };
            Future<Void> first = executor.submit(fail), second = executor.submit(fail);
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            first.get(10, TimeUnit.SECONDS); second.get(10, TimeUnit.SECONDS);
            facade.recoverStalledQuizGenerationFinalizations();
            assertReleasedOnce(job);
            verifyNoInteractions(ai, assembly);
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void concurrentRecoveryOfPendingReleaseProducesOneLedgerEffect() throws Exception {
        var job = fixture();
        var claim = work.claim(job.getId()).orElseThrow();
        doThrow(new IllegalStateException("local billing transaction failure")).doNothing()
                .when(billingMetrics).incrementTokensReleased(eq(job.getUser().getId()), anyLong(), anyString());
        work.failed(claim);
        assertThat(jobs.findById(job.getId()).orElseThrow().getBillingState()).isEqualTo(BillingState.RESERVED);
        CountDownLatch ready = new CountDownLatch(2), start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Callable<Integer> recover = () -> {
                ready.countDown();
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                return facade.recoverStalledQuizGenerationFinalizations();
            };
            Future<Integer> first = executor.submit(recover), second = executor.submit(recover);
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            first.get(10, TimeUnit.SECONDS); second.get(10, TimeUnit.SECONDS);
            facade.recoverStalledQuizGenerationFinalizations();
            assertReleasedOnce(job);
            verifyNoInteractions(ai, assembly);
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void lostConfirmationAfterReleaseCommitIsReconciledWithoutAnotherLedgerEntry() {
        var job = fixture();
        var claim = work.claim(job.getId()).orElseThrow();
        doThrow(new IllegalStateException("local billing transaction failure")).doNothing()
                .when(billingMetrics).incrementTokensReleased(eq(job.getUser().getId()), anyLong(), anyString());
        work.failed(claim);
        String key = "quiz:" + job.getId() + ":finalization-release";
        doAnswer(call -> {
            call.callRealMethod(); // No caller transaction: the real billing transaction has committed.
            throw new IllegalStateException("simulated lost release confirmation");
        }).doCallRealMethod().when(billing).release(eq(job.getBillingReservationId()), anyString(), anyString(), eq(key));
        facade.recoverStalledQuizGenerationFinalizations();
        assertThat(jobs.findById(job.getId()).orElseThrow().getBillingState()).isEqualTo(BillingState.RESERVED);
        assertThat(reservations.findById(job.getBillingReservationId()).orElseThrow().getState())
                .isEqualTo(ReservationState.RELEASED);
        assertBalance(job, 1000, 0);
        facade.recoverStalledQuizGenerationFinalizations();
        assertReleasedOnce(job);
        verify(billing, times(2)).release(eq(job.getBillingReservationId()), anyString(), anyString(), eq(key));
        verifyNoInteractions(ai, assembly);
    }

    @Test void exhaustedRecoveryReleasesTheRealReservationWithoutAnAdditionalCharge() {
        var job = fixture();
        work.claim(job.getId()).orElseThrow();
        clock.advance(120);
        work.claim(job.getId()).orElseThrow();
        clock.advance(120);
        worker.execute(job.getId());
        worker.execute(job.getId());
        facade.recoverStalledQuizGenerationFinalizations();
        assertReleasedOnce(job);
        verifyNoInteractions(ai, assembly);
    }

    @Test void aFormerWorkerCannotReleaseOrChargeTheReplacementReservation() {
        var job = fixture();
        var former = work.claim(job.getId()).orElseThrow();
        clock.advance(120);
        var current = work.claim(job.getId()).orElseThrow();
        work.failed(former);
        work.finished(former);
        assertThat(jobs.findById(job.getId()).orElseThrow().getStatus()).isEqualTo(GenerationStatus.PROCESSING);
        assertBalance(job, 996, 4);
        assertThat(ledger.findByUserId(job.getUser().getId())).extracting(TokenTransaction::getType)
                .containsExactly(TokenTransactionType.RESERVE);
        work.failed(current);
        assertReleasedOnce(job);
        verifyNoInteractions(ai, assembly);
    }

    @Test void aSweptExpiredReservationIsNeverRenewedOrChargedByRecovery() {
        var job = fixture();
        work.claim(job.getId()).orElseThrow();
        transactions.executeWithoutResult(tx -> {
            var expiredAt = LocalDateTime.now().minusMinutes(1);
            jobs.findByIdForUpdate(job.getId()).orElseThrow().setReservationExpiresAt(expiredAt);
            reservations.findById(job.getBillingReservationId()).orElseThrow().setExpiresAt(expiredAt);
        });
        billingService.expireReservations();
        clock.advance(120);
        worker.execute(job.getId());
        assertThat(jobs.findById(job.getId()).orElseThrow().getStatus()).isEqualTo(GenerationStatus.FAILED);
        assertReleasedOnce(job);
        verifyNoInteractions(ai, assembly);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void restartAndDuplicateFinalizationProduceOneQuizAndOneStoredTariffCharge(boolean billingEnabled) {
        flags.setBilling(billingEnabled);
        var job = fixture();
        work.claim(job.getId()).orElseThrow();
        clock.advance(120);
        doAnswer(call -> {
            UUID attempt = UUID.randomUUID();
            usage.recordStarted(job.getId(), attempt);
            usage.recordReported(job.getId(), attempt, 20_000L);
            var question = new Question();
            question.setType(QuestionType.TRUE_FALSE); question.setDifficulty(Difficulty.EASY);
            question.setQuestionText("A synthetic recovered question"); question.setContent("{\"answer\":true}");
            checkpoints.save(job.getId(), Map.of(0, List.of(question)));
            return null;
        }).when(ai).generateQuizFromDocumentAsync(eq(job.getId()), any());
        doAnswer(call -> {
            Category category = new Category(); category.setName("ledger-" + UUID.randomUUID());
            category.setDescription("Synthetic recovery category");
            categories.saveAndFlush(category); categoryIds.add(category.getId());
            return category;
        }).when(assembly).getOrCreateAICategory();
        doReturn(Set.of()).when(assembly).resolveTags(any());
        doAnswer(call -> {
            Quiz quiz = new Quiz();
            quiz.setCreator(call.getArgument(0)); quiz.setCategory(call.getArgument(3));
            quiz.setTitle("Recovered synthetic quiz");
            quiz.setDescription("Local test fixture"); quiz.setVisibility(Visibility.PRIVATE);
            quiz.setStatus(QuizStatus.DRAFT); quiz.setDifficulty(Difficulty.EASY);
            quiz.setEstimatedTime(1); quiz.setIsTimerEnabled(false); quiz.setIsRepetitionEnabled(false);
            return quizzes.saveAndFlush(quiz);
        }).when(assembly).createConsolidatedQuiz(any(), anyList(), any(), any(), anySet(), any(), anyInt());
        new GenerationWorkExecutorImpl(work, ai, new ObjectMapper().findAndRegisterModules(), java.time.Clock.systemUTC(), new io.micrometer.core.instrument.simple.SimpleMeterRegistry()).execute(job.getId());
        clock.advance(1); // Advance to the next recovery scan without relying on wall-clock timing.
        facade.recoverStalledQuizGenerationFinalizations();
        facade.recoverStalledQuizGenerationFinalizations();
        worker.execute(job.getId());
        var completed = jobs.findById(job.getId()).orElseThrow();
        assertThat(completed.getStatus()).isEqualTo(GenerationStatus.COMPLETED);
        assertThat(completed.getBillingCommittedTokens()).isEqualTo(4L);
        assertThat(completed.getProviderLlmTokens()).isEqualTo(20_000L);
        assertThat(quizzes.existsById(completed.getGeneratedQuizId())).isTrue();
        assertThat(quizzes.findByCreatorId(job.getUser().getId())).hasSize(1);
        assertBalance(job, 996, 0);
        assertThat(ledger.findByUserId(job.getUser().getId())).extracting(TokenTransaction::getType)
                .containsExactlyInAnyOrder(TokenTransactionType.RESERVE, TokenTransactionType.COMMIT);
        verify(ai, times(1)).generateQuizFromDocumentAsync(eq(job.getId()), any());
        verify(assembly, times(1)).createConsolidatedQuiz(any(), anyList(), any(), any(), anySet(), any(), anyInt());
    }

    @ParameterizedTest
    @ValueSource(ints = {8, 9, 10})
    void selectedMixedOutputSurvivesRecoveryAndSettlesOnlyAcceptedTypes(int target) {
        verifySelectedOutput(target, false);
    }

    @Test
    void overlappingChaptersKeepTheGloballyUsefulRetryThroughRecoveryAndSettlement() {
        verifySelectedOutput(9, true);
    }

    private void verifySelectedOutput(int target, boolean overlapping) {
        flags.setBilling(true);
        var job = fixture(true);
        var model = new SelectedSourcesModel(target, overlapping);
        var client = ChatClient.create(model);
        var templates = new PromptTemplateServiceImpl(new DefaultResourceLoader());
        var limits = new AiRateLimitConfig();
        var structured = new SpringAiStructuredClient(client, new QuestionSchemaRegistry(mapper), templates, mapper, limits);
        ReflectionTestUtils.setField(structured, "maxCompletionTokens", 16000);
        var content = new QuestionContentValidationServiceImpl(new QuestionHandlerFactory(List.of(new TrueFalseHandler())));
        var generator = new AiQuizGenerationServiceImpl(client, documents, templates, mock(QuestionResponseParser.class),
                jobs, users, mapper, publisher, limits, billing, transactions, structured,
                new QuestionContentShuffler(mapper), content, usage, DirectAiProviderTaskScheduler.INSTANCE);

        // Simulate a lost worker before any output, then a restart after the real checkpoint writer.
        work.claim(job.getId()).orElseThrow();
        clock.advance(120);
        new GenerationWorkExecutorImpl(work, generator, mapper, clock, new SimpleMeterRegistry()).execute(job.getId());
        if (overlapping) {
            assertThat(model.sources).containsExactlyInAnyOrder(5, 8, 8, 5, 8);
            assertThat(model.counts).containsExactly(5, 5, 5, 1, 1);
        } else {
            assertThat(model.sources).containsExactlyInAnyOrder(5, 8, 5, 8);
            assertThat(model.counts).containsExactly(5, 5, 2, target == 8 ? 2 : 1);
        }
        var decision = coverage.findByJobIds(List.of(job.getId())).get(job.getId());
        assertThat(decision.acceptedTotal()).isEqualTo(target);
        assertThat(decision.missingTotal()).isEqualTo(10 - target);
        assertThat(decision.types()).singleElement().satisfies(type ->
                assertThat(type.accepted()).isEqualTo(target));
        assertThat(jobs.findById(job.getId()).orElseThrow().getProgressPercentage()).isLessThan(100.0);

        if (target == 8) {
            assertThat(decision.outcome()).isEqualTo(GenerationCoverageOutcome.FAILED_THRESHOLD);
            assertThat(checkpoints.exists(job.getId())).isFalse();
            assertThat(quizzes.findByCreatorId(job.getUser().getId())).isEmpty();
            assertReleasedOnce(job);
            return;
        }
        assertThat(decision.outcome()).isEqualTo(target == 9 ? GenerationCoverageOutcome.PARTIAL
                : GenerationCoverageOutcome.COMPLETE);
        var persisted = checkpoints.getRequired(job.getId()).chunkQuestions();
        assertThat(persisted).containsOnlyKeys(5, 8);
        if (overlapping) {
            assertThat(persisted.get(5)).hasSize(5);
            assertThat(persisted.get(8)).hasSize(4).extracting(Question::getQuestionText)
                    .anyMatch(stem -> stem.endsWith("раздел 8, пример 3"));
        }
        persisted.forEach((index, questions) -> assertThat(questions).extracting(Question::getQuestionText)
                .allMatch(stem -> stem.contains("раздел " + index)));
        assertThat(quizzes.findByCreatorId(job.getUser().getId())).isEmpty();
        clock.advance(1);
        facade.recoverStalledQuizGenerationFinalizations();
        facade.recoverStalledQuizGenerationFinalizations();
        worker.execute(job.getId());
        verifyNoInteractions(ai);
        assertThat(model.counts).hasSize(overlapping ? 5 : 4);
        assertThat(checkpoints.exists(job.getId())).isFalse();
        var completed = jobs.findById(job.getId()).orElseThrow();
        assertThat(completed.getStatus()).isEqualTo(GenerationStatus.COMPLETED);
        assertThat(completed.getProgressPercentage()).isEqualTo(100.0);
        assertThat(completed.getTotalQuestionsGenerated()).isEqualTo(target);
        assertThat(completed.getBillingAcceptedQuestionTypeCount()).isEqualTo(1);
        assertThat(completed.getBillingCommittedTokens()).isEqualTo(4L);
        assertBalance(job, 996, 0);
        assertThat(ledger.findByUserId(job.getUser().getId())).extracting(TokenTransaction::getType)
                .containsExactlyInAnyOrder(TokenTransactionType.RESERVE, TokenTransactionType.COMMIT);
        assertThat(quizzes.findByCreatorId(job.getUser().getId())).hasSize(3);
        var saved = quizzes.findByIdWithQuestions(completed.getGeneratedQuizId()).orElseThrow();
        saved.getQuestions().forEach(question -> generatedQuestionIds.add(question.getId()));
        assertThat(saved.getQuestions()).hasSize(target).extracting(Question::getQuestionText)
                .doesNotHaveDuplicates().noneMatch(stem -> stem.contains("Отклонённый"))
                .containsExactlyInAnyOrderElementsOf(persisted.values().stream()
                        .flatMap(List::stream).map(Question::getQuestionText).toList());
        verify(assembly).createChunkQuiz(any(), anyList(), eq(5), any(), any(), anySet(), eq(job.getDocumentId()));
        verify(assembly).createChunkQuiz(any(), anyList(), eq(8), any(), any(), anySet(), eq(job.getDocumentId()));
    }

    private final class SelectedSourcesModel implements ChatModel {
        int remainingReplacements;
        final List<Integer> sources = new ArrayList<>();
        final List<Integer> counts = new ArrayList<>();

        final boolean overlapping;

        SelectedSourcesModel(int target, boolean overlapping) {
            this.overlapping = overlapping;
            remainingReplacements = overlapping ? 0 : target - 8;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            String user = prompt.getInstructions().stream().filter(UserMessage.class::isInstance)
                    .map(message -> ((UserMessage) message).getText()).findFirst().orElseThrow();
            int source = user.contains("SELECTED_5") ? 5 : user.contains("SELECTED_8") ? 8 : -1;
            boolean shortFirstAttempt = overlapping && source == 8 && !sources.contains(8);
            sources.add(source);
            int count = user.contains("exactly 5 TRUE_FALSE") ? 5 : user.contains("exactly 2 TRUE_FALSE") ? 2
                    : user.contains("exactly 1 TRUE_FALSE") ? 1 : -1;
            counts.add(count);
            var response = mapper.createObjectNode();
            var questions = response.putArray("questions");
            // The first response for section 8 repeats one question from section 5.
            // Its retry contributes four distinct questions and one invalid explanation.
            for (int i = 0; i < (shortFirstAttempt ? 4 : count); i++) {
                boolean replacement = count < 5 && i == 0 && remainingReplacements > 0;
                if (replacement) remainingReplacements--;
                int number = count == 5 ? i : replacement ? 5 : 0;
                var item = questions.addObject().put("type", "TRUE_FALSE").put("difficulty", "EASY")
                        .put("questionText", "Земля движется вокруг Солнца по орбите, раздел " + source + ", пример " + number)
                        .put("hint", "1995").put("explanation", "Земля движется вокруг Солнца по эллиптической орбите.").put("confidence", 0.70);
                item.putObject("content").put("answer", true);
                if (shortFirstAttempt && i == 3) {
                    item.put("questionText", "Земля движется вокруг Солнца по орбите, раздел 5, пример 0");
                } else if (count == 5 && i == 4 && (!overlapping || source == 8)) {
                    item.put("questionText", "Отклонённый вопрос о движении Земли, раздел " + source);
                    if (source == 5) item.put("unexpected", true);
                    else item.put("explanation", "The Earth travels around the Sun in an elliptical orbit once a year.");
                }
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(response.toString()))));
        }
    }

    private QuizGenerationJob fixture() {
        return fixture(false);
    }

    private QuizGenerationJob fixture(boolean selectedSources) {
        return transactions.execute(tx -> {
            User owner = new User(); owner.setUsername("ledger-" + UUID.randomUUID());
            owner.setEmail(owner.getUsername() + "@example.test"); owner.setHashedPassword("synthetic");
            users.saveAndFlush(owner);
            Balance balance = new Balance(); balance.setUserId(owner.getId()); balance.setAvailableTokens(1000);
            balances.saveAndFlush(balance);
            var reserved = billing.reserve(owner.getId(), 4, "local-recovery-test", "reserve:" + UUID.randomUUID());
            Document source = new Document(); source.setUploadedBy(owner); source.setOriginalFilename("synthetic.txt");
            source.setContentType("text/plain"); source.setFilePath("/synthetic/never-read"); source.setFileSize(1000L);
            source.setStatus(Document.DocumentStatus.PROCESSED); documents.saveAndFlush(source);
            var job = new QuizGenerationJob(); job.setUser(owner); job.setDocumentId(source.getId());
            job.setStatus(GenerationStatus.PENDING); job.setStartedAt(LocalDateTime.now(clock));
            job.setTotalChunks(1); job.setTotalTasks(1);
            job.setRequestData("{\"documentId\":\"" + source.getId() + "\",\"questionsPerType\":{\"TRUE_FALSE\":1},\"difficulty\":\"EASY\",\"language\":\"en\"}");
            job.setBillingReservationId(reserved.id()); job.setBillingState(BillingState.RESERVED);
            job.setBillingEstimatedTokens(4L); job.setReservationExpiresAt(reserved.expiresAt());
            job.setBillingTariffVersion("v1-content-length-per-question-type"); job.setBillingBaseTokens(3L);
            job.setBillingTokensPerThousandCharacters(new BigDecimal("0.35"));
            job.setBillingQuotedContentCharacters(1000L); job.setBillingQuotedQuestionTypeCount(1);
            if (selectedSources) {
                for (int index : List.of(0, 1, 5, 8)) {
                    DocumentChunk chunk = new DocumentChunk();
                    chunk.setDocument(source);
                    chunk.setChunkIndex(index);
                    chunk.setTitle("Section " + index);
                    chunk.setContent(("SELECTED_" + index + " Earth orbits the Sun. ").repeat(10));
                    chunk.setCharacterCount(chunk.getContent().length());
                    chunk.setWordCount(60);
                    chunk.setStartPage(index + 1);
                    chunk.setEndPage(index + 1);
                    chunk.setCreatedAt(LocalDateTime.now(clock));
                    source.getChunks().add(chunk);
                }
                documents.saveAndFlush(source);
                job.setTotalChunks(2);
                job.setTotalTasks(2);
                job.setRequestData("""
                        {"documentId":"%s","quizScope":"SPECIFIC_CHUNKS","chunkIndices":[5,8],
                         "questionsPerType":{"TRUE_FALSE":5},"difficulty":"EASY","language":"ru"}
                        """.formatted(source.getId()));
            }
            jobs.saveAndFlush(job); billing.attachReservationToJob(owner.getId(), reserved.id(), job.getId());
            work.enroll(job); fixtures.add(job); return job;
        });
    }

    private void assertReleasedOnce(QuizGenerationJob job) {
        assertThat(jobs.findById(job.getId()).orElseThrow().getBillingState()).isEqualTo(BillingState.RELEASED);
        assertThat(reservations.findById(job.getBillingReservationId()).orElseThrow().getState())
                .isEqualTo(ReservationState.RELEASED);
        assertBalance(job, 1000, 0);
        assertThat(ledger.findByUserId(job.getUser().getId())).extracting(TokenTransaction::getType)
                .containsExactlyInAnyOrder(TokenTransactionType.RESERVE, TokenTransactionType.RELEASE);
    }

    private void assertBalance(QuizGenerationJob job, long available, long reserved) {
        var balance = balances.findByUserId(job.getUser().getId()).orElseThrow();
        assertThat(balance.getAvailableTokens()).isEqualTo(available);
        assertThat(balance.getReservedTokens()).isEqualTo(reserved);
    }
}
