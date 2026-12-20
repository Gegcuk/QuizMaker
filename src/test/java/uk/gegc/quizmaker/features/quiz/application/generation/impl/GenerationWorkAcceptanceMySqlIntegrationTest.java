package uk.gegc.quizmaker.features.quiz.application.generation.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.*;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.ai.application.AiProviderTaskScheduler;
import uk.gegc.quizmaker.features.ai.application.AiQuizGenerationService;
import uk.gegc.quizmaker.features.ai.application.StructuredAiClient;
import uk.gegc.quizmaker.features.ai.application.impl.AiQuizGenerationServiceImpl;
import uk.gegc.quizmaker.features.ai.application.impl.PromptTemplateServiceImpl;
import uk.gegc.quizmaker.features.ai.infra.parser.QuestionResponseParser;
import uk.gegc.quizmaker.features.billing.application.*;
import uk.gegc.quizmaker.features.billing.application.impl.*;
import uk.gegc.quizmaker.features.billing.domain.model.*;
import uk.gegc.quizmaker.features.billing.infra.mapping.*;
import uk.gegc.quizmaker.features.billing.infra.repository.*;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;
import uk.gegc.quizmaker.features.document.application.*;
import uk.gegc.quizmaker.features.document.application.impl.DocumentProcessingServiceImpl;
import uk.gegc.quizmaker.features.document.domain.model.Document;
import uk.gegc.quizmaker.features.document.domain.model.DocumentChunk;
import uk.gegc.quizmaker.features.document.domain.repository.DocumentRepository;
import uk.gegc.quizmaker.features.document.infra.mapping.DocumentMapper;
import uk.gegc.quizmaker.features.question.application.QuestionContentShuffler;
import uk.gegc.quizmaker.features.question.application.QuestionContentValidationService;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.api.dto.GenerateQuizFromDocumentRequest;
import uk.gegc.quizmaker.features.quiz.api.dto.QuizGenerationStatus;
import uk.gegc.quizmaker.features.quiz.api.dto.QuizScope;
import uk.gegc.quizmaker.features.quiz.application.generation.*;
import uk.gegc.quizmaker.features.quiz.application.impl.QuizGenerationJobServiceImpl;
import uk.gegc.quizmaker.features.quiz.config.GenerationLeaseSchedulingConfig;
import uk.gegc.quizmaker.features.quiz.config.QuizJobProperties;
import uk.gegc.quizmaker.features.quiz.domain.events.QuizGenerationRequestedEvent;
import uk.gegc.quizmaker.features.quiz.domain.model.*;
import uk.gegc.quizmaker.features.quiz.domain.repository.*;
import uk.gegc.quizmaker.features.quiz.infra.repository.MySqlQuizGenerationStartAllowance;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.config.AiRateLimitConfig;
import uk.gegc.quizmaker.shared.config.FeatureFlags;
import uk.gegc.quizmaker.shared.exception.RateLimitExceededException;
import uk.gegc.quizmaker.shared.exception.UserNotAuthorizedException;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Exercises acceptance through the public facade; no pre-created job, work, or reservation. */
@DataJpaTest
@ActiveProfiles("test-mysql")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create"})
@Import({QuizGenerationFacadeImpl.class, QuizGenerationJobServiceImpl.class, MySqlQuizGenerationStartAllowance.class,
        AiQuizGenerationServiceImpl.class, GenerationWorkExecutorImpl.class, GenerationLeaseSchedulingConfig.class,
        AiRateLimitConfig.class, QuestionContentShuffler.class,
        QuizGenerationIdempotencyServiceImpl.class, QuizGenerationRequestCanonicalizer.class,
        GenerationWorkServiceImpl.class, QuizGenerationCheckpointServiceImpl.class, QuizGenerationCheckpointCodec.class,
        BillingServiceImpl.class, InternalBillingServiceImpl.class, EstimationServiceImpl.class,
        GenerationTariffServiceImpl.class, TranscriptionQuoteServiceImpl.class, PromptTemplateServiceImpl.class,
        DocumentProcessingServiceImpl.class, DocumentMapper.class, DocumentProcessingLimits.class,
        BalanceMapperImpl.class, ReservationMapperImpl.class, TokenTransactionMapperImpl.class,
        GenerationWorkAcceptanceMySqlIntegrationTest.Config.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Tag("db-serial")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class GenerationWorkAcceptanceMySqlIntegrationTest {
    @TestConfiguration(proxyBeanMethods = false)
    static class Config {
        @Bean Clock systemClock() { return Clock.systemDefaultZone(); }
        @Bean QuizJobProperties properties() { return new QuizJobProperties(); }
        @Bean BillingProperties billingProperties() {
            var properties = new BillingProperties();
            properties.getTranscription().setTokensPerMinute("10");
            return properties;
        }
        @Bean ObjectMapper mapper() { return new ObjectMapper().findAndRegisterModules(); }
        @Bean MeterRegistry metrics() { return new SimpleMeterRegistry(); }
        @Bean FeatureFlags flags() { return new FeatureFlags(); }
        @Bean AcceptanceListener acceptanceListener(QuizGenerationJobRepository jobs, QuizGenerationWorkRepository works) {
            return new AcceptanceListener(jobs, works);
        }
    }

    static class AcceptanceListener implements ApplicationListener<QuizGenerationRequestedEvent> {
        private final QuizGenerationJobRepository jobs;
        private final QuizGenerationWorkRepository works;
        UUID jobId;
        UUID reservationId;
        boolean fail;

        AcceptanceListener(QuizGenerationJobRepository jobs, QuizGenerationWorkRepository works) {
            this.jobs = jobs;
            this.works = works;
        }

        @Override public void onApplicationEvent(QuizGenerationRequestedEvent event) {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            jobId = event.getJobId();
            reservationId = jobs.findById(jobId).orElseThrow().getBillingReservationId();
            // The failure must happen after enrollment, rather than before its insert.
            assertThat(works.findById(jobId)).isPresent();
            if (fail) throw new IllegalStateException("synthetic acceptance failure after work registration");
        }
    }

    @Autowired QuizGenerationFacade facade;
    @Autowired EstimationService estimates;
    @Autowired Clock clock;
    @MockitoBean TranscriptionQuoteAuthority recordingAuthority;
    @Autowired QuizGenerationJobRepository jobs;
    @Autowired QuizGenerationWorkRepository works;
    @Autowired QuizGenerationOperationRepository operations;
    @Autowired ReservationRepository reservations;
    @Autowired BalanceRepository balances;
    @Autowired TokenTransactionRepository ledger;
    @Autowired UserRepository users;
    @Autowired DocumentRepository documents;
    @Autowired TransactionTemplate transactions;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean MySqlQuizGenerationStartAllowance startAllowance;
    @Autowired EntityManager entityManager;
    @Autowired AcceptanceListener listener;
    @Autowired GenerationWorkExecutor executor;
    @MockitoSpyBean AiQuizGenerationService ai;
    @MockitoBean ChatClient chat;
    @MockitoBean StructuredAiClient structured;
    @MockitoBean AiProviderTaskScheduler scheduler;
    @MockitoBean QuestionResponseParser responseParser;
    @MockitoBean QuestionContentValidationService validation;
    @MockitoBean ProviderUsageService usage;
    @MockitoBean QuizAssemblyService assembly;
    @MockitoBean BillingMetricsService billingMetrics;
    // Unused ingestion/storage boundaries: acceptance only reads an already processed source.
    @MockitoBean DocumentChunkingService chunking;
    @MockitoBean DocumentUploadStagingService staging;
    @MockitoBean DocumentParseExecutor parser;
    @MockitoBean DocumentDeletionService deletion;
    @MockitoBean DocumentIngestionMetrics ingestionMetrics;

    User owner;
    Document source;
    GenerateQuizFromDocumentRequest request;
    String key;

    @BeforeAll static void applyAdmissionSchema(@Autowired DataSource dataSource) {
        // This slice uses Hibernate DDL. Apply the actual admission and one-active-job migrations.
        new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V21__add_active_job_constraint.sql"),
                new ClassPathResource("db/migration/V204__create_quiz_generation_start_windows.sql"))
                .execute(dataSource);
    }

    @AfterAll static void dropAdmissionSchema(@Autowired JdbcTemplate jdbc) {
        jdbc.execute("DROP TABLE IF EXISTS quiz_generation_start_windows");
    }

    @BeforeEach void prepareSourceAndBalance() {
        listener.jobId = null;
        listener.reservationId = null;
        listener.fail = false;
        key = "acceptance:" + UUID.randomUUID();
        transactions.executeWithoutResult(tx -> {
            source = createSourceWithBalance();
            owner = source.getUploadedBy();
        });
        request = requestFor(source);
    }

    private Document createSourceWithBalance() {
        User author = new User(); author.setUsername("accept-" + UUID.randomUUID());
        author.setEmail(author.getUsername() + "@example.test"); author.setHashedPassword("synthetic");
        users.saveAndFlush(author);
        Balance balance = new Balance(); balance.setUserId(author.getId()); balance.setAvailableTokens(1000);
        balances.saveAndFlush(balance);
        Document document = new Document(); document.setUploadedBy(author); document.setOriginalFilename("synthetic.txt");
        document.setContentType("text/plain"); document.setFilePath("/synthetic/never-read"); document.setFileSize(1000L);
        document.setStatus(Document.DocumentStatus.PROCESSED); document.setContentRevision(7L); document.setTotalChunks(1);
        documents.saveAndFlush(document);
        DocumentChunk chunk = new DocumentChunk(); chunk.setDocument(document); chunk.setChunkIndex(0);
        chunk.setTitle("Synthetic source"); chunk.setContent("a".repeat(1000));
        chunk.setStartPage(1); chunk.setEndPage(1); chunk.setWordCount(1); chunk.setCharacterCount(1000);
        chunk.setCreatedAt(LocalDateTime.now()); entityManager.persist(chunk);
        return document;
    }

    private GenerateQuizFromDocumentRequest requestFor(Document document) {
        return new GenerateQuizFromDocumentRequest(document.getId(), null, null, null, null, null, null,
                Map.of(QuestionType.TRUE_FALSE, 1), Difficulty.EASY, null, null, null, "en");
    }

    @AfterEach void cleanup() {
        cleanup(owner, source);
    }

    private void cleanup(User author, Document document) {
        transactions.executeWithoutResult(tx -> {
            entityManager.createQuery("delete from QuizGenerationOperation o where o.userId = :owner")
                    .setParameter("owner", author.getId()).executeUpdate();
            ledger.findByUserId(author.getId()).forEach(ledger::delete);
            jobs.findByUser_UsernameOrderByStartedAtDesc(author.getUsername()).forEach(job -> {
                works.deleteById(job.getId());
                jobs.delete(job);
            });
            entityManager.createQuery("delete from Reservation r where r.userId = :owner")
                    .setParameter("owner", author.getId()).executeUpdate();
            balances.deleteById(author.getId());
            entityManager.createQuery("delete from DocumentChunk c where c.document.id = :source")
                    .setParameter("source", document.getId()).executeUpdate();
            documents.deleteById(document.getId());
            users.deleteById(author.getId());
        });
    }

    @Test void estimatingAnUnaffordableRecordingLeavesFundsAndGenerationUntouched() {
        transactions.executeWithoutResult(tx -> balances.findByUserId(owner.getId()).orElseThrow()
                .setAvailableTokens(100));
        inNewTransaction(() -> assertBalance(100, 0));
        var uploaded = clock.instant().minusSeconds(900);
        var selected = new TranscriptionQuote.Source(owner.getId(), UUID.randomUUID(), UUID.randomUUID(),
                1, new AudioDuration(87_360_000, 48_000), uploaded, uploaded.plus(Duration.ofDays(1)));
        when(recordingAuthority.forQuote(selected.recordingId())).thenReturn(
                Optional.of(new TranscriptionQuoteAuthority.State(owner.getId(), selected, null, null)));

        var offer = estimates.estimateTranscription(selected.recordingId());

        assertThat(offer.amount()).isEqualTo(304);
        assertThat(offer.source()).isEqualTo(selected);
        verify(recordingAuthority).forQuote(selected.recordingId());
        verifyNoMoreInteractions(recordingAuthority);
        inNewTransaction(() -> {
            assertBalance(100, 0);
            assertThat(ledger.findByUserId(owner.getId())).isEmpty();
            assertThat(entityManager.createQuery("select count(r) from Reservation r where r.userId = :owner", Long.class)
                    .setParameter("owner", owner.getId()).getSingleResult()).isZero();
            assertThat(entityManager.createQuery("select count(j) from QuizGenerationJob j where j.user.id = :owner", Long.class)
                    .setParameter("owner", owner.getId()).getSingleResult()).isZero();
        });
        verifyGenerationWasNotExecuted();
    }

    @Test void extractedLinkTextUsesTheSameGenerationOperationAndReservationOnRetry() {
        // The fixture contains the selected 1,000 characters already in a processed document.
        // URL fetching is upstream. A LINK estimate does not create a separate paid operation.
        var estimate = estimates.estimateTextGeneration(EstimationService.TextSource.LINK, 1_000,
                request.questionsPerType().keySet());
        assertThat(estimate.billingTokens()).isEqualTo(4L);
        var first = facade.startQuizGeneration(owner.getUsername(), request, key);
        var retry = facade.startQuizGeneration(owner.getUsername(), request, key);
        assertThat(retry.jobId()).isEqualTo(first.jobId());
        inNewTransaction(() -> {
            var operation = operations.findByUserIdAndOperationTypeAndIdempotencyKey(
                    owner.getId(), GenerationOperationType.DOCUMENT, key).orElseThrow();
            var job = jobs.findById(first.jobId()).orElseThrow();
            assertThat(operation.getJobId()).isEqualTo(first.jobId());
            assertThat(job.getBillingReservationId()).isEqualTo(operation.getReservationId());
            assertThat(reservations.findById(operation.getReservationId()).orElseThrow().getEstimatedTokens())
                    .isEqualTo(estimate.billingTokens());
            assertThat(ledger.findByUserId(owner.getId())).singleElement().satisfies(entry -> {
                assertThat(entry.getSource()).isEqualTo(TokenTransactionSource.QUIZ_GENERATION);
                assertThat(entry.getType()).isEqualTo(TokenTransactionType.RESERVE);
                assertThat(entry.getIdempotencyKey()).isEqualTo("quiz-generation:reserve:" + operation.getId());
            });
            assertBalance(996, 4);
        });
        verifyGenerationWasNotExecuted();
    }

    @Test void emptySelectionFailsInTheWorkerAndReleasesTheOriginalReservationExactlyOnce() {
        var selection = new GenerateQuizFromDocumentRequest(source.getId(), QuizScope.SPECIFIC_CHUNKS, List.of(5),
                null, null, null, null, request.questionsPerType(), request.difficulty(), 1, null, null, "en");
        assertThat(documents.findByIdWithChunks(source.getId()).orElseThrow().getChunks())
                .extracting(DocumentChunk::getChunkIndex).containsExactly(0);

        var accepted = facade.startQuizGeneration(owner.getUsername(), selection, key);
        UUID jobId = accepted.jobId();
        assertThat(accepted.status()).isEqualTo(GenerationStatus.PROCESSING);
        inNewTransaction(() -> {
            var job = jobs.findById(jobId).orElseThrow();
            assertThat(job.getStatus()).isEqualTo(GenerationStatus.PENDING);
            assertThat(job.getTotalChunks()).isOne();
            assertThat(works.findById(jobId).orElseThrow().getState()).isEqualTo(QuizGenerationWork.State.READY);
            var reservation = reservations.findById(job.getBillingReservationId()).orElseThrow();
            assertThat(reservation.getState()).isEqualTo(ReservationState.ACTIVE);
            assertThat(reservation.getEstimatedTokens()).isEqualTo(3L);
            assertBalance(997, 3);
        });

        executor.execute(jobId);
        inNewTransaction(() -> {
            var failed = jobs.findById(jobId).orElseThrow();
            assertThat(failed.getStatus()).isEqualTo(GenerationStatus.FAILED);
            assertThat(failed.getErrorMessage()).isEqualTo(GenerationFailureMessages.EMPTY_SELECTION);
            assertThat(QuizGenerationStatus.fromEntity(failed, true).errorMessage())
                    .contains("No content matched your selection");
            assertThat(failed.getGeneratedQuizId()).isNull();
            assertThat(failed.getBillingState()).isEqualTo(BillingState.RELEASED);
            var reservation = reservations.findById(failed.getBillingReservationId()).orElseThrow();
            assertThat(reservation.getId()).isEqualTo(listener.reservationId);
            assertThat(reservation.getState()).isEqualTo(ReservationState.RELEASED);
            assertThat(reservation.getCommittedTokens()).isZero();
            assertBalance(1000, 0);
        });

        var replay = facade.startQuizGeneration(owner.getUsername(), selection, key);
        assertThat(replay.jobId()).isEqualTo(jobId);
        assertThat(replay.status()).isEqualTo(GenerationStatus.FAILED);
        executor.execute(jobId);
        inNewTransaction(() -> {
            var work = works.findById(jobId).orElseThrow();
            assertThat(work.getState()).isEqualTo(QuizGenerationWork.State.DONE);
            assertThat(work.getExecutions()).isOne();
            assertThat(ledger.findByUserId(owner.getId())).extracting(entry -> entry.getType())
                    .containsExactlyInAnyOrder(TokenTransactionType.RESERVE, TokenTransactionType.RELEASE);
            assertBalance(1000, 0);
        });
        verifyNoInteractions(chat, structured, scheduler, usage, assembly);
    }

    @Test void acceptedRequestCommitsJobWorkReservationAndOperationLinkTogether() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        var response = facade.startQuizGeneration(owner.getUsername(), request, key);
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        inNewTransaction(() -> {
            assertThat(acceptedStarts()).containsExactly(1);
            var job = jobs.findById(response.jobId()).orElseThrow();
            var work = works.findById(response.jobId()).orElseThrow();
            var reservation = reservations.findById(job.getBillingReservationId()).orElseThrow();
            var operation = operations.findByUserIdAndOperationTypeAndIdempotencyKey(
                    owner.getId(), GenerationOperationType.DOCUMENT, key).orElseThrow();
            assertThat(listener.jobId).isEqualTo(response.jobId());
            assertThat(job.getUser().getId()).isEqualTo(owner.getId());
            assertThat(job.getDocumentId()).isEqualTo(source.getId());
            assertThat(job.getStatus()).isEqualTo(GenerationStatus.PENDING);
            assertThat(job.getBillingState()).isEqualTo(BillingState.RESERVED);
            assertThat(job.getBillingEstimatedTokens()).isEqualTo(4L);
            assertThat(work.getState()).isEqualTo(QuizGenerationWork.State.READY);
            assertThat(work.getSourceRevision()).isEqualTo(7L);
            assertThat(work.getExecutions()).isZero();
            assertThat(reservation.getJobId()).isEqualTo(response.jobId());
            assertThat(reservation.getUserId()).isEqualTo(owner.getId());
            assertThat(reservation.getState()).isEqualTo(ReservationState.ACTIVE);
            assertThat(reservation.getEstimatedTokens()).isEqualTo(4L);
            assertThat(reservation.getCommittedTokens()).isZero();
            assertThat(operation.getState()).isEqualTo(GenerationOperationState.STARTED);
            assertThat(operation.getJobId()).isEqualTo(response.jobId());
            assertThat(operation.getReservationId()).isEqualTo(reservation.getId());
            assertBalance(996, 4);
            assertThat(ledger.findByUserId(owner.getId())).singleElement().satisfies(entry -> {
                assertThat(entry.getType()).isEqualTo(TokenTransactionType.RESERVE);
                // RESERVE moves balance into escrow; the ledger amount is charged only on COMMIT.
                assertThat(entry.getAmountTokens()).isZero();
                assertThat(entry.getRefId()).isEqualTo(reservation.getId().toString());
                assertThat(entry.getIdempotencyKey()).isEqualTo("quiz-generation:reserve:" + operation.getId());
                assertThat(entry.getBalanceAfterAvailable()).isEqualTo(996L);
                assertThat(entry.getBalanceAfterReserved()).isEqualTo(4L);
            });
        });
        verifyGenerationWasNotExecuted();
    }

    @Test void failureAfterEnrollmentRollsBackAcceptanceButRetainsAnUnlinkedIdempotencyOperation() {
        listener.fail = true;
        assertThatThrownBy(() -> facade.startQuizGeneration(owner.getUsername(), request, key))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("synthetic acceptance failure after work registration");
        assertThat(listener.jobId).isNotNull();
        assertThat(listener.reservationId).isNotNull();
        inNewTransaction(() -> {
            assertThat(acceptedStarts()).isEmpty();
            assertThat(jobs.existsById(listener.jobId)).isFalse();
            assertThat(works.existsById(listener.jobId)).isFalse();
            assertThat(reservations.existsById(listener.reservationId)).isFalse();
            assertThat(entityManager.createQuery("select count(j) from QuizGenerationJob j where j.user.id = :owner", Long.class)
                    .setParameter("owner", owner.getId()).getSingleResult()).isZero();
            assertThat(entityManager.createQuery("select count(r) from Reservation r where r.userId = :owner", Long.class)
                    .setParameter("owner", owner.getId()).getSingleResult()).isZero();
            assertThat(ledger.findByUserId(owner.getId())).isEmpty();
            assertBalance(1000, 0);
            var operation = operations.findByUserIdAndOperationTypeAndIdempotencyKey(
                    owner.getId(), GenerationOperationType.DOCUMENT, key).orElseThrow();
            assertThat(operation.getState()).isEqualTo(GenerationOperationState.READY_TO_START);
            assertThat(operation.getJobId()).isNull();
            assertThat(operation.getReservationId()).isNull();
            assertThat(operation.getEstimatedTimeSeconds()).isNull();
        });
        listener.fail = false;
        var retried = facade.startQuizGeneration(owner.getUsername(), request, key);
        inNewTransaction(() -> {
            assertThat(acceptedStarts()).containsExactly(1);
            assertThat(works.existsById(retried.jobId())).isTrue();
        });
        verifyGenerationWasNotExecuted();
    }

    @Test void threeAcceptedJobsShareOneWindowAndExactRetrySurvivesExhaustion() {
        Instant firstAt = Instant.parse("2026-12-20T12:00:00Z");
        var first = at(firstAt, () -> facade.startQuizGeneration(owner.getUsername(), request, key));
        facade.cancelGenerationJob(first.jobId(), owner.getUsername());
        var second = at(firstAt.plusSeconds(15),
                () -> facade.startQuizGeneration(owner.getUsername(), request, key + "-second"));
        facade.cancelGenerationJob(second.jobId(), owner.getUsername());
        var third = at(firstAt.plusSeconds(30),
                () -> facade.startQuizGeneration(owner.getUsername(), request, key + "-third"));
        facade.cancelGenerationJob(third.jobId(), owner.getUsername());

        assertThatThrownBy(() -> at(firstAt.plusSeconds(45),
                () -> facade.startQuizGeneration(owner.getUsername(), request, key + "-next")))
                .isInstanceOfSatisfying(RateLimitExceededException.class,
                        failure -> assertThat(failure.getRetryAfterSeconds()).isEqualTo(15));
        var replay = at(firstAt.plusSeconds(45), () -> facade.startQuizGeneration(owner.getUsername(), request, key));
        assertThat(replay.jobId()).isEqualTo(first.jobId());
        assertThat(replay.status()).isEqualTo(GenerationStatus.CANCELLED);
        inNewTransaction(() -> {
            assertThat(acceptedStarts()).containsExactly(3);
            assertThat(jobs.findByUser_UsernameOrderByStartedAtDesc(owner.getUsername())).hasSize(3);
            assertThat(ledger.findByUserId(owner.getId()).stream()
                    .filter(entry -> entry.getType() == TokenTransactionType.RESERVE)).hasSize(3);
        });

        assertThatThrownBy(() -> at(firstAt.plusSeconds(60).minusNanos(1_000),
                () -> facade.startQuizGeneration(owner.getUsername(), request, key + "-next")))
                .isInstanceOfSatisfying(RateLimitExceededException.class,
                        failure -> assertThat(failure.getRetryAfterSeconds()).isOne());
        var next = at(firstAt.plusSeconds(60),
                () -> facade.startQuizGeneration(owner.getUsername(), request, key + "-next"));
        inNewTransaction(() -> {
            assertThat(acceptedStarts()).containsExactly(1);
            assertThat(jobs.findById(next.jobId())).isPresent();
        });
        verifyGenerationWasNotExecuted();
    }

    @Test void replayChecksCurrentSourceOwnershipWithoutConsumingAllowance() {
        var first = facade.startQuizGeneration(owner.getUsername(), request, key);
        User other = new User();
        other.setUsername("other-" + UUID.randomUUID());
        other.setEmail(other.getUsername() + "@example.test");
        other.setHashedPassword("synthetic");
        transactions.executeWithoutResult(tx -> {
            users.saveAndFlush(other);
            documents.findById(source.getId()).orElseThrow().setUploadedBy(other);
        });
        try {
            assertThatThrownBy(() -> facade.startQuizGeneration(owner.getUsername(), request, key))
                    .isInstanceOf(UserNotAuthorizedException.class);
            inNewTransaction(() -> {
                assertThat(acceptedStarts()).containsExactly(1);
                assertThat(jobs.findById(first.jobId())).isPresent();
            });
        } finally {
            transactions.executeWithoutResult(tx -> {
                documents.findById(source.getId()).orElseThrow().setUploadedBy(owner);
                documents.flush();
                users.deleteById(other.getId());
            });
        }
        assertThat(facade.startQuizGeneration(owner.getUsername(), request, key).jobId()).isEqualTo(first.jobId());
    }

    @Test void aCompetingStartWaitsForTheLastAllowanceWhileAnotherAuthorCommits() throws Exception {
        Instant now = Instant.parse("2026-12-20T12:00:00Z");
        for (int index = 0; index < 2; index++) {
            String earlier = key + "-prior-" + index;
            var accepted = at(now, () -> facade.startQuizGeneration(owner.getUsername(), request, earlier));
            facade.cancelGenerationJob(accepted.jobId(), owner.getUsername());
        }
        Document peerSource = Objects.requireNonNull(transactions.execute(tx -> createSourceWithBalance()));
        User peer = peerSource.getUploadedBy();
        var ready = new CountDownLatch(1);
        var commit = new CountDownLatch(1);
        var firstDebit = new AtomicBoolean(true);
        doAnswer(invocation -> {
            if (!firstDebit.getAndSet(false)) {
                return invocation.callRealMethod();
            }
            invocation.callRealMethod();
            assertThat(acceptedStarts()).containsExactly(3);
            ready.countDown();
            // Hold the account lock before entering the existing shared FIFO sequence allocator.
            await(commit);
            return null;
        }).when(AopTestUtils.<MySqlQuizGenerationStartAllowance>getUltimateTargetObject(startAllowance))
                .debit(owner.getId(), GenerationOperationType.DOCUMENT);
        var workers = Executors.newFixedThreadPool(3);
        try {
            var first = workers.submit(() -> at(now.plusSeconds(10),
                    () -> facade.startQuizGeneration(owner.getUsername(), request, key)));
            assertThat(ready.await(20, TimeUnit.SECONDS)).isTrue();
            var different = workers.submit(() -> at(now.plusSeconds(10),
                    () -> facade.startQuizGeneration(owner.getUsername(), request, key + "-different")));
            awaitAllowanceLock(different);

            var independent = workers.submit(() -> at(now.plusSeconds(10),
                    () -> facade.startQuizGeneration(peer.getUsername(), requestFor(peerSource), key)));
            var peerJob = independent.get(15, TimeUnit.SECONDS);
            inNewTransaction(() -> {
                assertThat(jobs.findById(peerJob.jobId())).isPresent();
                assertThat(acceptedStarts()).containsExactly(2);
            });
            commit.countDown();
            var accepted = first.get(15, TimeUnit.SECONDS);
            assertThatThrownBy(() -> different.get(15, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(RateLimitExceededException.class);
            assertThat(at(now.plusSeconds(10), () -> facade.startQuizGeneration(owner.getUsername(), request, key)).jobId())
                    .isEqualTo(accepted.jobId());
            inNewTransaction(() -> {
                assertThat(acceptedStarts()).containsExactly(3);
                assertThat(jobs.findByUser_UsernameOrderByStartedAtDesc(owner.getUsername())).hasSize(3);
                assertThat(ledger.findByUserId(owner.getId()).stream()
                        .filter(entry -> entry.getType() == TokenTransactionType.RESERVE)).hasSize(3);
            });
        } finally {
            commit.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(25, TimeUnit.SECONDS)).isTrue();
            cleanup(peer, peerSource);
        }
        verifyGenerationWasNotExecuted();
    }

    @Test void allowanceUnavailableFailsClosedAndLeavesAuthorizedReplayAvailable() {
        var first = facade.startQuizGeneration(owner.getUsername(), request, key);
        facade.cancelGenerationJob(first.jobId(), owner.getUsername());
        jdbc.execute("RENAME TABLE quiz_generation_start_windows TO unavailable_start_windows");
        try {
            assertThatThrownBy(() -> facade.startQuizGeneration(owner.getUsername(), request, key + "-next"))
                    .isInstanceOf(uk.gegc.quizmaker.features.quiz.domain.exception.GenerationStartAllowanceUnavailableException.class)
                    .hasNoCause();
            assertThat(facade.startQuizGeneration(owner.getUsername(), request, key).jobId()).isEqualTo(first.jobId());
            inNewTransaction(() -> {
                assertThat(jobs.findByUser_UsernameOrderByStartedAtDesc(owner.getUsername())).hasSize(1);
                assertBalance(1000, 0);
            });
        } finally {
            jdbc.execute("RENAME TABLE unavailable_start_windows TO quiz_generation_start_windows");
        }
        assertThat(acceptedStarts()).containsExactly(1);
        assertThat(facade.startQuizGeneration(owner.getUsername(), request, key + "-next").jobId()).isNotEqualTo(first.jobId());
        verifyGenerationWasNotExecuted();
    }

    @Test void anActiveJobOrInsufficientBalanceDoesNotSpendAnotherStart() {
        var first = facade.startQuizGeneration(owner.getUsername(), request, key);
        assertThatThrownBy(() -> facade.startQuizGeneration(owner.getUsername(), request, key + "-next"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
                .hasMessageContaining("idx_quiz_generation_jobs_one_active_per_user");
        inNewTransaction(() -> {
            assertThat(acceptedStarts()).containsExactly(1);
            assertThat(jobs.findByUser_UsernameOrderByStartedAtDesc(owner.getUsername()))
                    .extracting(QuizGenerationJob::getId).containsExactly(first.jobId());
            assertBalance(996, 4);
        });
        facade.cancelGenerationJob(first.jobId(), owner.getUsername());
        transactions.executeWithoutResult(tx -> balances.findByUserId(owner.getId()).orElseThrow().setAvailableTokens(0));
        assertThatThrownBy(() -> facade.startQuizGeneration(owner.getUsername(), request, key + "-next"))
                .isInstanceOf(uk.gegc.quizmaker.features.billing.domain.exception.InsufficientTokensException.class);
        inNewTransaction(() -> {
            assertThat(acceptedStarts()).containsExactly(1);
            assertThat(jobs.findByUser_UsernameOrderByStartedAtDesc(owner.getUsername())).hasSize(1);
            assertBalance(0, 0);
        });
        transactions.executeWithoutResult(tx -> balances.findByUserId(owner.getId()).orElseThrow().setAvailableTokens(1000));
        assertThat(facade.startQuizGeneration(owner.getUsername(), request, key + "-next").jobId()).isNotEqualTo(first.jobId());
        assertThat(acceptedStarts()).containsExactly(2);
        verifyGenerationWasNotExecuted();
    }

    private void awaitAllowanceLock(Future<?> contender) throws Exception {
        var admin = new JdbcTemplate(new DriverManagerDataSource("jdbc:mysql://127.0.0.1:"
                + System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306") + "/performance_schema",
                System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root"),
                System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root")));
        long until = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < until) {
            Integer waits = admin.queryForObject("""
                    SELECT COUNT(*) FROM data_lock_waits w JOIN data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    WHERE l.OBJECT_SCHEMA='quizmaker_test_mysql' AND l.OBJECT_NAME='quiz_generation_start_windows'
                    """, Integer.class);
            if (waits != null && waits > 0) return;
            assertThat(contender.isDone()).as("The competing start must reach the account lock").isFalse();
            Thread.sleep(25);
        }
        fail("The competing start did not reach the account lock");
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(50, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted before the acceptance commit", interrupted);
        }
    }

    private <T> T at(Instant instant, Supplier<T> action) {
        return Objects.requireNonNull(transactions.execute(tx -> {
            var epochSeconds = java.math.BigDecimal.valueOf(instant.getEpochSecond())
                    .add(java.math.BigDecimal.valueOf(instant.getNano(), 9));
            jdbc.execute("SET timestamp = " + epochSeconds.toPlainString());
            try {
                return action.get();
            } finally {
                jdbc.execute("SET timestamp = DEFAULT");
            }
        }));
    }

    private List<Integer> acceptedStarts() {
        return jdbc.queryForList("SELECT accepted_count FROM quiz_generation_start_windows WHERE user_id=UUID_TO_BIN(?)",
                Integer.class, owner.getId().toString());
    }

    private void inNewTransaction(Runnable assertions) {
        var read = new TransactionTemplate(transactions.getTransactionManager());
        read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        read.executeWithoutResult(tx -> assertions.run());
    }

    private void assertBalance(long available, long reserved) {
        var balance = balances.findByUserId(owner.getId()).orElseThrow();
        assertThat(balance.getAvailableTokens()).isEqualTo(available);
        assertThat(balance.getReservedTokens()).isEqualTo(reserved);
    }

    private void verifyGenerationWasNotExecuted() {
        verify(ai, never()).generateQuizFromDocumentAsync(any(UUID.class), any());
        verify(ai, never()).generateQuizFromDocumentAsync(any(QuizGenerationJob.class), any());
        verifyNoInteractions(assembly, staging, parser, chunking, deletion);
    }
}
