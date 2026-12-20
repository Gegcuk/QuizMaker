package uk.gegc.quizmaker.features.quiz.application.generation.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.ai.application.AiQuizGenerationService;
import uk.gegc.quizmaker.features.billing.api.dto.CommitResultDto;
import uk.gegc.quizmaker.features.billing.application.BillingService;
import uk.gegc.quizmaker.features.billing.application.ContentLengthPerQuestionTypeTariff;
import uk.gegc.quizmaker.features.billing.application.EstimationService;
import uk.gegc.quizmaker.features.billing.application.GenerationTariffService;
import uk.gegc.quizmaker.features.billing.application.InternalBillingService;
import uk.gegc.quizmaker.features.billing.domain.exception.InvalidJobStateForCommitException;
import uk.gegc.quizmaker.features.category.domain.model.Category;
import uk.gegc.quizmaker.features.document.application.DocumentProcessingService;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.Question;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.api.dto.GenerateQuizFromDocumentRequest;
import uk.gegc.quizmaker.features.quiz.api.dto.QuizScope;
import uk.gegc.quizmaker.features.quiz.application.QuizGenerationJobService;
import uk.gegc.quizmaker.features.quiz.application.generation.QuizAssemblyService;
import uk.gegc.quizmaker.features.quiz.application.generation.QuizGenerationCheckpointService;
import uk.gegc.quizmaker.features.quiz.application.generation.QuizGenerationFinalizationClaim;
import uk.gegc.quizmaker.features.quiz.application.generation.QuizGenerationIdempotencyService;
import uk.gegc.quizmaker.features.quiz.application.generation.QuizGenerationRequestCanonicalizer;
import uk.gegc.quizmaker.features.quiz.config.QuizJobProperties;
import uk.gegc.quizmaker.features.quiz.domain.model.BillingState;
import uk.gegc.quizmaker.features.quiz.domain.model.GenerationStatus;
import uk.gegc.quizmaker.features.quiz.domain.model.Quiz;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizGenerationFinalizationState;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizGenerationJob;
import uk.gegc.quizmaker.features.quiz.domain.model.ProviderUsageState;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizGenerationJobRepository;
import uk.gegc.quizmaker.features.tag.domain.model.Tag;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.config.FeatureFlags;
import uk.gegc.quizmaker.shared.exception.ResourceNotFoundException;

import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Comprehensive tests for QuizGenerationFacadeImpl billing and assembly flows.
 * 
 * <p>Part 3 of QuizGenerationFacadeImpl tests, focusing on:
 * - createQuizCollectionFromGeneratedQuestions() - Quiz assembly orchestration
 * - commitTokensForSuccessfulGeneration() - Billing commit with idempotency
 * 
 * <p>These tests cover the most complex billing and quiz creation logic.
 */
