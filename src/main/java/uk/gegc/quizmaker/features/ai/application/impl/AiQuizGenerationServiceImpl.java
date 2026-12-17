package uk.gegc.quizmaker.features.ai.application.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.ai.api.dto.StructuredQuestion;
import uk.gegc.quizmaker.features.ai.api.dto.StructuredQuestionRequest;
import uk.gegc.quizmaker.features.ai.api.dto.StructuredQuestionResponse;
import uk.gegc.quizmaker.features.ai.application.AiQuizGenerationService;
import uk.gegc.quizmaker.features.ai.application.AiProviderTaskScheduler;
import uk.gegc.quizmaker.features.ai.application.GeneratedQuestionSemanticIdentity;
import uk.gegc.quizmaker.features.ai.application.GenerationCoveragePolicy;
import uk.gegc.quizmaker.features.ai.application.PromptTemplateService;
import uk.gegc.quizmaker.features.ai.application.ProviderAttemptBudget;
import uk.gegc.quizmaker.features.ai.application.ProviderDeadline;
import uk.gegc.quizmaker.features.ai.application.GenerationDeadlineExceededException;
import uk.gegc.quizmaker.features.ai.application.ChunkGenerationBuffer;
import uk.gegc.quizmaker.features.ai.application.ProviderAttemptBudgetExhaustedException;
import uk.gegc.quizmaker.features.ai.application.ProviderUsageObservation;
import uk.gegc.quizmaker.features.ai.application.ProviderUsagePersistenceException;
import uk.gegc.quizmaker.features.ai.application.StructuredAiClient;
import uk.gegc.quizmaker.features.ai.infra.parser.QuestionResponseParser;
import uk.gegc.quizmaker.features.document.domain.model.Document;
import uk.gegc.quizmaker.features.document.domain.model.DocumentChunk;
import uk.gegc.quizmaker.features.document.domain.repository.DocumentRepository;
import uk.gegc.quizmaker.features.question.application.HotspotSemantics;
import uk.gegc.quizmaker.features.question.application.QuestionContentShuffler;
import uk.gegc.quizmaker.features.question.application.QuestionContentValidationService;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.Question;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.api.dto.GenerateQuizFromDocumentRequest;
import uk.gegc.quizmaker.features.quiz.api.dto.QuizScope;
import uk.gegc.quizmaker.features.quiz.application.generation.GenerationCoverageSnapshot;
import uk.gegc.quizmaker.features.quiz.application.generation.GenerationDiagnostics;
import uk.gegc.quizmaker.features.quiz.application.generation.GenerationWorkerContext;
import uk.gegc.quizmaker.features.quiz.application.generation.GenerationLeaseLostException;
import uk.gegc.quizmaker.features.quiz.domain.events.QuizGenerationCompletedEvent;
import uk.gegc.quizmaker.features.quiz.domain.events.QuizGenerationCoverageReconciledEvent;
import uk.gegc.quizmaker.features.quiz.domain.model.GenerationCoverageOutcome;
import uk.gegc.quizmaker.features.quiz.application.generation.QuizGenerationCoverageException;
import uk.gegc.quizmaker.features.quiz.domain.model.GenerationFailureMessages;
import uk.gegc.quizmaker.features.quiz.domain.model.GenerationStatus;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizGenerationJob;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizGenerationJobRepository;
import uk.gegc.quizmaker.features.quiz.application.generation.ProviderUsageService;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.features.billing.application.InternalBillingService;
import uk.gegc.quizmaker.features.quiz.domain.model.BillingState;
import uk.gegc.quizmaker.shared.config.AiRateLimitConfig;
import uk.gegc.quizmaker.shared.exception.AiServiceException;
import uk.gegc.quizmaker.shared.exception.DocumentNotFoundException;
import uk.gegc.quizmaker.shared.exception.ResourceNotFoundException;
import uk.gegc.quizmaker.shared.validation.GenerationLanguagePolicy;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class AiQuizGenerationServiceImpl implements AiQuizGenerationService {

    private static final double MINIMUM_ACCEPTED_CONFIDENCE = 0.70;

    private final ChatClient chatClient;
    private final DocumentRepository documentRepository;
    private final PromptTemplateService promptTemplateService;
    private final QuestionResponseParser questionResponseParser;
    private final QuizGenerationJobRepository jobRepository;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final AiRateLimitConfig rateLimitConfig;
    private final InternalBillingService internalBillingService;
    private final TransactionTemplate transactionTemplate;
    private final StructuredAiClient structuredAiClient;
    private final QuestionContentShuffler questionContentShuffler;
    private final QuestionContentValidationService questionContentValidationService;
    private final ProviderUsageService providerUsageService;
    private final AiProviderTaskScheduler aiProviderTaskScheduler;

    // In-memory tracking for generation progress (will be replaced with database in Phase 2)
    private final Map<UUID, GenerationProgress> generationProgress = new ConcurrentHashMap<>();

    @Override
    public void generateQuizFromDocumentAsync(UUID jobId, GenerateQuizFromDocumentRequest request) {
        GenerationLanguagePolicy.requireSupportedOrDefault(request.language());

        QuizGenerationJob job;
        try {
            job = updateJobStatusToProcessing(jobId);
        } catch (QuizGenerationCancelledException exception) {
            finishCancelledGeneration(jobId);
            return;
        } catch (RuntimeException exception) {
            if (isJobCancelled(jobId)) {
                finishCancelledGeneration(jobId);
                return;
            }
            throw exception;
        }
        if (job == null) {
            return;
        }

        generateQuizFromDocumentAsync(job, request);
    }

    private static final class ReportedFailure extends AiServiceException {
        private final String publicMessage;

        private ReportedFailure(String publicMessage, String diagnostic) {
            super(diagnostic);
            this.publicMessage = publicMessage;
        }
    }

    @Override
    public void generateQuizFromDocumentAsync(QuizGenerationJob job, GenerateQuizFromDocumentRequest request) {
        GenerationLanguagePolicy.requireSupportedOrDefault(request.language());

        UUID jobId = job.getId();
        Instant startTime = Instant.now();
        log.info("Starting quiz generation for job {} with document {}", jobId, request.documentId());
        log.info("Thread: {}, Transaction: {}", Thread.currentThread().getName(), 
                org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive() ? "ACTIVE" : "NONE");
        List<CompletableFuture<List<Question>>> chunkFutures = new ArrayList<>();
        ChunkFutureCancellationGroup chunkCancellationGroup = new ChunkFutureCancellationGroup(jobId);
        GenerationProgress progress = new GenerationProgress();

        try (var ignored = GenerationDiagnostics.protect()) {
            // Get the job from database and update status in a short transaction
            log.info("Attempting to find job {} in database from thread {}", jobId, Thread.currentThread().getName());
            
            QuizGenerationJob freshJob = updateJobStatusToProcessing(jobId);

            // Initialize progress tracking
            generationProgress.put(jobId, progress);

            // Validate document
            validateDocumentForGeneration(request.documentId(), freshJob.getUser().getUsername());

            // Get document and chunks
            Document document = GenerationWorkerContext.write(jobId,
                    () -> documentRepository.findByIdWithChunksAndUser(request.documentId())
                            .orElseThrow(() -> new DocumentNotFoundException("Document not found: " + request.documentId())));

            List<DocumentChunk> chunks = getChunksForScope(document, request);
            if (chunks.isEmpty()) {
                throw new ReportedFailure(GenerationFailureMessages.EMPTY_SELECTION, "Empty source selection");
            }
            Set<Integer> sourceIndexes = new HashSet<>();
            for (DocumentChunk chunk : chunks) {
                Integer index = chunk.getChunkIndex();
                if (index == null || index < 0 || !sourceIndexes.add(index)) {
                    throw new ReportedFailure(GenerationFailureMessages.INVALID_SOURCE, "Invalid or ambiguous source chunk index");
                }
            }
            progress.setTotalChunks(chunks.size());

            Map<QuestionType, Integer> requestedByType = GenerationCoveragePolicy.expectedCounts(
                    chunks.size(), request.questionsPerType());

            // Compute total tasks: each chunk × number of requested question types
            int totalTasks = computeTotalTasks(chunks.size(), request.questionsPerType());
            progress.setTotalTasks(totalTasks);

            // Update job with total chunks and total tasks in a short transaction
            updateJobTotalChunksAndTasks(jobId, chunks.size(), totalTasks);

            // Count actual requested types (count > 0)
            long requestedTypeCount = request.questionsPerType().values().stream()
                    .filter(count -> count != null && count > 0)
                    .count();
            
            log.info("Processing {} chunks for document {} with {} total tasks ({} question types requested)", 
                    chunks.size(), request.documentId(), totalTasks, requestedTypeCount);

            Map<Integer, List<Question>> chunkQuestions = new HashMap<>();
            Map<Integer, CompletableFuture<List<Question>>> pending = new HashMap<>();
            Map<Integer, ChunkGenerationBuffer> buffers = new HashMap<>();
            BlockingQueue<Integer> completed = new LinkedBlockingQueue<>();
            int nextChunk = 0;
            int processedChunks = 0;
            try {
                while (nextChunk < chunks.size() || !pending.isEmpty()) {
                    ProviderDeadline.check();
                    throwIfJobCancelled(jobId);
                    while (nextChunk < chunks.size() && pending.size() < GenerationWorkerContext.maxConcurrentChunks()) {
                        ProviderDeadline.check();
                        throwIfJobCancelled(jobId);
                        DocumentChunk chunk = chunks.get(nextChunk++);
                        int index = chunk.getChunkIndex();
                        var buffer = new ChunkGenerationBuffer();
                        buffers.put(index, buffer);
                        var future = buffer.submit(() -> generateQuestionsFromChunkWithJob(chunk,
                                request.questionsPerType(), request.difficulty(), jobId, request.language()));
                        pending.put(index, future);
                        chunkFutures.add(future);
                        chunkCancellationGroup.track(future);
                        var completion = ProviderDeadline.propagate(() -> {
                            if (!future.isCompletedExceptionally()) buffer.complete(future.join());
                            completed.add(index);
                            return null;
                        });
                        future.whenComplete((result, failure) -> completion.get());
                        if (chunkCancellationGroup.isCancellationObserved()) throw new QuizGenerationCancelledException();
                    }
                    Integer index = completed.poll(ProviderDeadline.limitMillis(1_000), TimeUnit.MILLISECONDS);
                    if (index == null) continue;
                    var future = pending.remove(index);
                    try {
                        List<Question> questions = future.get();
                        if (!questions.isEmpty()) chunkQuestions.put(index, new ArrayList<>(questions));
                        processedChunks++;
                        updateJobChunkProgressSafely(jobId, processedChunks,
                                String.format("Processing chunk %d/%d", processedChunks, chunks.size()));
                    } catch (Exception failure) {
                        GenerationWorkerContext.rethrowIfLost(failure);
                        propagateProviderUsagePersistenceFailure(failure);
                        propagateGenerationCancellation(failure);
                        if (chunkCancellationGroup.isCancellationObserved()
                                || (containsFutureCancellation(failure) && isJobCancelled(jobId))) {
                            throw new QuizGenerationCancelledException();
                        }
                        log.warn("Error processing chunk {} for job {}", index, jobId);
                        progress.addError("Chunk " + index + " processing failed");
                    }
                }
            } catch (GenerationDeadlineExceededException deadline) {
                log.info("Provider deadline reached for job {}", jobId);
            } finally {
                // Freeze before cancellation: late results cannot enter the terminal coverage decision.
                for (var entry : buffers.entrySet()) {
                    List<Question> partial = entry.getValue().freeze();
                    if (ProviderDeadline.isExpired() && !partial.isEmpty()) {
                        chunkQuestions.putIfAbsent(entry.getKey(), partial);
                    }
                }
                if (ProviderDeadline.isExpired()) chunkCancellationGroup.cancelIncomplete();
            }

            throwIfJobCancelled(jobId);

            if (chunkQuestions.isEmpty()) {
                throw new ReportedFailure(ProviderDeadline.isExpired() ? GenerationFailureMessages.DEADLINE
                        : GenerationFailureMessages.NO_OUTPUT, "No usable questions were generated");
            }

            GenerationCoveragePolicy.Decision initialCoverage = GenerationCoveragePolicy.selectAttemptsAndEvaluate(
                    requestedByType, request.difficulty(), chunkQuestions, buffers);
            buffers.clear(); // Release unselected attempts before redistribution.
            Map<QuestionType, Integer> missingTypes = initialCoverage.missingByType();

            if (!missingTypes.isEmpty() && !ProviderDeadline.isExpired()) {
                throwIfJobCancelled(jobId);
                log.info("Starting redistribution for remaining counts by type {}", missingTypes);
                
                // Update job status to show redistribution phase (atomic, doesn't touch task-based progress)
                updateJobChunkProgressSafely(jobId, chunks.size(), 
                    String.format("Analyzing coverage: %d question types need redistribution", missingTypes.size()));
                
                // Attempt to generate missing types from successful chunks
                redistributeMissingQuestions(
                        chunks,
                        initialCoverage,
                        request.difficulty(),
                        chunkQuestions,
                        jobId,
                        request.language()
                );

                throwIfJobCancelled(jobId);
            }

            GenerationCoveragePolicy.Decision coverage = GenerationCoveragePolicy.evaluate(
                    requestedByType,
                    request.difficulty(),
                    chunkQuestions
            );
            String coverageSummary = formatCoverageSummary(
                    coverage.acceptedByType(), coverage.expectedByType());

            log.info(
                    "Generation coverage reconciled: requested={}, accepted={}, missing={}, discarded={}, duplicates={}, outcome={}",
                    coverage.requestedTotal(),
                    coverage.acceptedTotal(),
                    coverage.requestedTotal() - coverage.acceptedTotal(),
                    coverage.discardedTotal(),
                    coverage.duplicateTotal(),
                    coverage.successful() ? (coverage.partial() ? "partial" : "complete") : "failed"
            );

            throwIfJobCancelled(jobId);
            eventPublisher.publishEvent(new QuizGenerationCoverageReconciledEvent(
                    this,
                    jobId,
                    toCoverageSnapshot(coverage)
            ));

            throwIfJobCancelled(jobId);

            if (!coverage.successful()) {
                updateJobChunkProgressSafely(
                        jobId,
                        chunks.size(),
                        String.format("Generation failed coverage: %d/%d accepted",
                                coverage.acceptedTotal(), coverage.requestedTotal())
                );
                throw new ReportedFailure(ProviderDeadline.isExpired() ? GenerationFailureMessages.DEADLINE
                        : GenerationFailureMessages.COVERAGE, String.format(
                        "Generated question coverage %d/%d does not exceed the required %d%% threshold",
                        coverage.acceptedTotal(),
                        coverage.requestedTotal(),
                        GenerationCoveragePolicy.SUCCESS_THRESHOLD_PERCENT
                ));
            }

            String outcome = coverage.partial()
                    ? "Generation completed with partial coverage: "
                    : "Generation completed successfully: ";
            updateJobChunkProgressSafely(jobId, chunks.size(), outcome + coverageSummary);

            Map<Integer, List<Question>> acceptedChunkQuestions = coverage.acceptedByChunk();
            List<Question> acceptedQuestions = coverage.acceptedQuestions();

            log.info("Quiz generation completed in {} seconds. Generated {} questions across {} chunks. Coverage: {}",
                    Duration.between(startTime, Instant.now()).getSeconds(),
                    acceptedQuestions.size(), acceptedChunkQuestions.size(), coverageSummary);

            // Publish event to trigger quiz creation
            // The event handler will mark the job as completed atomically with quiz creation
            throwIfJobCancelled(jobId);
            eventPublisher.publishEvent(new QuizGenerationCompletedEvent(
                    this, jobId, acceptedChunkQuestions, request, acceptedQuestions));

            progress.setCompleted(true);
            progress.setGeneratedQuestions(acceptedQuestions);
            
            // Clean up progress map to prevent memory leaks
            generationProgress.remove(jobId, progress);

        } catch (GenerationLeaseLostException exception) {
            chunkCancellationGroup.cancelIncomplete();
            generationProgress.remove(jobId, progress);
        } catch (QuizGenerationCancelledException exception) {
            chunkCancellationGroup.cancelIncomplete();
            finishCancelledGeneration(jobId);
        } catch (Exception e) {
            GenerationWorkerContext.rethrowIfLost(e);
            propagateProviderUsagePersistenceFailure(e);
            if (isJobCancelled(jobId)) {
                chunkCancellationGroup.cancelIncomplete();
                finishCancelledGeneration(jobId);
                return;
            }
            String reason = e instanceof ReportedFailure failure ? failure.publicMessage
                    : e instanceof QuizGenerationCoverageException ? GenerationFailureMessages.COVERAGE_STORAGE
                    : GenerationFailureMessages.UNEXPECTED;
            log.error("Quiz generation failed: {}", reason);

            GenerationWorkerContext.runWrite(jobId, () -> {
                transactionTemplate.executeWithoutResult(status -> {
                    QuizGenerationJob failedJob = jobRepository.findById(jobId).orElse(null);
                    if (failedJob != null) {
                        if (failedJob.isTerminal()) {
                            log.info("Generation worker for job {} stopped after terminal state {} won",
                                    jobId, failedJob.getStatus());
                            return;
                        }
                        failedJob.markFailed(reason);

                        if (failedJob.getBillingReservationId() != null && failedJob.getBillingState() == BillingState.RESERVED) {
                            try {
                                String releaseIdempotencyKey = "quiz:" + jobId + ":release";
                                internalBillingService.release(
                                        failedJob.getBillingReservationId(),
                                        reason,
                                        jobId.toString(),
                                        releaseIdempotencyKey
                                );
                                failedJob.setBillingState(BillingState.RELEASED);
                                failedJob.addBillingIdempotencyKey("release", releaseIdempotencyKey);
                                log.info("Released billing reservation {} for failed job {}", failedJob.getBillingReservationId(), jobId);
                            } catch (Exception billingError) {
                                log.error("Failed to release billing reservation for job {}", jobId);
                                failedJob.setLastBillingError("{\"reason\":\"Generation reservation release pending\"}");
                            }
                        }

                        jobRepository.save(failedJob);
                    }
                });
            });

            if (progress != null) {
                progress.setCompleted(true);
                progress.addError(reason);
            }
            
            // Clean up progress map to prevent memory leaks
            generationProgress.remove(jobId, progress);

            throw new AiServiceException("Failed to generate quiz: "
                    + (e instanceof ReportedFailure failure ? failure.getMessage() : reason));
        } finally {
            chunkCancellationGroup.cancelIncomplete();
            generationProgress.remove(jobId, progress);
        }
    }

    @Override
    public CompletableFuture<List<Question>> generateQuestionsFromChunk(
            DocumentChunk chunk,
            Map<QuestionType, Integer> questionsPerType,
            Difficulty difficulty
    ) {
        return generateQuestionsFromChunkWithJob(chunk, questionsPerType, difficulty, null, "en");
    }

    /**
     * Enhanced version with job status updates
     */
    public CompletableFuture<List<Question>> generateQuestionsFromChunkWithJob(
            DocumentChunk chunk,
            Map<QuestionType, Integer> questionsPerType,
            Difficulty difficulty,
            UUID jobId,
            String targetLanguage
    ) {
        String language = GenerationLanguagePolicy.requireSupportedOrDefault(targetLanguage);

        ChunkGenerationBuffer resultBuffer = Optional.ofNullable(ChunkGenerationBuffer.currentSubmission())
                .orElseGet(ChunkGenerationBuffer::new);
        return aiProviderTaskScheduler.submit(GenerationWorkerContext.propagate(() -> {
            List<Question> allQuestions = new ArrayList<>();
            List<String> chunkErrors = new ArrayList<>();

            try (var ignored = GenerationDiagnostics.protect()) {
                throwIfJobCancelled(jobId);

                // Validate chunk content
                if (chunk.getContent() == null || chunk.getContent().trim().isEmpty()) {
                    throw new AiServiceException("Chunk content is empty or null");
                }

                // Check if chunk content is too short for meaningful questions
                if (chunk.getContent().length() < 100) {
                    log.warn("Chunk {} content is very short ({} chars), may not generate good questions",
                            chunk.getChunkIndex(), chunk.getContent().length());
                }

                for (Map.Entry<QuestionType, Integer> entry : questionsPerType.entrySet()) {
                    throwIfJobCancelled(jobId);
                    QuestionType questionType = entry.getKey();
                    Integer questionCount = entry.getValue();

                    if (questionCount > 0) {
                        boolean success = false;
                        boolean cancelled = false;
                        try {
                            List<Question> questions = generateQuestionsByTypeWithFallbacks(
                                    chunk.getContent(),
                                    questionType,
                                    questionCount,
                                    difficulty,
                                    chunk.getChunkIndex(),
                                    jobId,
                                    language,
                                    resultBuffer
                            );
                            
                            if (!questions.isEmpty()) {
                                allQuestions.addAll(questions);
                                success = true;
                            } else {
                                chunkErrors.add(String.format("Failed to generate any %s questions after all fallback attempts",
                                        questionType));
                            }
                        } catch (GenerationDeadlineExceededException exception) {
                            throw exception;
                        } catch (QuizGenerationCancelledException exception) {
                            cancelled = true;
                            throw exception;
                        } finally {
                            // Increment task counter after each question type batch completes (success or failure)
                            // This is a terminal outcome for this task
                            if (!cancelled && jobId != null) {
                                String status = success ? "done" : "failed";
                                updateJobTaskProgressSafely(jobId, 1, 
                                    String.format("Chunk %d · %s · %s", chunk.getChunkIndex(), questionType, status));
                                
                                // Update in-memory progress to keep it in sync with DB
                                GenerationProgress jobProgress = generationProgress.get(jobId);
                                if (jobProgress != null) {
                                    jobProgress.incrementCompletedTasks();
                                }
                            }
                        }
                    }
                }

                // If we have errors but also some successful questions, log warning but continue
                if (!chunkErrors.isEmpty() && !allQuestions.isEmpty()) {
                    log.warn("Chunk {} completed with {} errors but generated {} questions",
                            chunk.getChunkIndex(), chunkErrors.size(), allQuestions.size());
                }

                // If no questions were generated at all, throw exception
                if (allQuestions.isEmpty()) {
                    throw new AiServiceException("Failed to generate any questions for chunk " +
                            chunk.getChunkIndex() + ". Errors: " + String.join("; ", chunkErrors));
                }

                return allQuestions;

            } catch (GenerationDeadlineExceededException exception) {
                throw exception;
            } catch (QuizGenerationCancelledException exception) {
                throw exception;
            } catch (Exception e) {
                GenerationWorkerContext.rethrowIfLost(e);
                propagateProviderUsagePersistenceFailure(e);
                propagateGenerationCancellation(e);
                log.error("Error generating questions for chunk {}", chunk.getChunkIndex());
                throw new AiServiceException("Failed to generate questions for chunk " + chunk.getChunkIndex());
            }
        }));
    }

    public CompletableFuture<List<Question>> generateQuestionsFromChunkWithJob(
            DocumentChunk chunk,
            Map<QuestionType, Integer> questionsPerType,
            Difficulty difficulty,
            UUID jobId
    ) {
        return generateQuestionsFromChunkWithJob(chunk, questionsPerType, difficulty, jobId, "en");
    }

    @Override
    public List<Question> generateQuestionsByType(
            String chunkContent,
            QuestionType questionType,
            int questionCount,
            Difficulty difficulty
    ) {
        return generateBatch(chunkContent, questionType, questionCount, difficulty, null, "en", null, null).questions();
    }

    private record CandidateBatch(List<Question> questions, boolean mixed) {}

    private CandidateBatch generateBatch(
            String chunkContent,
            QuestionType questionType,
            int questionCount,
            Difficulty difficulty,
            UUID jobId,
            String targetLanguage,
            Integer chunkIndex,
            ProviderAttemptBudget providerAttemptBudget
    ) {
        // Input validation
        if (chunkContent == null || chunkContent.trim().isEmpty()) {
            throw new IllegalArgumentException("Chunk content cannot be null or empty");
        }

        if (chunkContent.trim().length() < 10) {
            throw new IllegalArgumentException("Chunk content must be at least 10 characters long");
        }

        if (questionType == null) {
            throw new IllegalArgumentException("Question type cannot be null");
        }

        if (questionCount <= 0) {
            throw new IllegalArgumentException("Question count must be greater than 0");
        }

        if (difficulty == null) {
            throw new IllegalArgumentException("Difficulty cannot be null");
        }

        String language = GenerationLanguagePolicy.requireSupportedOrDefault(targetLanguage);

        try {
            throwIfJobCancelled(jobId);

            // Record that AI calls have started (idempotent)
            if (jobId != null) {
                recordAiCallStarted(jobId);
            }
            throwIfJobCancelled(jobId);

            // Build structured request with cancellation checker
            StructuredQuestionRequest structuredRequest = StructuredQuestionRequest.builder()
                    .chunkContent(chunkContent)
                    .chunkIndex(chunkIndex)
                    .questionType(questionType)
                    .questionCount(questionCount)
                    .difficulty(difficulty)
                    .language(language)
                    .metadata(jobId != null ? Map.of("jobId", jobId.toString()) : Map.of())
                    .cancellationChecker(jobId != null ? () -> isJobCancelled(jobId) : null)
                    .providerAttemptBudget(providerAttemptBudget)
                    .providerUsageObserver(jobId != null ? usage -> recordProviderUsage(jobId, usage) : null)
                    .build();

            // Use structured AI client (handles retries internally)
            ProviderDeadline.check();
            StructuredQuestionResponse structuredResponse = structuredAiClient.generateQuestions(structuredRequest);
            throwIfJobCancelled(jobId);

            // Validate response
            if (structuredResponse == null) {
                throw new AiServiceException("Structured AI client returned null response");
            }

            List<StructuredQuestion> parsed = structuredResponse.getQuestions();
            List<Question> questions = convertStructuredQuestions(parsed);
            ProviderDeadline.check();
            int rejected = structuredResponse.getRejectedItems() + parsed.size() - questions.size();
            if (rejected > 0 || questions.size() < questionCount) {
                log.info("Generation batch type={} requested={} retained={} rejected={}",
                        questionType, questionCount, questions.size(), rejected);
            }
            return new CandidateBatch(questions, rejected > 0 && !questions.isEmpty());

        } catch (GenerationDeadlineExceededException exception) {
            throw exception;
        } catch (QuizGenerationCancelledException exception) {
            throw exception;
        } catch (ProviderAttemptBudgetExhaustedException exception) {
            throwIfJobCancelled(jobId);
            log.warn("Provider attempt budget exhausted while generating {} questions of type {}",
                    questionCount, questionType);
            throw exception;
        } catch (Exception e) {
            GenerationWorkerContext.rethrowIfLost(e);
            propagateProviderUsagePersistenceFailure(e);
            throwIfJobCancelled(jobId);
            log.error("Error generating {} questions of type {} using structured client",
                    questionCount, questionType);
            throw new AiServiceException("Failed to generate questions");
        }
    }

    /**
     * Convert StructuredQuestion DTOs to domain Question entities.
     * Phase 3: Maps from structured output to domain model.
     * Applies content shuffling to remove AI positional bias.
     */
    public List<Question> convertStructuredQuestions(List<StructuredQuestion> structuredQuestions) {
        List<Question> questions = new ArrayList<>();

        for (int index = 0; index < structuredQuestions.size(); index++) {
            StructuredQuestion sq = structuredQuestions.get(index);
            if (!hasAcceptedConfidence(sq, index) || !hasRuntimeValidContent(sq, index)) {
                continue;
            }

            Question question = new Question();
            question.setQuestionText(sq.getQuestionText());
            question.setType(sq.getType());
            question.setDifficulty(sq.getDifficulty());
            
            // Apply content shuffling to remove AI positional bias
            String shuffledContent = questionContentShuffler.shuffleContent(
                sq.getContent(), 
                sq.getType(), 
                ThreadLocalRandom::current
            );
            question.setContent(shuffledContent);
            
            question.setHint(sq.getHint());
            question.setExplanation(sq.getExplanation());
            
            questions.add(question);
        }
        
        return questions;
    }

    private boolean hasAcceptedConfidence(StructuredQuestion question, int index) {
        if (question == null) {
            logGeneratedContentRejection(index, null, "invalid_confidence");
            return false;
        }
        Double confidence = question.getConfidence();
        if (confidence == null || !Double.isFinite(confidence) || confidence < 0.0 || confidence > 1.0) {
            logGeneratedContentRejection(index, question.getType(), "invalid_confidence");
            return false;
        }
        if (confidence < MINIMUM_ACCEPTED_CONFIDENCE) {
            logGeneratedContentRejection(index, question.getType(), "confidence_below_threshold");
            return false;
        }
        return true;
    }

    private boolean hasRuntimeValidContent(StructuredQuestion question, int index) {
        if (question.getContent() == null || question.getContent().isBlank()) {
            logGeneratedContentRejection(index, question.getType(), "malformed_content");
            return false;
        }

        JsonNode content;
        try {
            content = objectMapper.readTree(question.getContent());
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            logGeneratedContentRejection(index, question.getType(), "malformed_content");
            return false;
        }
        if (content == null) {
            logGeneratedContentRejection(index, question.getType(), "malformed_content");
            return false;
        }

        try {
            if (question.getType() == QuestionType.HOTSPOT) {
                HotspotSemantics.validate(content, true);
            }
            questionContentValidationService.validateContent(question.getType(), content);
            return true;
        } catch (RuntimeException exception) {
            logGeneratedContentRejection(index, question.getType(), "runtime_validation_failed");
            return false;
        }
    }

    private void logGeneratedContentRejection(int index, QuestionType type, String reason) {
        log.warn("Rejected generated question content at position {} for type {}: {}", index, type, reason);
    }

    /**
     * Retries generation without changing the user-requested type or difficulty.
     * Reduced quantity is allowed because the job-level coverage policy makes the
     * final partial-success decision after redistribution.
     */
    private List<Question> generateQuestionsByTypeWithFallbacks(
            String chunkContent,
            QuestionType questionType,
            int questionCount,
            Difficulty difficulty,
            Integer chunkIndex,
            UUID jobId,
            String targetLanguage
    ) {
        return generateQuestionsByTypeWithFallbacks(chunkContent, questionType, questionCount, difficulty,
                chunkIndex, jobId, targetLanguage, new ChunkGenerationBuffer());
    }

    private List<Question> generateQuestionsByTypeWithFallbacks(
            String chunkContent,
            QuestionType questionType,
            int questionCount,
            Difficulty difficulty,
            Integer chunkIndex,
            UUID jobId,
            String targetLanguage,
            ChunkGenerationBuffer candidates
    ) {
        String language = GenerationLanguagePolicy.requireSupportedOrDefault(targetLanguage);
        ProviderAttemptBudget providerAttemptBudget =
                new ProviderAttemptBudget(rateLimitConfig.getMaxAttemptsPerTask());

        ProviderDeadline.check();
        throwIfJobCancelled(jobId);

        // Update job status to show fallback attempt
        updateJobStatusSafely(jobId, "Generating " + questionType + " questions for chunk " + chunkIndex);

        // Strategy 1: Try normal generation (multiple attempts)
        int normalAttempts = 3;
        for (int attempt = 1; attempt <= normalAttempts; attempt++) {
            ProviderDeadline.check();
            throwIfJobCancelled(jobId);
            if (providerAttemptBudget.isExhausted()) {
                break;
            }
            try {
                updateJobStatusSafely(jobId, "Chunk " + chunkIndex + ": " + questionType + " attempt " + attempt + "/3");
                
                CandidateBatch batch = generateBatch(
                        chunkContent,
                        questionType,
                        questionCount,
                        difficulty,
                        jobId,
                        language,
                        chunkIndex,
                        providerAttemptBudget
                );
                List<Question> questions = batch.questions();
                candidates.record(questionType, questions);
                // A mixed response ends normal retries, but an earlier attempt may be more useful.
                if (batch.mixed()) return candidates.bestFor(questionType);
                if (questions.size() >= questionCount) {
                    updateJobStatusSafely(jobId, "Chunk " + chunkIndex + ": " + questionType + " generated successfully");
                    return candidates.bestFor(questionType);
                } else {
                    log.warn("Strategy 1 (normal) attempt {} generated only {}/{} questions for {} chunk {}", 
                            attempt, questions.size(), questionCount, questionType, chunkIndex);
                    if (attempt == normalAttempts && !questions.isEmpty()) {
                        List<Question> best = candidates.bestFor(questionType);
                        updateJobStatusSafely(jobId, "Chunk " + chunkIndex + ": " + questionType
                                + " partial success (" + best.size() + "/" + questionCount + ")");
                        return best;
                    }
                }
            } catch (GenerationDeadlineExceededException exception) {
                throw exception;
            } catch (QuizGenerationCancelledException exception) {
                throw exception;
            } catch (ProviderAttemptBudgetExhaustedException exception) {
                ProviderDeadline.check();
                throwIfJobCancelled(jobId);
                logProviderAttemptBudgetExhausted(questionType, chunkIndex, providerAttemptBudget);
                break;
            } catch (Exception e) {
                GenerationWorkerContext.rethrowIfLost(e);
                propagateProviderUsagePersistenceFailure(e);
                ProviderDeadline.check();
                throwIfJobCancelled(jobId);
                log.warn("Strategy 1 (normal) attempt {} failed for {} chunk {}", attempt, questionType, chunkIndex);
                updateJobStatusSafely(jobId, "Chunk " + chunkIndex + ": " + questionType + " attempt " + attempt + " failed, retrying...");
                if (providerAttemptBudget.isExhausted()) {
                    logProviderAttemptBudgetExhausted(questionType, chunkIndex, providerAttemptBudget);
                    break;
                }
            }
        }

        // Strategy 2: Try with reduced count (multiple attempts, if requesting more than 1)
        ProviderDeadline.check();
        throwIfJobCancelled(jobId);
        if (questionCount > 1 && !providerAttemptBudget.isExhausted()) {
            updateJobStatusSafely(jobId, "Chunk " + chunkIndex + ": " + questionType + " using reduced count strategy");
            
            int reducedAttempts = 2;
            int reducedCount = Math.max(1, questionCount / 2);
            
            for (int attempt = 1; attempt <= reducedAttempts; attempt++) {
                ProviderDeadline.check();
                throwIfJobCancelled(jobId);
                if (providerAttemptBudget.isExhausted()) {
                    break;
                }
                try {
                    updateJobStatusSafely(jobId, "Chunk " + chunkIndex + ": " + questionType + " reduced count attempt " + attempt + "/2");
                    log.debug("Strategy 2: Trying with reduced count {} (attempt {}) for {} chunk {}", 
                            reducedCount, attempt, questionType, chunkIndex);
                    
                    CandidateBatch batch = generateBatch(
                            chunkContent,
                            questionType,
                            reducedCount,
                            difficulty,
                            jobId,
                            language,
                            chunkIndex,
                            providerAttemptBudget
                    );
                    List<Question> questions = batch.questions();
                    candidates.record(questionType, questions);
                    if (!questions.isEmpty()) {
                        log.info("Strategy 2 (reduced count) succeeded on attempt {}: {}/{} questions for {} chunk {}", 
                                attempt, questions.size(), questionCount, questionType, chunkIndex);
                        updateJobStatusSafely(jobId, "Chunk " + chunkIndex + ": " + questionType + " reduced count success");
                        return candidates.bestFor(questionType);
                    }
                } catch (GenerationDeadlineExceededException exception) {
                    throw exception;
                } catch (QuizGenerationCancelledException exception) {
                    throw exception;
                } catch (ProviderAttemptBudgetExhaustedException exception) {
                    ProviderDeadline.check();
                    throwIfJobCancelled(jobId);
                    logProviderAttemptBudgetExhausted(questionType, chunkIndex, providerAttemptBudget);
                    break;
                } catch (Exception e) {
                    GenerationWorkerContext.rethrowIfLost(e);
                    propagateProviderUsagePersistenceFailure(e);
                    ProviderDeadline.check();
                    throwIfJobCancelled(jobId);
                    log.warn("Strategy 2 (reduced count) attempt {} failed for {} chunk {}", attempt, questionType, chunkIndex);
                    updateJobStatusSafely(jobId, "Chunk " + chunkIndex + ": " + questionType + " reduced count attempt " + attempt + " failed");
                    if (providerAttemptBudget.isExhausted()) {
                        logProviderAttemptBudgetExhausted(questionType, chunkIndex, providerAttemptBudget);
                        break;
                    }
                }
            }
        }

        ProviderDeadline.check();
        throwIfJobCancelled(jobId);
        // An exhausted dispatch budget or later failed attempts cannot invalidate earlier output.
        List<Question> best = candidates.bestFor(questionType);
        if (!best.isEmpty()) return best;
        log.error("All same-contract generation strategies failed for {} questions of type {} in chunk {}",
                questionCount, questionType, chunkIndex);
        updateJobStatusSafely(jobId, "Chunk " + chunkIndex + ": " + questionType + " generation failed completely");
        return new ArrayList<>();
    }

    private void logProviderAttemptBudgetExhausted(
            QuestionType questionType,
            Integer chunkIndex,
            ProviderAttemptBudget providerAttemptBudget
    ) {
        log.warn("Provider attempt budget exhausted for type {} in chunk {} after {}/{} dispatches",
                questionType,
                chunkIndex,
                providerAttemptBudget.consumedAttempts(),
                providerAttemptBudget.maxAttempts());
    }

    /**
     * Attempt to generate missing question types from chunks that performed well
     */
    private void redistributeMissingQuestions(
            List<DocumentChunk> chunks,
            GenerationCoveragePolicy.Decision initialCoverage,
            Difficulty difficulty,
            Map<Integer, List<Question>> chunkQuestions,
            UUID jobId,
            String targetLanguage) {
        
        String language = GenerationLanguagePolicy.requireSupportedOrDefault(targetLanguage);
        
        // Find chunks that generated questions successfully (have more than average content)
        List<DocumentChunk> goodChunks = chunks.stream()
                .filter(chunk -> chunkQuestions.containsKey(chunk.getChunkIndex()))
                .filter(chunk -> chunk.getContent().length() > 200) // Decent content length
                .sorted((a, b) -> Integer.compare(
                        chunkQuestions.get(b.getChunkIndex()).size(),
                        chunkQuestions.get(a.getChunkIndex()).size()))
                .limit(Math.min(5, chunks.size())) // Try up to 5 best chunks
                .toList();

        log.debug("Attempting redistribution using {} good chunks", goodChunks.size());
        if (ProviderDeadline.isExpired()) return;
        throwIfJobCancelled(jobId);
        updateJobStatusSafely(jobId, "Redistribution: Found " + goodChunks.size() + " suitable chunks for missing types");

        // Only the deficit is incremental. Final reconciliation still orders by original chunk and item.
        Set<GeneratedQuestionSemanticIdentity.Identity> seen = new HashSet<>();
        initialCoverage.acceptedQuestions().forEach(question ->
                GeneratedQuestionSemanticIdentity.from(question).ifPresent(seen::add));

        for (Map.Entry<QuestionType, Integer> entry : initialCoverage.missingByType().entrySet()) {
            if (ProviderDeadline.isExpired()) return;
            throwIfJobCancelled(jobId);
            QuestionType missingType = entry.getKey();
            int neededCount = entry.getValue();
            int acceptedCount = 0;

            log.debug("Attempting to generate {} missing {} questions", neededCount, missingType);
            updateJobStatusSafely(jobId, "Redistribution: Attempting to generate " + neededCount + " missing " + missingType + " questions");

            for (DocumentChunk chunk : goodChunks) {
                if (ProviderDeadline.isExpired()) return;
                throwIfJobCancelled(jobId);
                if (acceptedCount >= neededCount) {
                    break; // We have enough
                }

                try {
                    int countToTry = Math.min(neededCount - acceptedCount, 2); // Max 2 per chunk
                    ChunkGenerationBuffer resultBuffer = new ChunkGenerationBuffer(seen);
                    try {
                        List<Question> questions = generateQuestionsByTypeWithFallbacks(
                                chunk.getContent(),
                                missingType,
                                countToTry,
                                difficulty,
                                chunk.getChunkIndex(),
                                jobId,
                                language,
                                resultBuffer
                        );
                        resultBuffer.complete(questions);
                    } catch (GenerationDeadlineExceededException exception) {
                        // Reconcile validated output from this invocation before stopping redistribution.
                    }
                    List<Question> redistributedQuestions = resultBuffer.freeze();

                    if (!redistributedQuestions.isEmpty()) {
                        chunkQuestions.get(chunk.getChunkIndex()).addAll(redistributedQuestions);
                        for (Question question : redistributedQuestions) {
                            if (question.getType() == missingType && question.getDifficulty() == difficulty
                                    && GeneratedQuestionSemanticIdentity.from(question).filter(seen::add).isPresent()) {
                                acceptedCount++;
                                if (acceptedCount == neededCount) break;
                            }
                        }
                        log.info("Redistribution type={} accepted={} remaining={}",
                                missingType, acceptedCount, neededCount - acceptedCount);
                    }
                } catch (QuizGenerationCancelledException exception) {
                    throw exception;
                } catch (Exception e) {
                    GenerationWorkerContext.rethrowIfLost(e);
                    propagateProviderUsagePersistenceFailure(e);
                    if (ProviderDeadline.isExpired()) return;
                    throwIfJobCancelled(jobId);
                    log.warn("Redistribution failed for type {}", missingType);
                }
            }

            if (ProviderDeadline.isExpired()) return;
            throwIfJobCancelled(jobId);
            if (acceptedCount > 0) {
                log.info("Successfully redistributed {}/{} {} questions", 
                        acceptedCount, neededCount, missingType);
                updateJobStatusSafely(jobId, "Redistribution: Successfully added " + acceptedCount + "/" + neededCount + " " + missingType + " questions");
            } else {
                log.warn("Failed to redistribute any {} questions", missingType);
                updateJobStatusSafely(jobId, "Redistribution: Could not generate any " + missingType + " questions");
            }
        }
    }

    /**
     * Format a coverage summary for logging
     */
    private String formatCoverageSummary(
            Map<QuestionType, Integer> generated, 
            Map<QuestionType, Integer> requested) {
        
        List<String> summaryParts = new ArrayList<>();
        
        for (Map.Entry<QuestionType, Integer> entry : requested.entrySet()) {
            QuestionType type = entry.getKey();
            int requestedCount = entry.getValue();
            int generatedCount = generated.getOrDefault(type, 0);
            
            String coverage = String.format("%s: %d/%d", type, generatedCount, requestedCount);
            if (generatedCount >= requestedCount) {
                coverage += " ✓";
            } else if (generatedCount > 0) {
                coverage += " ⚠";
            } else {
                coverage += " ✗";
            }
            
            summaryParts.add(coverage);
        }
        
        return String.join(", ", summaryParts);
    }

    private GenerationCoverageSnapshot toCoverageSnapshot(GenerationCoveragePolicy.Decision coverage) {
        GenerationCoverageOutcome outcome = !coverage.successful()
                ? GenerationCoverageOutcome.FAILED_THRESHOLD
                : coverage.partial() ? GenerationCoverageOutcome.PARTIAL : GenerationCoverageOutcome.COMPLETE;
        List<GenerationCoverageSnapshot.TypeCoverage> types = coverage.expectedByType().entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.comparingInt(QuestionType::ordinal)))
                .map(entry -> new GenerationCoverageSnapshot.TypeCoverage(
                        entry.getKey(),
                        entry.getValue(),
                        coverage.acceptedByType().getOrDefault(entry.getKey(), 0),
                        coverage.missingByType().getOrDefault(entry.getKey(), 0)
                ))
                .toList();
        return new GenerationCoverageSnapshot(
                outcome,
                GenerationCoveragePolicy.SUCCESS_THRESHOLD_PERCENT,
                coverage.requestedTotal(),
                coverage.acceptedTotal(),
                coverage.requestedTotal() - coverage.acceptedTotal(),
                coverage.discardedTotal(),
                types
        );
    }

    @Override
    public void validateDocumentForGeneration(UUID documentId, String username) {
        Document document = documentRepository.findByIdWithChunksAndUser(documentId)
                .orElseThrow(() -> new DocumentNotFoundException("Document not found: " + documentId));

        // Check if document belongs to user
        if (!document.getUploadedBy().getUsername().equals(username)) {
            throw new IllegalArgumentException("User not authorized to access this document");
        }

        // Check if document is processed
        if (document.getStatus() != Document.DocumentStatus.PROCESSED) {
            throw new IllegalArgumentException("Document must be processed before generating quiz");
        }

        // Check if document has chunks
        if (document.getChunks() == null || document.getChunks().isEmpty()) {
            throw new IllegalArgumentException("Document has no chunks available for quiz generation");
        }

        log.debug("Document {} validated for quiz generation", documentId);
    }

    @Override
    public int calculateEstimatedGenerationTime(int totalChunks, Map<QuestionType, Integer> questionsPerType) {
        // Base time per chunk (AI API call + processing)
        int baseTimePerChunk = 30; // seconds

        // Additional time per question type
        int timePerQuestionType = 10; // seconds

        // Estimate: base time per chunk + additional time for question types
        int estimatedTime = (totalChunks * baseTimePerChunk) + (questionsPerType.size() * timePerQuestionType);

        // Add buffer for network latency and processing
        estimatedTime = (int) (estimatedTime * 1.2);

        return estimatedTime;
    }

    @Override
    public int calculateTotalChunks(UUID documentId, GenerateQuizFromDocumentRequest request) {
        try {
            log.debug("Calculating total chunks for document: {} with scope: {}", documentId, request.quizScope());
            
            Document document = documentRepository.findByIdWithChunks(documentId)
                    .orElseThrow(() -> new DocumentNotFoundException("Document not found: " + documentId));

            log.debug("Document {} status: {}, chunks: {}", documentId, document.getStatus(), 
                    document.getChunks() != null ? document.getChunks().size() : "null");

            List<DocumentChunk> chunks = getChunksForScope(document, request);
            log.debug("Found {} chunks for document: {} with scope: {}", chunks.size(), documentId, request.quizScope());
            
            if (chunks.isEmpty()) {
                log.warn("No chunks found for document: {} with scope: {}", documentId, request.quizScope());
                // Return 1 as default to prevent "Total chunks must be positive" error
                return 1;
            }
            
            return chunks.size();
        } catch (Exception e) {
            GenerationWorkerContext.rethrowIfLost(e);
            log.error("Error calculating total chunks for document: {}", documentId);
            // Return a reasonable default if calculation fails
            return 1;
        }
    }

    /**
     * Create a new generation job and store request data
     */
        public QuizGenerationJob createGenerationJob(UUID documentId, String username, GenerateQuizFromDocumentRequest request) {
        // Input validation
        if (username == null) {
            throw new IllegalArgumentException("Username cannot be null");
        }
        if (request == null) {
            throw new IllegalArgumentException("Request cannot be null");
        }
        
        try {
            // Serialize request data to JSON
            String requestData = objectMapper.writeValueAsString(request);
            
            // Get user by username
            User user = userRepository.findByUsername(username)
                    .orElseThrow(() -> new ResourceNotFoundException("User not found: " + username));
            
            // Create job entity
            QuizGenerationJob job = new QuizGenerationJob();
            job.setUser(user);
            job.setDocumentId(documentId);
            job.setStatus(GenerationStatus.PENDING);
            job.setRequestData(requestData);

            // Calculate estimated completion time
            Document document = documentRepository.findByIdWithChunksAndUser(documentId)
                    .orElseThrow(() -> new DocumentNotFoundException("Document not found: " + documentId));

            List<DocumentChunk> chunks = getChunksForScope(document, request);
            int estimatedSeconds = calculateEstimatedGenerationTime(chunks.size(), request.questionsPerType());
            job.setEstimatedCompletion(LocalDateTime.now().plusSeconds(estimatedSeconds));

            // Save job
            return jobRepository.save(job);

        } catch (JsonProcessingException e) {
            log.error("Failed to serialize request data for job creation");
            throw new AiServiceException("Failed to create generation job", e);
        }
    }

    /**
     * Get job by ID with user authorization
     */
    public QuizGenerationJob getJobByIdAndUsername(UUID jobId, String username) {
        // Input validation
        if (jobId == null) {
            throw new IllegalArgumentException("Job ID cannot be null");
        }
        if (username == null) {
            throw new IllegalArgumentException("Username cannot be null");
        }
        if (username.trim().isEmpty()) {
            throw new IllegalArgumentException("Username cannot be empty");
        }
        
        return jobRepository.findById(jobId)
                .filter(job -> job.getUser().getUsername().equals(username))
                .orElseThrow(() -> new ResourceNotFoundException("Generation job not found or access denied"));
    }

    /**
     * Update job progress in database
     */
    public void updateJobProgress(UUID jobId, int processedChunks, String currentChunk) {
        GenerationWorkerContext.runWrite(jobId, () -> {
            // Input validation
            if (jobId == null) {
                throw new IllegalArgumentException("Job ID cannot be null");
            }
            if (processedChunks < 0) {
                throw new IllegalArgumentException("Processed chunks cannot be negative");
            }
            if (currentChunk == null) {
                throw new IllegalArgumentException("Current chunk cannot be null");
            }
            if (currentChunk.trim().isEmpty()) {
                throw new IllegalArgumentException("Current chunk cannot be empty");
            }

            QuizGenerationJob job = jobRepository.findById(jobId)
                    .orElseThrow(() -> new ResourceNotFoundException("Quiz generation job not found with ID: " + jobId));

            if (job.isTerminal()) {
                return;
            }
            job.updateProgress(processedChunks, currentChunk);
            jobRepository.save(job);

        });
    }

         /**
      * Update job status safely, ensuring transaction integrity
      */
     private void updateJobStatusSafely(UUID jobId, String statusMessage) {
        GenerationWorkerContext.runWrite(jobId, () -> {
             if (jobId == null) {
                 // When called from public interface without jobId, just log
                 log.debug("Job status update (no jobId): {}", statusMessage);
                 return;
             }

             try {
                 QuizGenerationJob job = jobRepository.findById(jobId)
                         .orElse(null);
                 if (job != null && !job.isTerminal()) {
                     job.updateProgress(job.getProcessedChunks(), statusMessage);
                     jobRepository.save(job);
                 }
             } catch (Exception e) {
                 GenerationWorkerContext.rethrowIfLost(e);
                 log.error("Failed to update job status for job {}: {}", jobId, statusMessage);
             }

        });
    }

     /**
      * Update job task progress safely using atomic repository update.
      * This performs a single atomic UPDATE without loading the entity.
      * Uses TransactionTemplate to avoid self-invocation issues.
      */
     public void updateJobTaskProgressSafely(UUID jobId, int completedDelta, String statusMessage) {
        GenerationWorkerContext.runWrite(jobId, () -> {
             if (jobId == null) {
                 return;
             }

             try {
                 transactionTemplate.executeWithoutResult(status -> {
                     int updated = jobRepository.incrementCompletedTasks(jobId, completedDelta, statusMessage);
                     if (updated == 0) {
                         log.debug("Task progress was not updated for job {} because it is terminal, missing, or the increment is invalid",
                                 jobId);
                     } else {
                         log.debug("Updated task progress for job {}: +{} tasks, status: {}",
                                 jobId, completedDelta, statusMessage);
                     }
                 });
             } catch (Exception e) {
                 GenerationWorkerContext.rethrowIfLost(e);
                 log.error("Failed to update task progress for job {}: {}", jobId, statusMessage);
             }

        });
    }

     /**
     * Update chunk-level progress atomically. When task counters exist, they remain authoritative
     * for the percentage, preventing stale entity saves from overwriting atomic task increments.
      * Uses TransactionTemplate to avoid self-invocation issues.
      */
     public void updateJobChunkProgressSafely(UUID jobId, int processedChunks, String statusMessage) {
        GenerationWorkerContext.runWrite(jobId, () -> {
             if (jobId == null) {
                 return;
             }

             try {
                 transactionTemplate.executeWithoutResult(status -> {
                     int updated = jobRepository.updateProcessedChunksAndStatus(jobId, processedChunks, statusMessage);
                     if (updated == 0) {
                         log.debug("Chunk progress was not updated for job {} because it is terminal, missing, or the counter is invalid",
                                 jobId);
                     }
                 });
             } catch (Exception e) {
                 GenerationWorkerContext.rethrowIfLost(e);
                 log.error("Failed to update chunk progress for job {}: {}", jobId, statusMessage);
             }

        });
    }

    /**
     * Get chunks based on the quiz scope
     */
    private List<DocumentChunk> getChunksForScope(Document document, GenerateQuizFromDocumentRequest request) {
        List<DocumentChunk> allChunks = document.getChunks();
        log.debug("Document {} has {} total chunks", document.getId(), allChunks != null ? allChunks.size() : 0);

        if (request.quizScope() == null || request.quizScope() == QuizScope.ENTIRE_DOCUMENT) {
            log.debug("Using entire document scope, returning all {} chunks", allChunks != null ? allChunks.size() : 0);
            return allChunks != null ? allChunks : new ArrayList<>();
        }

        switch (request.quizScope()) {
            case SPECIFIC_CHUNKS:
                if (request.chunkIndices() == null || request.chunkIndices().isEmpty()) {
                    throw new IllegalArgumentException("Chunk indices must be specified for SPECIFIC_CHUNKS scope");
                }
                assert allChunks != null;
                List<DocumentChunk> specificChunks = allChunks.stream()
                        .filter(chunk -> request.chunkIndices().contains(chunk.getChunkIndex()))
                        .collect(Collectors.toList());
                log.debug("Filtered to {} specific chunks for indices: {}", specificChunks.size(), request.chunkIndices());
                return specificChunks;

            case SPECIFIC_CHAPTER:
                assert allChunks != null;
                return allChunks.stream()
                        .filter(chunk1 -> matchesChapter(chunk1, request.chapterTitle(), request.chapterNumber()))
                        .collect(Collectors.toList());

            case SPECIFIC_SECTION:
                List<DocumentChunk> sectionChunks = allChunks.stream()
                        .filter(chunk -> matchesSection(chunk, request.chapterTitle(), request.chapterNumber()))
                        .collect(Collectors.toList());
                log.debug("Filtered to {} chunks for requested section", sectionChunks.size());
                return sectionChunks;

            default:
                log.debug("Using default scope, returning all {} chunks", allChunks != null ? allChunks.size() : 0);
                return allChunks != null ? allChunks : new ArrayList<>();
        }
    }

    private boolean matchesChapter(DocumentChunk chunk, String chapterTitle, Integer chapterNumber) {
        if (chapterTitle != null && chunk.getChapterTitle() != null) {
            return chunk.getChapterTitle().equalsIgnoreCase(chapterTitle);
        }
        if (chapterNumber != null && chunk.getChapterNumber() != null) {
            return chunk.getChapterNumber().equals(chapterNumber);
        }
        return false;
    }

    private boolean matchesSection(DocumentChunk chunk, String sectionTitle, Integer sectionNumber) {
        if (sectionTitle != null && chunk.getSectionTitle() != null) {
            return chunk.getSectionTitle().equalsIgnoreCase(sectionTitle);
        }
        if (sectionNumber != null && chunk.getSectionNumber() != null) {
            return chunk.getSectionNumber().equals(sectionNumber);
        }
        return false;
    }

    /**
     * Get generation progress for a job
     */
    public GenerationProgress getProgress(UUID jobId) {
        return generationProgress.get(jobId);
    }

    /**
     * Inner class to track generation progress
     */
    public static class GenerationProgress {
        private final AtomicInteger processedChunks = new AtomicInteger(0);
        private final AtomicInteger completedTasks = new AtomicInteger(0);
        @Setter
        @Getter
        private int totalChunks;
        @Setter
        @Getter
        private int totalTasks;
        @Setter
        @Getter
        private boolean completed = false;
        @Setter
        @Getter
        private List<Question> generatedQuestions = new ArrayList<>();
        @Getter
        private List<String> errors = new ArrayList<>();
        @Getter
        private final Instant startTime = Instant.now();

        public void incrementProcessedChunks() {
            processedChunks.incrementAndGet();
        }

        public void incrementCompletedTasks() {
            completedTasks.incrementAndGet();
        }

        public void addError(String error) {
            errors.add(error);
        }

        public double getProgressPercentage() {
            // Prefer task counters when available
            if (totalTasks > 0) {
                return QuizGenerationJob.calculateActiveProgressPercentage(completedTasks.get(), totalTasks);
            }
            // Fall back to chunk counters
            return QuizGenerationJob.calculateActiveProgressPercentage(processedChunks.get(), totalChunks);
        }

        public Duration getElapsedTime() {
            return Duration.between(startTime, Instant.now());
        }

        // Getters
        public int getProcessedChunks() {
            return processedChunks.get();
        }

        public int getCompletedTasks() {
            return completedTasks.get();
        }
    }

    /**
     * Check if the exception is a rate limit error (429)
     */
    public boolean isRateLimitError(Exception e) {
        String message = e.getMessage();
        if (message == null) {
            return false;
        }
        
        // Check for common rate limit indicators
        return message.contains("429") || 
               message.contains("rate limit") || 
               message.contains("rate_limit_exceeded") ||
               message.contains("Too Many Requests") ||
               message.contains("TPM") ||
               message.contains("RPM");
    }

    /**
     * Calculate exponential backoff delay with jitter
     * Uses configuration values for base delay, max delay, and jitter factor
     */
    public long calculateBackoffDelay(int retryCount) {
        // Exponential backoff: 2^retryCount * baseDelay
        long exponentialDelay = rateLimitConfig.getBaseDelayMs() * (long) Math.pow(2, retryCount);
        
        // Add jitter to prevent thundering herd
        double jitterRange = rateLimitConfig.getJitterFactor();
        double jitter = (1.0 - jitterRange) + (Math.random() * 2 * jitterRange);
        
        long delayWithJitter = (long) (exponentialDelay * jitter);
        
        // Cap at maximum delay
        return Math.min(delayWithJitter, rateLimitConfig.getMaxDelayMs());
    }

    /**
     * Sleep for the specified delay during rate limiting
     * This method can be overridden in tests to avoid actual sleeping
     */
    protected void sleepForRateLimit(long delayMs) {
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new AiServiceException("Interrupted while waiting for rate limit", ie);
        }
    }

    /**
     * Update job status to PROCESSING in a short transaction
     */
    public QuizGenerationJob updateJobStatusToProcessing(UUID jobId) {
        return GenerationWorkerContext.write(jobId, () -> {
            return transactionTemplate.execute(status -> {
                QuizGenerationJob job = jobRepository.findById(jobId)
                        .orElseThrow(() -> new ResourceNotFoundException("Generation job not found: " + jobId));

                if (job.getStatus() == GenerationStatus.CANCELLED) {
                    throw new QuizGenerationCancelledException();
                }
                if (job.isTerminal()) {
                    throw new AiServiceException(
                            "Generation job is already terminal: " + job.getStatus());
                }

                // Initialize lazy relationships we will need outside the transaction
                job.getUser().getId();
                job.getUser().getUsername();

                job.setStatus(GenerationStatus.PROCESSING);
                return jobRepository.save(job);
            });

        });
    }

    /**
     * Update job total chunks in a short transaction
     */
    public void updateJobTotalChunks(UUID jobId, int totalChunks) {
        GenerationWorkerContext.runWrite(jobId, () -> {
            transactionTemplate.executeWithoutResult(status -> {
                QuizGenerationJob job = jobRepository.findById(jobId)
                        .orElseThrow(() -> new ResourceNotFoundException("Generation job not found: " + jobId));
                if (job.isTerminal()) {
                    return;
                }
                job.setTotalChunks(totalChunks);
                jobRepository.save(job);
            });

        });
    }

    /**
     * Update job total chunks and total tasks in a short transaction
     */
    public void updateJobTotalChunksAndTasks(UUID jobId, int totalChunks, int totalTasks) {
        GenerationWorkerContext.runWrite(jobId, () -> {
            transactionTemplate.executeWithoutResult(status -> {
                QuizGenerationJob job = jobRepository.findById(jobId)
                        .orElseThrow(() -> new ResourceNotFoundException("Generation job not found: " + jobId));
                if (job.isTerminal()) {
                    return;
                }
                job.setTotalChunks(totalChunks);
                job.setTotalTasks(totalTasks);
                jobRepository.save(job);
            });

        });
    }

    /**
     * Compute total tasks for a generation job.
     * Total tasks = number of chunks × number of requested question types (with count > 0)
     * Package-private for testing.
     */
    int computeTotalTasks(int chunkCount, Map<QuestionType, Integer> questionsPerType) {
        if (questionsPerType == null || questionsPerType.isEmpty()) {
            return chunkCount; // Default: one task per chunk
        }
        
        // Count how many question types are requested (with count > 0)
        long requestedTypes = questionsPerType.values().stream()
                .filter(count -> count != null && count > 0)
                .count();
        
        return chunkCount * (int) requestedTypes;
    }

    /**
     * Check if a job has been cancelled.
     * Used for cooperative cancellation - the generator checks this before each LLM call
     * and stops processing if the job is cancelled.
     */
    private boolean isJobCancelled(UUID jobId) {
        if (jobId == null) {
            return false;
        }
        
        try {
            Optional<QuizGenerationJob> job = jobRepository.findById(jobId);
            if (job.isEmpty()) {
                return false;
            }
            
            return job.get().getStatus() == GenerationStatus.CANCELLED;
        } catch (Exception e) {
            GenerationWorkerContext.rethrowIfLost(e);
            log.error("Error checking cancellation status for job {}", jobId);
            return false; // On error, continue processing rather than aborting
        }
    }

    private void throwIfJobCancelled(UUID jobId) {
        if (jobId != null) GenerationWorkerContext.check(jobId);
        if (isJobCancelled(jobId)) {
            throw new QuizGenerationCancelledException();
        }
    }

    private void finishCancelledGeneration(UUID jobId) {
        generationProgress.remove(jobId);
        log.info("Generation worker stopped because cancellation won for job {}", jobId);
    }

    private void cancelIncompleteChunkFutures(List<? extends CompletableFuture<?>> chunkFutures) {
        int cancelledCount = 0;
        for (CompletableFuture<?> chunkFuture : chunkFutures) {
            if (!chunkFuture.isDone() && chunkFuture.cancel(false)) {
                cancelledCount++;
            }
        }
        if (cancelledCount > 0) {
            log.debug("Cancelled {} incomplete chunk tasks after generation cancellation", cancelledCount);
        }
    }

    private void propagateGenerationCancellation(Throwable failure) {
        GenerationWorkerContext.rethrowIfLost(failure);
        Throwable current = failure;
        while (current != null) {
            if (current instanceof QuizGenerationCancelledException cancellation) {
                throw cancellation;
            }
            current = current.getCause();
        }
    }

    private boolean containsFutureCancellation(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof CancellationException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private final class ChunkFutureCancellationGroup {

        private final UUID jobId;
        private final Object monitor = new Object();
        private final List<CompletableFuture<?>> trackedFutures = new ArrayList<>();
        private boolean cancellationObserved;

        private ChunkFutureCancellationGroup(UUID jobId) {
            this.jobId = jobId;
        }

        private void track(CompletableFuture<?> future) {
            Objects.requireNonNull(future, "Chunk future is required");
            boolean cancelImmediately;
            synchronized (monitor) {
                trackedFutures.add(future);
                cancelImmediately = cancellationObserved;
            }

            future.whenComplete((ignored, failure) -> {
                if (hasGenerationCancellation(failure)
                        || (future.isCancelled()
                            && (isCancellationObserved() || isJobCancelled(jobId)))) {
                    cancelIncomplete();
                }
            });

            if (cancelImmediately && !future.isDone()) {
                future.cancel(false);
            }
        }

        private boolean isCancellationObserved() {
            synchronized (monitor) {
                return cancellationObserved;
            }
        }

        private void cancelIncomplete() {
            List<CompletableFuture<?>> snapshot;
            synchronized (monitor) {
                if (cancellationObserved) {
                    return;
                }
                cancellationObserved = true;
                snapshot = List.copyOf(trackedFutures);
            }
            cancelIncompleteChunkFutures(snapshot);
        }

        private boolean hasGenerationCancellation(Throwable failure) {
            Throwable current = failure;
            while (current != null) {
                if (current instanceof QuizGenerationCancelledException) {
                    return true;
                }
                current = current.getCause();
            }
            return false;
        }
    }

    /**
     * Record that AI calls have started for this job (for billing on cancel).
     * This is idempotent - only sets the flag and timestamp on the first call.
     * Uses TransactionTemplate to avoid self-invocation issues.
     */
    public void recordAiCallStarted(UUID jobId) {
        GenerationWorkerContext.runWrite(jobId, () -> {
            if (jobId == null) {
                return;
            }

            try {
                transactionTemplate.executeWithoutResult(status -> {
                    QuizGenerationJob job = jobRepository.findById(jobId).orElse(null);
                    if (job != null && !job.isTerminal()) {
                        if (!Boolean.TRUE.equals(job.getHasStartedAiCalls())) {
                            job.setHasStartedAiCalls(true);
                            job.setFirstAiCallAt(java.time.LocalDateTime.now());
                        }
                        if (job.getBillingReservationId() != null
                                && job.getBillingState() == BillingState.RESERVED) {
                            var renewedReservation = internalBillingService.renewReservationLease(
                                    job.getUser().getId(),
                                    job.getBillingReservationId(),
                                    jobId
                            );
                            job.setReservationExpiresAt(renewedReservation.expiresAt());
                        }
                        jobRepository.save(job);
                        log.debug("Recorded AI call and refreshed reservation lease for job {}", jobId);
                    }
                });
            } catch (Exception e) {
                GenerationWorkerContext.rethrowIfLost(e);
                log.error("Error recording AI call start for job {}", jobId);
                // Don't fail the generation if tracking fails
            }

        });
    }

    void recordProviderUsage(UUID jobId, ProviderUsageObservation usage) {
        try {
            switch (usage.state()) {
                case STARTED -> {
                    GenerationWorkerContext.check(jobId);
                    providerUsageService.recordStarted(jobId, usage.providerAttemptId());
                    GenerationWorkerContext.check(jobId);
                }
                case REPORTED -> providerUsageService.recordReported(
                        jobId, usage.providerAttemptId(), usage.providerLlmTokens());
                case MISSING -> providerUsageService.recordMissing(jobId, usage.providerAttemptId());
                case FAILED -> providerUsageService.recordFailed(jobId, usage.providerAttemptId());
            }
        } catch (RuntimeException exception) {
            throw new ProviderUsagePersistenceException(
                    "Provider usage could not be persisted for generation job " + jobId,
                    exception
            );
        }
    }

    private void propagateProviderUsagePersistenceFailure(Throwable failure) {
        GenerationWorkerContext.rethrowIfLost(failure);
        Throwable current = failure;
        while (current != null) {
            if (current instanceof ProviderUsagePersistenceException persistenceFailure) {
                throw persistenceFailure;
            }
            current = current.getCause();
        }
    }
}