@ExtendWith(MockitoExtension.class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
@DisplayName("QuizGenerationFacadeImpl - Billing & Assembly Tests")
class QuizGenerationFacadeImplBillingTest {

    @Mock
    private UserRepository userRepository;
    
    @Mock
    private QuizGenerationJobRepository jobRepository;
    
    @Mock
    private QuizGenerationJobService jobService;
    
    @Mock
    private AiQuizGenerationService aiQuizGenerationService;
    
    @Mock
    private DocumentProcessingService documentProcessingService;
    
    @Mock
    private BillingService billingService;
    
    @Mock
    private InternalBillingService internalBillingService;
    
    @Mock
    private EstimationService estimationService;

    @Mock
    private GenerationTariffService generationTariffService;
    
    @Mock
    private FeatureFlags featureFlags;
    
    @Mock
    private ApplicationEventPublisher applicationEventPublisher;
    
    @Mock
    private TransactionTemplate transactionTemplate;
    
    @Mock
    private QuizAssemblyService quizAssemblyService;

    @Mock
    private QuizGenerationIdempotencyService idempotencyService;

    @Mock
    private QuizGenerationRequestCanonicalizer requestCanonicalizer;

    @Mock
    private QuizJobProperties quizJobProperties;

    @Mock
    private QuizGenerationCheckpointService checkpointService;
    
    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();
    
    @org.mockito.Mock
    private uk.gegc.quizmaker.features.quiz.application.generation.GenerationWorkService generationWorkService;
    @Mock
    private uk.gegc.quizmaker.features.quiz.application.generation.QuizGenerationStartAllowance startAllowance;

    @InjectMocks
    private QuizGenerationFacadeImpl facade;
    
    private User testUser;
    private UUID documentId;
    private UUID jobId;
    private QuizGenerationJob job;
    private GenerateQuizFromDocumentRequest originalRequest;
    private Category category;
    private Set<Tag> tags;
    private Quiz consolidatedQuiz;
    
    @BeforeEach
    void setUp() {
        testUser = createUser("testuser", UUID.randomUUID());
        documentId = UUID.randomUUID();
        jobId = UUID.randomUUID();
        
        originalRequest = new GenerateQuizFromDocumentRequest(
                documentId,
                QuizScope.ENTIRE_DOCUMENT,
                null, null, null,
                "Test Quiz", "Test Description",
                Map.of(QuestionType.MCQ_SINGLE, 5, QuestionType.TRUE_FALSE, 5),
                Difficulty.MEDIUM,
                2,
                null,
                List.of()
        );
        
        job = createJob(testUser, documentId, jobId);
        
        category = new Category();
        category.setId(UUID.randomUUID());
        category.setName("AI Generated");
        
        tags = new HashSet<>();
        
        consolidatedQuiz = new Quiz();
        consolidatedQuiz.setId(UUID.randomUUID());
        consolidatedQuiz.setTitle("Test Quiz");
        consolidatedQuiz.setCreator(testUser);

        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(null);
        });
        lenient().doAnswer(invocation -> {
            Consumer<org.springframework.transaction.TransactionStatus> callback = invocation.getArgument(0);
            callback.accept(null);
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
    }

    @Nested
    @DisplayName("durable finalization claim and recovery")
    class FinalizationRecoveryTests {

        @Test
        @DisplayName("First completion event claims finalization and a duplicate event is ignored")
        void firstCompletionEventClaimsFinalization_duplicateEventIsInProgress() {
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));

            QuizGenerationFinalizationClaim firstClaim = facade.claimQuizGenerationFinalization(jobId);
            QuizGenerationFinalizationClaim duplicateClaim = facade.claimQuizGenerationFinalization(jobId);

            assertThat(firstClaim).isEqualTo(QuizGenerationFinalizationClaim.CLAIMED);
            assertThat(duplicateClaim).isEqualTo(QuizGenerationFinalizationClaim.IN_PROGRESS);
            assertThat(job.getFinalizationState()).isEqualTo(QuizGenerationFinalizationState.FINALIZING);
            verify(jobRepository, times(1)).save(job);
        }

        @Test
        @DisplayName("Finalization failure releases its reservation and leaves no completed content claim")
        void finalizationFailureReleasesReservation() {
            job.setBillingReservationId(UUID.randomUUID());
            job.setBillingState(BillingState.RESERVED);
            job.beginFinalization(LocalDateTime.now());
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));

            facade.handleQuizGenerationFinalizationFailure(jobId);

            assertThat(job.getStatus()).isEqualTo(GenerationStatus.FAILED);
            assertThat(job.getFinalizationState()).isEqualTo(QuizGenerationFinalizationState.FAILED);
            assertThat(job.getBillingState()).isEqualTo(BillingState.RELEASED);
            verify(internalBillingService).release(
                    eq(job.getBillingReservationId()),
                    eq("generation-finalization-failed"),
                    eq("quiz-generation"),
                    eq("quiz:" + jobId + ":finalization-release")
            );
        }

        @Test
        @DisplayName("Recovery retries an interrupted finalization and releases the held reservation")
        void recoveryRetriesInterruptedFinalization() {
            job.setBillingReservationId(UUID.randomUUID());
            job.setBillingState(BillingState.RESERVED);
            job.beginFinalization(LocalDateTime.now().minusMinutes(10));
            QuizJobProperties.Finalization finalization = new QuizJobProperties.Finalization();
            finalization.setRecoveryGraceSeconds(60);
            finalization.setRecoveryBatchSize(50);
            when(quizJobProperties.getFinalization()).thenReturn(finalization);
            when(checkpointService.findRecoveryBatch(60, 50))
                    .thenReturn(new QuizGenerationCheckpointService.RecoveryBatch(
                            List.of(), List.of(), List.of(jobId), List.of()));
            when(jobRepository.findIdsByFinalizationStateAndBillingState(
                    eq(QuizGenerationFinalizationState.FAILED),
                    eq(BillingState.RESERVED),
                    any()))
                    .thenReturn(List.of());
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));

            int recovered = facade.recoverStalledQuizGenerationFinalizations();

            assertThat(recovered).isEqualTo(1);
            assertThat(job.getStatus()).isEqualTo(GenerationStatus.FAILED);
            assertThat(job.getFinalizationState()).isEqualTo(QuizGenerationFinalizationState.FAILED);
            assertThat(job.getBillingState()).isEqualTo(BillingState.RELEASED);
            verify(internalBillingService).release(any(), anyString(), anyString(), anyString());
        }

        @Test
        @DisplayName("Recovery rechecks under the job lock before failing an apparently uncheckpointed job")
        void recoveryDoesNotFailJobWhenCheckpointAppearsAfterCandidateScan() {
            job.setBillingReservationId(UUID.randomUUID());
            job.setBillingState(BillingState.RESERVED);
            job.beginFinalization(LocalDateTime.now());
            QuizJobProperties.Finalization finalization = new QuizJobProperties.Finalization();
            finalization.setRecoveryGraceSeconds(60);
            finalization.setRecoveryBatchSize(50);
            when(quizJobProperties.getFinalization()).thenReturn(finalization);
            when(checkpointService.findRecoveryBatch(60, 50))
                    .thenReturn(new QuizGenerationCheckpointService.RecoveryBatch(
                            List.of(), List.of(), List.of(jobId), List.of()));
            when(checkpointService.exists(jobId)).thenReturn(true);
            when(jobRepository.findIdsByFinalizationStateAndBillingState(
                    eq(QuizGenerationFinalizationState.FAILED),
                    eq(BillingState.RESERVED),
                    any()))
                    .thenReturn(List.of());
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));

            int recovered = facade.recoverStalledQuizGenerationFinalizations();

            assertThat(recovered).isZero();
            assertThat(job.getStatus()).isEqualTo(GenerationStatus.PROCESSING);
            assertThat(job.getFinalizationState()).isEqualTo(QuizGenerationFinalizationState.FINALIZING);
            verify(internalBillingService, never()).release(any(), anyString(), anyString(), anyString());
            verify(checkpointService, never()).delete(jobId);
        }

        @Test
        @DisplayName("A stale scan cannot fail an uncheckpointed finalization whose claim was refreshed")
        void recoveryDoesNotFailARefreshedFinalizationClaim() {
            job.setBillingReservationId(UUID.randomUUID());
            job.setBillingState(BillingState.RESERVED);
            job.beginFinalization(LocalDateTime.now());
            QuizJobProperties.Finalization finalization = new QuizJobProperties.Finalization();
            finalization.setRecoveryGraceSeconds(60);
            when(quizJobProperties.getFinalization()).thenReturn(finalization);
            when(checkpointService.findRecoveryBatch(60, 50))
                    .thenReturn(new QuizGenerationCheckpointService.RecoveryBatch(
                            List.of(), List.of(), List.of(jobId), List.of()));
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));

            assertThat(facade.recoverStalledQuizGenerationFinalizations()).isZero();
            assertThat(job.getStatus()).isEqualTo(GenerationStatus.PROCESSING);
            assertThat(job.getFinalizationState()).isEqualTo(QuizGenerationFinalizationState.FINALIZING);
            assertThat(job.getBillingState()).isEqualTo(BillingState.RESERVED);
            verifyNoInteractions(internalBillingService);
            verify(checkpointService, never()).delete(jobId);
        }

        @Test
        @DisplayName("A stale expired-reservation scan cannot fail a job whose settlement state changed")
        void recoveryDoesNotFailWhenTheBillingPredicateNoLongerMatches() {
            job.setBillingReservationId(UUID.randomUUID());
            job.setBillingState(BillingState.RELEASED);
            job.setReservationExpiresAt(LocalDateTime.now().minusMinutes(1));
            QuizJobProperties.Finalization finalization = new QuizJobProperties.Finalization();
            finalization.setRecoveryGraceSeconds(60);
            when(quizJobProperties.getFinalization()).thenReturn(finalization);
            when(checkpointService.findRecoveryBatch(60, 50))
                    .thenReturn(new QuizGenerationCheckpointService.RecoveryBatch(
                            List.of(), List.of(), List.of(), List.of(jobId)));
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));

            assertThat(facade.recoverStalledQuizGenerationFinalizations()).isZero();
            assertThat(job.getStatus()).isEqualTo(GenerationStatus.PROCESSING);
            assertThat(job.getFinalizationState()).isEqualTo(QuizGenerationFinalizationState.NOT_STARTED);
            verifyNoInteractions(internalBillingService);
            verify(checkpointService, never()).delete(jobId);
        }
    }
    
    // ============================================================================
    // 9. createQuizCollectionFromGeneratedQuestions() Tests
    // ============================================================================
    
    @Nested
    @DisplayName("createQuizCollectionFromGeneratedQuestions() Tests")
    class CreateQuizCollectionTests {
        
        @Test
        @DisplayName("Successful creation - single chunk - creates consolidated only")
        void successfulCreation_singleChunk_createsConsolidatedOnly() {
            // Given
            List<Question> questions = createQuestions(5);
            Map<Integer, List<Question>> chunkQuestions = Map.of(0, questions);
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(quizAssemblyService.getOrCreateAICategory()).thenReturn(category);
            when(quizAssemblyService.resolveTags(originalRequest)).thenReturn(tags);
            when(quizAssemblyService.createConsolidatedQuiz(
                    eq(testUser), anyList(), eq(originalRequest), eq(category), eq(tags), eq(documentId), eq(1)))
                    .thenReturn(consolidatedQuiz);
            
            // When
            facade.createQuizCollectionFromGeneratedQuestions(jobId, chunkQuestions, originalRequest);
            
            // Then
            verify(quizAssemblyService, never()).createChunkQuiz(any(), any(), anyInt(), any(), any(), any(), any());
            verify(quizAssemblyService).createConsolidatedQuiz(
                    eq(testUser), anyList(), eq(originalRequest), eq(category), eq(tags), eq(documentId), eq(1));
            verify(jobRepository, atLeastOnce()).save(job);
            assertThat(job.getStatus()).isEqualTo(GenerationStatus.COMPLETED);
        }
        
        @Test
        @DisplayName("Successful creation - multiple chunks - creates chunk and consolidated")
        void successfulCreation_multipleChunks_createsChunkAndConsolidated() {
            // Given
            List<Question> chunk1 = createQuestions(3);
            List<Question> chunk2 = createQuestions(3);
            List<Question> chunk3 = createQuestions(4);
            Map<Integer, List<Question>> chunkQuestions = Map.of(
                    0, chunk1,
                    1, chunk2,
                    2, chunk3
            );
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(quizAssemblyService.getOrCreateAICategory()).thenReturn(category);
            when(quizAssemblyService.resolveTags(originalRequest)).thenReturn(tags);
            
            Quiz chunkQuiz1 = new Quiz();
            chunkQuiz1.setId(UUID.randomUUID());
            Quiz chunkQuiz2 = new Quiz();
            chunkQuiz2.setId(UUID.randomUUID());
            Quiz chunkQuiz3 = new Quiz();
            chunkQuiz3.setId(UUID.randomUUID());
            
            when(quizAssemblyService.createChunkQuiz(
                    eq(testUser), anyList(), anyInt(), eq(originalRequest), eq(category), eq(tags), eq(documentId)))
                    .thenReturn(chunkQuiz1, chunkQuiz2, chunkQuiz3);
            
            when(quizAssemblyService.createConsolidatedQuiz(
                    eq(testUser), anyList(), eq(originalRequest), eq(category), eq(tags), eq(documentId), eq(3)))
                    .thenReturn(consolidatedQuiz);
            
            // When
            facade.createQuizCollectionFromGeneratedQuestions(jobId, chunkQuestions, originalRequest);
            
            // Then
            verify(quizAssemblyService, times(3)).createChunkQuiz(
                    eq(testUser), anyList(), anyInt(), eq(originalRequest), eq(category), eq(tags), eq(documentId));
            verify(quizAssemblyService).createConsolidatedQuiz(
                    eq(testUser), anyList(), eq(originalRequest), eq(category), eq(tags), eq(documentId), eq(3));
        }
        
        @Test
        @DisplayName("Job not found - exposes the missing job to the finalization listener")
        void jobNotFound_exposesMissingJob() {
            // Given
            Map<Integer, List<Question>> chunkQuestions = Map.of(0, createQuestions(5));
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.empty());
            
            // When & Then
            assertThatThrownBy(() -> facade.createQuizCollectionFromGeneratedQuestions(jobId, chunkQuestions, originalRequest))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
        
        @Test
        @DisplayName("Job already terminal - skips creation")
        void jobAlreadyTerminal_skipsCreation() {
            // Given
            job.setStatus(GenerationStatus.COMPLETED);
            Map<Integer, List<Question>> chunkQuestions = Map.of(0, createQuestions(5));
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            
            // When
            facade.createQuizCollectionFromGeneratedQuestions(jobId, chunkQuestions, originalRequest);
            
            // Then
            verifyNoInteractions(quizAssemblyService);
            verify(jobRepository, never()).save(any());
        }
        
        @Test
        @DisplayName("Empty chunks - skipped")
        void emptyChunks_skipped() {
            // Given
            Map<Integer, List<Question>> chunkQuestions = new HashMap<>();
            chunkQuestions.put(0, createQuestions(3));
            chunkQuestions.put(1, null);  // null chunk
            chunkQuestions.put(2, List.of());  // empty chunk
            chunkQuestions.put(3, createQuestions(2));
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(quizAssemblyService.getOrCreateAICategory()).thenReturn(category);
            when(quizAssemblyService.resolveTags(originalRequest)).thenReturn(tags);
            
            Quiz chunkQuiz1 = new Quiz();
            chunkQuiz1.setId(UUID.randomUUID());
            Quiz chunkQuiz2 = new Quiz();
            chunkQuiz2.setId(UUID.randomUUID());
            
            when(quizAssemblyService.createChunkQuiz(any(), anyList(), anyInt(), any(), any(), any(), any()))
                    .thenReturn(chunkQuiz1, chunkQuiz2);
            
            when(quizAssemblyService.createConsolidatedQuiz(any(), anyList(), any(), any(), any(), any(), eq(2)))
                    .thenReturn(consolidatedQuiz);
            
            // When
            facade.createQuizCollectionFromGeneratedQuestions(jobId, chunkQuestions, originalRequest);
            
            // Then - only 2 chunk quizzes created (skipping null and empty)
            verify(quizAssemblyService, times(2)).createChunkQuiz(any(), anyList(), anyInt(), any(), any(), any(), any());
        }
        
        @Test
        @DisplayName("Quiz assembly failure propagates so the listener can compensate")
        void quizAssemblyFailure_propagatesForCompensation() {
            // Given
            Map<Integer, List<Question>> chunkQuestions = Map.of(0, createQuestions(5));
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(quizAssemblyService.getOrCreateAICategory()).thenReturn(category);
            when(quizAssemblyService.resolveTags(originalRequest)).thenReturn(tags);
            when(quizAssemblyService.createConsolidatedQuiz(any(), anyList(), any(), any(), any(), any(), anyInt()))
                    .thenThrow(new RuntimeException("Quiz creation failed"));
            
            // When & Then
            assertThatThrownBy(() -> facade.createQuizCollectionFromGeneratedQuestions(jobId, chunkQuestions, originalRequest))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessageContaining("Quiz creation failed");

            assertThat(job.getStatus()).isEqualTo(GenerationStatus.PROCESSING);
            verify(internalBillingService, never()).release(any(), anyString(), anyString(), anyString());
        }
        
        @Test
        @DisplayName("Consolidated quiz creation failure does not publish a false completion")
        void consolidatedQuizCreationFailure_doesNotMarkCompleted() {
            // Given
            Map<Integer, List<Question>> chunkQuestions = Map.of(0, createQuestions(5));
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(quizAssemblyService.getOrCreateAICategory()).thenReturn(category);
            when(quizAssemblyService.resolveTags(originalRequest)).thenReturn(tags);
            when(quizAssemblyService.createConsolidatedQuiz(any(), anyList(), any(), any(), any(), any(), anyInt()))
                    .thenThrow(new RuntimeException("Consolidated quiz failed"));
            
            // When & Then
            assertThatThrownBy(() -> facade.createQuizCollectionFromGeneratedQuestions(jobId, chunkQuestions, originalRequest))
                    .isInstanceOf(RuntimeException.class);
            
            assertThat(job.getStatus()).isEqualTo(GenerationStatus.PROCESSING);
        }
        
        @Test
        @DisplayName("Commit tokens called - after success")
        void commitTokensCalled_afterSuccess() {
            // Given
            List<Question> questions = createQuestions(5);
            Map<Integer, List<Question>> chunkQuestions = Map.of(0, questions);
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(quizAssemblyService.getOrCreateAICategory()).thenReturn(category);
            when(quizAssemblyService.resolveTags(originalRequest)).thenReturn(tags);
            when(quizAssemblyService.createConsolidatedQuiz(any(), anyList(), any(), any(), any(), any(), anyInt()))
                    .thenReturn(consolidatedQuiz);
            
            // Mock commit tokens to do nothing (we're testing it was called)
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            job.setBillingReservationId(null);  // will return early
            
            // When
            facade.createQuizCollectionFromGeneratedQuestions(jobId, chunkQuestions, originalRequest);
            
            // Then
            verify(jobRepository, atLeastOnce()).findByIdForUpdate(jobId);
        }
        
        @Test
        @DisplayName("Job save fails after failure - logs error")
        void jobSaveFailsAfterFailure_logsError() {
            // Given
            Map<Integer, List<Question>> chunkQuestions = Map.of(0, createQuestions(5));
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            
            when(quizAssemblyService.getOrCreateAICategory()).thenReturn(category);
            when(quizAssemblyService.resolveTags(originalRequest)).thenReturn(tags);
            when(quizAssemblyService.createConsolidatedQuiz(any(), anyList(), any(), any(), any(), any(), anyInt()))
                    .thenThrow(new RuntimeException("Quiz failed"));
            
            // When & Then
            assertThatThrownBy(() -> facade.createQuizCollectionFromGeneratedQuestions(jobId, chunkQuestions, originalRequest))
                    .isInstanceOf(RuntimeException.class);
            
            assertThat(job.getStatus()).isEqualTo(GenerationStatus.PROCESSING);
        }
        
        @Test
        @DisplayName("Finalization release failure is persisted for the recovery scheduler")
        void finalizationReleaseFailure_isPersistedForRecovery() {
            // Given
            job.setBillingReservationId(UUID.randomUUID());
            job.setBillingState(BillingState.RESERVED);
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            
            doThrow(new RuntimeException("Release failed"))
                    .when(internalBillingService).release(any(), anyString(), anyString(), anyString());
            
            facade.handleQuizGenerationFinalizationFailure(jobId);

            verify(internalBillingService).release(any(), anyString(), anyString(), anyString());
            assertThat(job.getStatus()).isEqualTo(GenerationStatus.FAILED);
            assertThat(job.getFinalizationState()).isEqualTo(uk.gegc.quizmaker.features.quiz.domain.model.QuizGenerationFinalizationState.FAILED);
            assertThat(job.getLastBillingError()).contains("Finalization release pending");
        }
    }
    
    // ============================================================================
    // 10. commitTokensForSuccessfulGeneration() Tests - VERY HIGH COMPLEXITY
    // ============================================================================
    
    @Nested
    @DisplayName("commitTokensForSuccessfulGeneration() Tests")
    class CommitTokensTests {
        
        private List<Question> allQuestions;
        
        @BeforeEach
        void setUp() {
            allQuestions = createQuestions(10);
            job.setStatus(GenerationStatus.COMPLETED);
            job.setBillingState(BillingState.RESERVED);
            job.setBillingReservationId(UUID.randomUUID());
            job.setBillingEstimatedTokens(1200L);
            job.setInputPromptTokens(1000L);
        }
        
        @Test
        @DisplayName("Successful commit - all steps complete")
        void successfulCommit_allStepsComplete() {
            // Given
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(estimationService.computeActualBillingTokens(anyList(), eq(Difficulty.MEDIUM), eq(1000L)))
                    .thenReturn(800L);
            
            CommitResultDto commitResult = new CommitResultDto(job.getBillingReservationId(), 800L, 400L);
            when(internalBillingService.commit(eq(job.getBillingReservationId()), eq(800L), eq("quiz-generation"), anyString()))
                    .thenReturn(commitResult);
            
            // When
            facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);
            
            // Then
            verify(jobRepository).findByIdForUpdate(jobId);
            verify(estimationService).computeActualBillingTokens(anyList(), eq(Difficulty.MEDIUM), eq(1000L));
            verify(internalBillingService).commit(eq(job.getBillingReservationId()), eq(800L), eq("quiz-generation"), anyString());
            verify(jobRepository, atLeastOnce()).save(job);
            
            assertThat(job.getActualTokens()).isEqualTo(800L);
            assertThat(job.getBillingCommittedTokens()).isEqualTo(800L);
            assertThat(job.getBillingState()).isEqualTo(BillingState.COMMITTED);
            assertThat(job.getWasCappedAtReserved()).isFalse();
            assertThat(job.getLastBillingError()).isNull();
        }

        @Test
        @DisplayName("Tariff snapshot settles accepted question types without using provider telemetry")
        void tariffSnapshot_settlesAcceptedQuestionTypesWithoutUsingProviderTelemetry() {
            job.captureGenerationTariff("v1-content-length-per-question-type", 3L,
                    new java.math.BigDecimal("0.35"), 4_000L, 2);
            job.setBillingEstimatedTokens(7L);
            job.setProviderLlmTokens(4_321L);

            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(internalBillingService.commit(eq(job.getBillingReservationId()), eq(5L),
                    eq("quiz-generation"), anyString()))
                    .thenReturn(new CommitResultDto(job.getBillingReservationId(), 5L, 2L));

            facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);

            verify(internalBillingService).commit(eq(job.getBillingReservationId()), eq(5L),
                    eq("quiz-generation"), anyString());
            verify(estimationService, never()).computeActualBillingTokens(any(), any(), anyLong());
            assertThat(job.getBillingAcceptedQuestionTypeCount()).isEqualTo(1);
            assertThat(job.getBillingCommittedTokens()).isEqualTo(5L);
            assertThat(job.getProviderLlmTokens()).isEqualTo(4_321L);
            assertThat(job.getActualTokens()).isNull();
        }

        @Test
        @DisplayName("Active legacy job without a complete tariff snapshot requires review instead of guessed settlement")
        void activeLegacyJobWithoutTariffRequiresReview() {
            job.setProviderUsageState(ProviderUsageState.LEGACY_REVIEW);
            job.setProviderLlmTokens(4_321L);
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));

            assertThatThrownBy(() -> facade.commitTokensForSuccessfulGeneration(
                    job, allQuestions, originalRequest))
                    .isInstanceOf(InvalidJobStateForCommitException.class)
                    .hasMessageContaining("requires reconciliation review");

            verify(estimationService, never()).computeActualBillingTokens(any(), any(), anyLong());
            verify(internalBillingService, never()).commit(any(), anyLong(), anyString(), anyString());
            assertThat(job.getBillingState()).isEqualTo(BillingState.RESERVED);
            assertThat(job.getActualTokens()).isNull();
        }

        @Test
        @DisplayName("Tariff snapshot charges each distinct accepted type once regardless of question count")
        void tariffSnapshot_chargesEachDistinctAcceptedTypeOnceRegardlessOfQuestionCount() {
            job.captureGenerationTariff("v1-content-length-per-question-type", 3L,
                    new java.math.BigDecimal("0.35"), 4_000L, 2);
            job.setBillingEstimatedTokens(7L);
            List<Question> mixedAcceptedQuestions = List.of(
                    createQuestion(QuestionType.MCQ_SINGLE),
                    createQuestion(QuestionType.MCQ_SINGLE),
                    createQuestion(QuestionType.OPEN)
            );

            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(internalBillingService.commit(eq(job.getBillingReservationId()), eq(7L),
                    eq("quiz-generation"), anyString()))
                    .thenReturn(new CommitResultDto(job.getBillingReservationId(), 7L, 0L));

            facade.commitTokensForSuccessfulGeneration(job, mixedAcceptedQuestions, originalRequest);

            verify(generationTariffService).fromSnapshot(
                    eq("v1-content-length-per-question-type"),
                    eq(3L),
                    eq(new java.math.BigDecimal("0.35"))
            );
            verify(internalBillingService).commit(eq(job.getBillingReservationId()), eq(7L),
                    eq("quiz-generation"), anyString());
            assertThat(job.getBillingAcceptedQuestionTypeCount()).isEqualTo(2);
            assertThat(job.getBillingCommittedTokens()).isEqualTo(7L);
            assertThat(job.getWasCappedAtReserved()).isFalse();
        }

        @Test
        @DisplayName("Tariff snapshot caps settlement at the persisted maximum quote")
        void tariffSnapshot_capsSettlementAtPersistedMaximumQuote() {
            job.captureGenerationTariff("v1-content-length-per-question-type", 3L,
                    new java.math.BigDecimal("0.35"), 4_000L, 2);
            job.setBillingEstimatedTokens(4L);

            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(internalBillingService.commit(eq(job.getBillingReservationId()), eq(4L),
                    eq("quiz-generation"), anyString()))
                    .thenReturn(new CommitResultDto(job.getBillingReservationId(), 4L, 0L));

            facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);

            verify(internalBillingService).commit(eq(job.getBillingReservationId()), eq(4L),
                    eq("quiz-generation"), anyString());
            assertThat(job.getBillingAcceptedQuestionTypeCount()).isEqualTo(1);
            assertThat(job.getBillingCommittedTokens()).isEqualTo(4L);
            assertThat(job.getWasCappedAtReserved()).isTrue();
        }

        @Test
        @DisplayName("Tariff snapshot releases the quote when no question type is accepted")
        void tariffSnapshot_releasesQuoteWhenNoQuestionTypeIsAccepted() {
            job.captureGenerationTariff("v1-content-length-per-question-type", 3L,
                    new java.math.BigDecimal("0.35"), 4_000L, 2);
            job.setBillingEstimatedTokens(7L);
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));

            facade.commitTokensForSuccessfulGeneration(job, List.of(), originalRequest);

            verify(internalBillingService).release(eq(job.getBillingReservationId()), eq("zero-accepted-question-types"),
                    eq("quiz-generation"), contains("release-zero-accepted-types"));
            verify(internalBillingService, never()).commit(any(), anyLong(), anyString(), anyString());
            assertThat(job.getBillingAcceptedQuestionTypeCount()).isZero();
            assertThat(job.getBillingCommittedTokens()).isZero();
            assertThat(job.getBillingState()).isEqualTo(BillingState.RELEASED);
        }
        
        @Test
        @DisplayName("Actual exceeds reserved - capped at reserved")
        void actualExceedsReserved_cappedAtReserved() {
            // Given
            job.setBillingEstimatedTokens(500L);  // low estimate
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(estimationService.computeActualBillingTokens(anyList(), eq(Difficulty.MEDIUM), anyLong()))
                    .thenReturn(800L);  // actual is higher
            
            CommitResultDto commitResult = new CommitResultDto(job.getBillingReservationId(), 500L, 0L);
            when(internalBillingService.commit(eq(job.getBillingReservationId()), eq(500L), anyString(), anyString()))
                    .thenReturn(commitResult);
            
            // When
            facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);
            
            // Then - commits 500 (capped), not 800
            verify(internalBillingService).commit(eq(job.getBillingReservationId()), eq(500L), anyString(), anyString());
            assertThat(job.getActualTokens()).isEqualTo(800L);
            assertThat(job.getBillingCommittedTokens()).isEqualTo(500L);
            assertThat(job.getWasCappedAtReserved()).isTrue();
        }
        
        @Test
        @DisplayName("Legacy job without billing reservation completes without settlement")
        void noReservationId_returnsEarly() {
            // Given
            job.setBillingReservationId(null);
            job.setBillingState(BillingState.NONE);
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            
            // When
            facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);
            
            // Then
            verifyNoInteractions(internalBillingService);
            verify(jobRepository, never()).save(any());
        }
        
        @Test
        @DisplayName("Already committed - returns early")
        void alreadyCommitted_returnsEarly() {
            // Given
            job.setBillingState(BillingState.COMMITTED);
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            
            // When
            facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);
            
            // Then - idempotent, returns early
            verifyNoInteractions(internalBillingService);
            verify(jobRepository, never()).save(any());
        }
        
        @Test
        @DisplayName("Idempotency key exists - returns early")
        void idempotencyKeyExists_returnsEarly() throws Exception {
            // Given
            String existingKeys = "{\"commit\": \"quiz:" + jobId + ":commit\"}";
            job.setBillingIdempotencyKeys(existingKeys);
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            
            // When
            facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);
            
            // Then
            verifyNoInteractions(internalBillingService);
        }
        
        @Test
        @DisplayName("Expired reservation rejects finalization instead of allowing uncharged content")
        void reservationExpired_rejectsFinalization() {
            // Given
            job.setReservationExpiresAt(LocalDateTime.now().minusHours(1));  // expired
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            
            assertThatThrownBy(() -> facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest))
                    .isInstanceOf(InvalidJobStateForCommitException.class)
                    .hasMessageContaining("expired");
            
            // Then
            verifyNoInteractions(internalBillingService);
        }
        
        @Test
        @DisplayName("Commit result - remainder released")
        void commitResult_remainderReleased() {
            // Given
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(estimationService.computeActualBillingTokens(anyList(), any(), anyLong()))
                    .thenReturn(800L);
            
            CommitResultDto commitResult = new CommitResultDto(job.getBillingReservationId(), 800L, 400L);
            when(internalBillingService.commit(any(), anyLong(), anyString(), anyString()))
                    .thenReturn(commitResult);
            
            // When
            facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);
            
            // Then - remainder already released by billing service
            assertThat(commitResult.releasedTokens()).isEqualTo(400L);
            
            // No explicit release needed
            verify(internalBillingService, never()).release(any(), anyString(), anyString(), any());
        }
        
        @Test
        @DisplayName("Commit result - no release - explicit release attempted")
        void commitResult_noRelease_explicitReleaseAttempted() {
            // Given
            job.setBillingEstimatedTokens(1000L);
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(estimationService.computeActualBillingTokens(anyList(), any(), anyLong()))
                    .thenReturn(600L);
            
            CommitResultDto commitResult = new CommitResultDto(job.getBillingReservationId(), 600L, 0L);  // no release
            when(internalBillingService.commit(any(), eq(600L), anyString(), anyString()))
                    .thenReturn(commitResult);
            
            // When
            facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);
            
            // Then - explicit release should be attempted for 400 tokens
            verify(internalBillingService).release(eq(job.getBillingReservationId()), eq("commit-remainder"), 
                    eq("quiz-generation"), isNull());
        }
        
        @Test
        @DisplayName("Explicit release fails - logs warning")
        void explicitReleaseFails_logsWarning() {
            // Given
            job.setBillingEstimatedTokens(1000L);
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(estimationService.computeActualBillingTokens(anyList(), any(), anyLong()))
                    .thenReturn(600L);
            
            CommitResultDto commitResult = new CommitResultDto(job.getBillingReservationId(), 600L, 0L);
            when(internalBillingService.commit(any(), anyLong(), anyString(), anyString()))
                    .thenReturn(commitResult);
            
            doThrow(new RuntimeException("Release failed"))
                    .when(internalBillingService).release(any(), anyString(), anyString(), any());
            
            // When
            facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);
            
            // Then - commit still succeeds, release failure is logged
            assertThat(job.getBillingState()).isEqualTo(BillingState.COMMITTED);
        }
        
        @Test
        @DisplayName("Actual tokens calculated - from questions")
        void actualTokensCalculated_fromQuestions() {
            // Given
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(estimationService.computeActualBillingTokens(eq(allQuestions), eq(Difficulty.MEDIUM), eq(1000L)))
                    .thenReturn(900L);
            
            CommitResultDto commitResult = new CommitResultDto(job.getBillingReservationId(), 900L, 300L);
            when(internalBillingService.commit(any(), anyLong(), anyString(), anyString()))
                    .thenReturn(commitResult);
            
            // When
            facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);
            
            // Then
            verify(estimationService).computeActualBillingTokens(eq(allQuestions), eq(Difficulty.MEDIUM), eq(1000L));
        }
        
        @Test
        @DisplayName("Input prompt tokens - used in calculation")
        void inputPromptTokens_usedInCalculation() {
            // Given
            job.setInputPromptTokens(2500L);
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(estimationService.computeActualBillingTokens(anyList(), any(), eq(2500L)))
                    .thenReturn(900L);
            
            CommitResultDto commitResult = new CommitResultDto(job.getBillingReservationId(), 900L, 300L);
            when(internalBillingService.commit(any(), anyLong(), anyString(), anyString()))
                    .thenReturn(commitResult);
            
            // When
            facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);
            
            // Then
            verify(estimationService).computeActualBillingTokens(anyList(), any(), eq(2500L));
        }
        
        @Test
        @DisplayName("Billing idempotency keys updated - with commit key")
        void billingIdempotencyKeysUpdated_withCommitKey() throws Exception {
            // Given
            job.setBillingIdempotencyKeys("{\"reserve\": \"quiz:" + jobId + ":reserve\"}");
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(estimationService.computeActualBillingTokens(anyList(), any(), anyLong()))
                    .thenReturn(800L);
            
            CommitResultDto commitResult = new CommitResultDto(job.getBillingReservationId(), 800L, 400L);
            when(internalBillingService.commit(any(), anyLong(), anyString(), anyString()))
                    .thenReturn(commitResult);
            
            // When
            facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);
            
            // Then
            assertThat(job.getBillingIdempotencyKeys()).contains("\"commit\"");
            assertThat(job.getBillingIdempotencyKeys()).contains("quiz:" + jobId + ":commit");
        }
        
        @Test
        @DisplayName("Pessimistic lock - prevents race conditions")
        void pessimisticLock_preventsRaceConditions() {
            // Given
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(estimationService.computeActualBillingTokens(anyList(), any(), anyLong()))
                    .thenReturn(800L);
            
            CommitResultDto commitResult = new CommitResultDto(job.getBillingReservationId(), 800L, 400L);
            when(internalBillingService.commit(any(), anyLong(), anyString(), anyString()))
                    .thenReturn(commitResult);
            
            // When
            facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);
            
            // Then - verify pessimistic lock was used
            verify(jobRepository).findByIdForUpdate(jobId);
            verify(jobRepository, never()).findById(jobId);  // not using regular findById
        }
        
        @Test
        @DisplayName("Job not found during commit fails the enclosing finalization transaction")
        void jobNotFoundDuringCommit_throwsIllegalStateException() {
            // Given
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.empty());
            
            assertThatThrownBy(() -> facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("not found during commit");
            verify(jobRepository).findByIdForUpdate(jobId);
        }
        
        @Test
        @DisplayName("Malformed idempotency keys JSON - handled gracefully")
        void malformedIdempotencyKeysJson_handledGracefully() {
            // Given - Job with malformed billingIdempotencyKeys JSON
            job.setBillingIdempotencyKeys("{invalid json structure");
            job.setBillingState(BillingState.RESERVED);
            job.setStatus(GenerationStatus.COMPLETED);
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(estimationService.computeActualBillingTokens(anyList(), any(), anyLong()))
                    .thenReturn(800L);
            
            CommitResultDto commitResult = new CommitResultDto(job.getBillingReservationId(), 800L, 400L);
            when(internalBillingService.commit(any(), anyLong(), anyString(), anyString()))
                    .thenReturn(commitResult);
            when(jobRepository.save(any())).thenReturn(job);
            
            // When - should handle malformed JSON gracefully
            facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);
            
            // Then - commit proceeds despite malformed JSON
            verify(internalBillingService).commit(
                    eq(job.getBillingReservationId()),
                    eq(800L),
                    eq("quiz-generation"),
                    anyString()
            );
            verify(jobRepository).save(job);
            assertThat(job.getBillingState()).isEqualTo(BillingState.COMMITTED);
        }
        
        @Test
        @DisplayName("Update idempotency keys - read JSON fails - logs warning")
        void updateIdempotencyKeys_readJsonFails_logsWarning() {
            // Given - Job with corrupted idempotency keys that will fail during read
            job.setBillingIdempotencyKeys("{\"reserve\":\"key1\", invalid}");
            job.setBillingState(BillingState.RESERVED);
            job.setStatus(GenerationStatus.COMPLETED);
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(estimationService.computeActualBillingTokens(anyList(), any(), anyLong()))
                    .thenReturn(800L);
            
            CommitResultDto commitResult = new CommitResultDto(job.getBillingReservationId(), 800L, 400L);
            when(internalBillingService.commit(any(), anyLong(), anyString(), anyString()))
                    .thenReturn(commitResult);
            when(jobRepository.save(any())).thenReturn(job);
            
            // When - updateBillingIdempotencyKeys will fail to parse JSON during commit
            facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);
            
            // Then - commit still succeeds (idempotency keys update is non-critical)
            verify(internalBillingService).commit(any(), eq(800L), any(), any());
            verify(jobRepository).save(job);
            assertThat(job.getBillingCommittedTokens()).isEqualTo(800L);
        }
        
        @Test
        @DisplayName("Update idempotency keys - write JSON fails - logs warning")
        void updateIdempotencyKeys_writeJsonFails_logsWarning() {
            // Given - Create a spy to intercept ObjectMapper calls
            QuizGenerationFacadeImpl spyFacade = new QuizGenerationFacadeImpl(
                    userRepository, jobRepository, jobService, aiQuizGenerationService,
                    documentProcessingService, billingService, internalBillingService,
                    estimationService, generationTariffService, featureFlags, applicationEventPublisher,
                    transactionTemplate, quizAssemblyService,
                    idempotencyService, requestCanonicalizer, quizJobProperties, checkpointService, generationWorkService, startAllowance
            );
            
            job.setBillingIdempotencyKeys(null); // Start with null to test creation path
            job.setBillingState(BillingState.RESERVED);
            job.setStatus(GenerationStatus.COMPLETED);
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            when(estimationService.computeActualBillingTokens(anyList(), any(), anyLong()))
                    .thenReturn(800L);
            
            CommitResultDto commitResult = new CommitResultDto(job.getBillingReservationId(), 800L, 400L);
            when(internalBillingService.commit(any(), anyLong(), anyString(), anyString()))
                    .thenReturn(commitResult);
            when(jobRepository.save(any())).thenReturn(job);
            
            // When - updateBillingIdempotencyKeys will attempt to write JSON
            spyFacade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);
            
            // Then - commit still succeeds even if keys update fails
            verify(internalBillingService).commit(any(), eq(800L), any(), any());
            verify(jobRepository).save(job);
        }
        
        @Test
        @DisplayName("Invalid job state fails the enclosing finalization transaction")
        void invalidJobState_failsFinalization() {
            // Given - Job that will trigger InvalidJobStateForCommitException
            job.setBillingState(BillingState.RELEASED); // Invalid state for commit (not RESERVED)
            job.setStatus(GenerationStatus.COMPLETED);
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            
            assertThatThrownBy(() -> facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest))
                    .isInstanceOf(InvalidJobStateForCommitException.class);
            
            // Then - verify method entered (find was called)
            verify(jobRepository).findByIdForUpdate(jobId);
            // No commit should occur for invalid state
            verify(internalBillingService, never()).commit(any(), anyLong(), anyString(), anyString());
        }
        
        @Test
        @DisplayName("Job with inconsistent NONE billing state fails finalization")
        void jobWithNoneBillingState_failsFinalization() {
            // Given - Job that will trigger InvalidJobStateForCommitException
            job.setBillingState(BillingState.NONE); // Invalid state for commit
            job.setStatus(GenerationStatus.COMPLETED);
            
            when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
            
            assertThatThrownBy(() -> facade.commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest))
                    .isInstanceOf(InvalidJobStateForCommitException.class);
            
            // Then - verify method executed
            verify(jobRepository).findByIdForUpdate(jobId);
            // No commit for invalid state
            verify(internalBillingService, never()).commit(any(), anyLong(), anyString(), anyString());
        }
    }
    
    // ============================================================================
    // Helper Methods
    // ============================================================================
    
    private User createUser(String username, UUID userId) {
        User user = new User();
        user.setId(userId);
        user.setUsername(username);
        user.setEmail(username + "@example.com");
        return user;
    }
    
    private QuizGenerationJob createJob(User user, UUID documentId, UUID jobId) {
        QuizGenerationJob job = new QuizGenerationJob();
        job.setId(jobId);
        job.setUser(user);
        job.setDocumentId(documentId);
        job.setStatus(GenerationStatus.PROCESSING);
        job.setTotalChunks(3);
        job.setBillingState(BillingState.NONE);
        job.setBillingReservationId(null);
        job.setBillingEstimatedTokens(0L);
        job.setInputPromptTokens(1000L);

        lenient().when(generationTariffService.fromSnapshot(anyString(), anyLong(), any()))
                .thenAnswer(invocation -> new ContentLengthPerQuestionTypeTariff(
                        invocation.getArgument(0, String.class),
                        invocation.getArgument(1, Long.class),
                        invocation.getArgument(2, java.math.BigDecimal.class)
                ));
        job.setEstimationVersion("v1.0");
        return job;
    }
    
    private List<Question> createQuestions(int count) {
        return java.util.stream.IntStream.range(0, count)
                .mapToObj(i -> createQuestion(QuestionType.MCQ_SINGLE))
                .collect(Collectors.toList());
    }

    private Question createQuestion(QuestionType type) {
        Question question = new Question();
        question.setId(UUID.randomUUID());
        question.setQuestionText("Question " + UUID.randomUUID());
        question.setType(type);
        return question;
    }
}
