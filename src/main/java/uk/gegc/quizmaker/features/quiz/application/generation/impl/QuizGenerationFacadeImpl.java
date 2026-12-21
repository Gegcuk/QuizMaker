package uk.gegc.quizmaker.features.quiz.application.generation.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import uk.gegc.quizmaker.features.ai.application.AiQuizGenerationService;
import uk.gegc.quizmaker.features.billing.api.dto.EstimationDto;
import uk.gegc.quizmaker.features.billing.api.dto.ReservationDto;
import uk.gegc.quizmaker.features.billing.application.BillingService;
import uk.gegc.quizmaker.features.billing.application.EstimationService;
import uk.gegc.quizmaker.features.billing.application.GenerationTariff;
import uk.gegc.quizmaker.features.billing.application.GenerationTariffService;
import uk.gegc.quizmaker.features.billing.application.InternalBillingService;
import uk.gegc.quizmaker.features.billing.domain.exception.InsufficientTokensException;
import uk.gegc.quizmaker.features.billing.domain.exception.InvalidJobStateForCommitException;
import uk.gegc.quizmaker.features.billing.domain.exception.IdempotencyConflictException;
import uk.gegc.quizmaker.features.billing.domain.model.ReservationState;
import uk.gegc.quizmaker.features.category.domain.model.Category;
import uk.gegc.quizmaker.features.document.api.dto.DocumentDto;
import uk.gegc.quizmaker.features.document.application.DocumentProcessingService;
import uk.gegc.quizmaker.features.question.domain.model.Question;
import uk.gegc.quizmaker.features.quiz.api.dto.GenerateQuizFromDocumentRequest;
import uk.gegc.quizmaker.features.quiz.api.dto.GenerateQuizFromTextRequest;
import uk.gegc.quizmaker.features.quiz.api.dto.GenerateQuizFromUploadRequest;
import uk.gegc.quizmaker.features.quiz.api.dto.QuizGenerationResponse;
import uk.gegc.quizmaker.features.quiz.api.dto.QuizGenerationStatus;
import uk.gegc.quizmaker.features.quiz.application.QuizGenerationJobService;
import uk.gegc.quizmaker.features.quiz.application.generation.GenerationWorkService;
import uk.gegc.quizmaker.features.quiz.application.generation.QuizAssemblyService;
import uk.gegc.quizmaker.features.quiz.application.generation.GeneratedQuizCheckpoint;
import uk.gegc.quizmaker.features.quiz.application.generation.QuizGenerationCheckpointException;
import uk.gegc.quizmaker.features.quiz.application.generation.QuizGenerationCheckpointService;
import uk.gegc.quizmaker.features.quiz.application.generation.QuizGenerationFinalizationClaim;
import uk.gegc.quizmaker.features.quiz.application.generation.QuizGenerationFacade;
import uk.gegc.quizmaker.features.quiz.application.generation.QuizGenerationIdempotencyService;
import uk.gegc.quizmaker.features.quiz.application.generation.QuizGenerationRequestCanonicalizer;
import uk.gegc.quizmaker.features.quiz.application.generation.QuizGenerationStartAllowance;
import uk.gegc.quizmaker.features.quiz.domain.events.QuizGenerationRequestedEvent;
import uk.gegc.quizmaker.features.quiz.domain.model.BillingState;
import uk.gegc.quizmaker.features.quiz.domain.model.GenerationStatus;
import uk.gegc.quizmaker.features.quiz.domain.model.GenerationOperationType;
import uk.gegc.quizmaker.features.quiz.domain.model.Quiz;
import uk.gegc.quizmaker.features.quiz.domain.model.GenerationFailureMessages;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizGenerationJob;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizGenerationFinalizationState;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizGenerationOperation;
import uk.gegc.quizmaker.features.quiz.config.QuizJobProperties;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizGenerationJobRepository;
import uk.gegc.quizmaker.features.quiz.domain.exception.GenerationOperationInProgressException;
import uk.gegc.quizmaker.features.quiz.domain.exception.GenerationOperationInconsistentException;
import uk.gegc.quizmaker.features.quiz.domain.exception.GenerationJobAlreadyActiveException;
import uk.gegc.quizmaker.features.quiz.domain.exception.GenerationStartAllowanceUnavailableException;
import uk.gegc.quizmaker.features.tag.domain.model.Tag;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.config.FeatureFlags;
import uk.gegc.quizmaker.shared.exception.DocumentProcessingCapacityExceededException;
import uk.gegc.quizmaker.shared.exception.DocumentNotFoundException;
import uk.gegc.quizmaker.shared.exception.DocumentResourceLimitException;
import uk.gegc.quizmaker.shared.exception.DocumentTypeMismatchException;
import uk.gegc.quizmaker.shared.exception.DocumentUploadLimitExceededException;
import uk.gegc.quizmaker.shared.exception.ResourceNotFoundException;
import uk.gegc.quizmaker.shared.exception.RateLimitExceededException;
import uk.gegc.quizmaker.shared.exception.UserNotAuthorizedException;
import uk.gegc.quizmaker.shared.exception.ValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class QuizGenerationFacadeImpl implements QuizGenerationFacade {

    private static final ObjectMapper objectMapper = new ObjectMapper();
    private static final String ACTIVE_JOB_CONSTRAINT = "idx_quiz_generation_jobs_one_active_per_user";

    private final UserRepository userRepository;
    private final QuizGenerationJobRepository jobRepository;
    private final QuizGenerationJobService jobService;
    private final AiQuizGenerationService aiQuizGenerationService;
    private final DocumentProcessingService documentProcessingService;
    private final BillingService billingService;
    private final InternalBillingService internalBillingService;
    private final EstimationService estimationService;
    private final GenerationTariffService generationTariffService;
    private final FeatureFlags featureFlags;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final TransactionTemplate transactionTemplate;
    private final QuizAssemblyService quizAssemblyService;
    private final QuizGenerationIdempotencyService idempotencyService;
    private final QuizGenerationRequestCanonicalizer requestCanonicalizer;
    private final QuizJobProperties quizJobProperties;
    private final QuizGenerationCheckpointService checkpointService;
    private final GenerationWorkService generationWorkService;
    private final QuizGenerationStartAllowance startAllowance;

    @Override
    public QuizGenerationResponse generateQuizFromDocument(String username, GenerateQuizFromDocumentRequest request) {
        return generateQuizFromDocument(username, request, null);
    }

    @Override
    public QuizGenerationResponse generateQuizFromDocument(
            String username,
            GenerateQuizFromDocumentRequest request,
            String idempotencyKey
    ) {
        return startQuizGeneration(username, request, idempotencyKey);
    }

    @Override
    public QuizGenerationResponse generateQuizFromUpload(String username, MultipartFile file, GenerateQuizFromUploadRequest request) {
        return generateQuizFromUpload(username, file, request, null);
    }

    @Override
    public QuizGenerationResponse generateQuizFromUpload(
            String username,
            MultipartFile file,
            GenerateQuizFromUploadRequest request,
            String idempotencyKey
    ) {
        User user = findUser(username);
        QuizGenerationOperation operation = claimOperation(
                user,
                GenerationOperationType.UPLOAD,
                idempotencyKey,
                requestCanonicalizer.forUpload(request, file)
        );
        if (operation.hasStartedJob()) {
            return existingGenerationResponse(user, operation);
        }

        try {
            SourceResolution source = resolveOrProcessUploadSource(user, file, request, operation);
            if (source.replayResponse() != null) {
                return source.replayResponse();
            }
            return startQuizGenerationForOperation(
                    user,
                    request.toGenerateQuizFromDocumentRequest(source.documentId()),
                    operation.getId()
            );
        } catch (InsufficientTokensException e) {
            throw e;
        } catch (IdempotencyConflictException | GenerationOperationInProgressException | GenerationOperationInconsistentException
                 | RateLimitExceededException | GenerationStartAllowanceUnavailableException | GenerationJobAlreadyActiveException
                 | DocumentNotFoundException | UserNotAuthorizedException e) {
            throw e;
        } catch (DocumentUploadLimitExceededException
                 | DocumentTypeMismatchException
                 | DocumentResourceLimitException
                 | DocumentProcessingCapacityExceededException e) {
            throw e;
        } catch (Exception e) {
            log.error("Failed to start quiz generation from upload");
            throw new RuntimeException("Failed to generate quiz from upload");
        }
    }

    @Override
    public QuizGenerationResponse generateQuizFromText(String username, GenerateQuizFromTextRequest request) {
        return generateQuizFromText(username, request, null);
    }

    @Override
    public QuizGenerationResponse generateQuizFromText(
            String username,
            GenerateQuizFromTextRequest request,
            String idempotencyKey
    ) {
        User user = findUser(username);
        QuizGenerationOperation operation = claimOperation(
                user,
                GenerationOperationType.TEXT,
                idempotencyKey,
                requestCanonicalizer.forText(request)
        );
        if (operation.hasStartedJob()) {
            return existingGenerationResponse(user, operation);
        }

        try {
            log.info("Starting quiz generation from text, text length: {}", request.text().length());
            SourceResolution source = resolveOrProcessTextSource(user, request, operation);
            if (source.replayResponse() != null) {
                return source.replayResponse();
            }
            return startQuizGenerationForOperation(
                    user,
                    request.toGenerateQuizFromDocumentRequest(source.documentId()),
                    operation.getId()
            );
        } catch (InsufficientTokensException e) {
            throw e;
        } catch (IdempotencyConflictException | GenerationOperationInProgressException | GenerationOperationInconsistentException
                 | RateLimitExceededException | GenerationStartAllowanceUnavailableException | GenerationJobAlreadyActiveException
                 | DocumentNotFoundException | UserNotAuthorizedException e) {
            throw e;
        } catch (Exception e) {
            log.error("Failed to start quiz generation from text");
            throw new RuntimeException("Failed to generate quiz from text");
        }
    }

    @Override
    public DocumentDto processDocumentCompletely(String username, MultipartFile file, GenerateQuizFromUploadRequest request) {
        log.info("Starting document processing for generation");
        DocumentDto document = documentProcessingService.uploadAndProcessDocument(
                username,
                file,
                request.toProcessDocumentRequest()
        );
        log.info("Document processed successfully: {} with {} chunks", document.getId(), document.getTotalChunks());
        return document;
    }

    @Override
    @Transactional(readOnly = true)
    public void verifyDocumentChunks(UUID documentId, GenerateQuizFromUploadRequest request) {
        log.info("Verifying document chunks for document: {}", documentId);
        int totalChunks = aiQuizGenerationService.calculateTotalChunks(documentId, request.toGenerateQuizFromDocumentRequest(documentId));
        if (totalChunks <= 0) {
            throw new IllegalStateException("Generation chunk estimate must be positive");
        }
        log.info("Document verification successful: {} chunks available", totalChunks);
    }

    @Override
    @Transactional(readOnly = true)
    public void verifyDocumentChunks(UUID documentId, GenerateQuizFromTextRequest request) {
        log.info("Verifying document chunks for document: {}", documentId);
        int totalChunks = aiQuizGenerationService.calculateTotalChunks(documentId, request.toGenerateQuizFromDocumentRequest(documentId));
        if (totalChunks <= 0) {
            throw new IllegalStateException("Generation chunk estimate must be positive");
        }
        log.info("Document verification successful: {} chunks available", totalChunks);
    }

    @Override
    @Transactional
    public DocumentDto processTextAsDocument(String username, GenerateQuizFromTextRequest request) {
        try {
            log.info("Starting text processing for generation");
            byte[] textBytes = request.text().getBytes(StandardCharsets.UTF_8);
            String filename = "text-input.txt";
            DocumentDto document = documentProcessingService.uploadAndProcessDocument(
                    username,
                    textBytes,
                    filename,
                    request.toProcessDocumentRequest()
            );
            log.info("Text processed successfully: {} with {} chunks", document.getId(), document.getTotalChunks());
            return document;
        } catch (Exception e) {
            throw new RuntimeException("Failed to process text as document", e);
        }
    }

    @Override
    public QuizGenerationResponse startQuizGeneration(String username, GenerateQuizFromDocumentRequest request) {
        return startQuizGeneration(username, request, null);
    }

    @Override
    public QuizGenerationResponse startQuizGeneration(
            String username,
            GenerateQuizFromDocumentRequest request,
            String idempotencyKey
    ) {
        User user = findUser(username);
        QuizGenerationOperation operation = claimOperation(
                user,
                GenerationOperationType.DOCUMENT,
                idempotencyKey,
                requestCanonicalizer.forDocument(request)
        );
        if (operation.hasStartedJob()) {
            return existingGenerationResponse(user, operation);
        }
        return startQuizGenerationForOperation(user, request, operation.getId());
    }

    private QuizGenerationResponse startQuizGenerationForOperation(
            User user,
            GenerateQuizFromDocumentRequest request,
            UUID operationId
    ) {
        try {
            return acceptGenerationOperation(user, request, operationId);
        } catch (DataIntegrityViolationException failure) {
            // Hibernate can defer the insert to work enrollment or the transaction flush.
            if (isActiveJobConstraint(failure)) {
                throw new GenerationJobAlreadyActiveException();
            }
            throw failure;
        }
    }

    private QuizGenerationResponse acceptGenerationOperation(
            User user,
            GenerateQuizFromDocumentRequest request,
            UUID operationId
    ) {
        String ownerUsername = user.getUsername();
        return transactionTemplate.execute(status -> {
            QuizGenerationOperation operation = idempotencyService.lockForGeneration(operationId, user.getId());
            if (operation.hasStartedJob()) {
                return existingGenerationResponse(user, operation);
            }

            try {
                // The operation is owned by this user; the source document must be as well.
                documentProcessingService.requireDocumentOwner(request.documentId(), ownerUsername);
                EstimationDto estimation = estimateQuizGeneration(operation, request);
                long estimatedTokens = estimation.estimatedBillingTokens();

                startAllowance.debit(user.getId(), operation.getOperationType());

                log.info("Estimated {} billing tokens for quiz generation", estimatedTokens);

                String reservationIdempotencyKey = "quiz-generation:reserve:" + operation.getId();

                ReservationDto reservation;
                try {
                    reservation = internalBillingService.reserve(
                            user.getId(), estimatedTokens, "quiz-generation", reservationIdempotencyKey);
                    log.info("Reserved {} tokens for quiz generation", estimatedTokens);
                } catch (InsufficientTokensException e) {
                    throw new InsufficientTokensException(
                            "Insufficient tokens to start quiz generation.",
                            e.getEstimatedTokens(), e.getAvailableTokens(), e.getShortfall(), e.getReservationTtl());
                }

                if (!user.getId().equals(reservation.userId()) || reservation.state() != ReservationState.ACTIVE) {
                    throw new GenerationOperationInconsistentException(
                            "The existing generation reservation is unavailable. Retry with a new Idempotency-Key.");
                }

                int totalChunks = aiQuizGenerationService.calculateTotalChunks(request.documentId(), request);
                int estimatedSeconds = aiQuizGenerationService.calculateEstimatedGenerationTime(
                        totalChunks, request.questionsPerType());

                QuizGenerationJob job;
                try {
                    job = jobService.createJob(user, request.documentId(),
                            objectMapper.writeValueAsString(request), totalChunks, estimatedSeconds);
                } catch (DataIntegrityViolationException e) {
                    log.warn("Job creation failed due to constraint violation; checking for stale job");
                    if (isActiveJobConstraint(e)) {
                        Optional<QuizGenerationJob> staleCancelled = jobService.findAndCancelStaleJobForUser(ownerUsername);
                        if (staleCancelled.isPresent()) {
                            log.info("Auto-cancelled stale job {}, retrying job creation", staleCancelled.get().getId());
                            try {
                                job = jobService.createJob(user, request.documentId(),
                                        objectMapper.writeValueAsString(request), totalChunks, estimatedSeconds);
                                log.info("Successfully created job after auto-cancelling stale job");
                            } catch (Exception retryFailure) {
                                if (retryFailure instanceof DataIntegrityViolationException integrity
                                        && isActiveJobConstraint(integrity)) {
                                    throw new GenerationJobAlreadyActiveException();
                                }
                                log.error("Retry of job creation failed after auto-cancel");
                                throw new ValidationException("User already has an active generation job. Please try again.");
                            }
                        } else {
                            log.info("No stale job found; user has a legitimately active job");
                            throw new GenerationJobAlreadyActiveException();
                        }
                    } else {
                        throw e;
                    }
                }

                job.setBillingReservationId(reservation.id());
                job.setReservationExpiresAt(reservation.expiresAt());
                job.setBillingEstimatedTokens(estimatedTokens);
                job.setBillingState(BillingState.RESERVED);
                job.setInputPromptTokens(estimation.estimatedLlmTokens());
                job.setEstimationVersion("v1.0");
                captureGenerationTariff(job, estimation);
                job.setBillingIdempotencyKeys(objectMapper.writeValueAsString(Map.of("reserve", reservationIdempotencyKey)));
                jobRepository.save(job);
                internalBillingService.attachReservationToJob(user.getId(), reservation.id(), job.getId());
                idempotencyService.linkStartedGeneration(operation, job.getId(), reservation.id(), estimatedSeconds);

                log.info("Updated job {}, starting async generation", job.getId());

                generationWorkService.enroll(job);
                applicationEventPublisher.publishEvent(new QuizGenerationRequestedEvent(this, job.getId(), request));

                return QuizGenerationResponse.started(job.getId(), (long) estimatedSeconds);
            } catch (JsonProcessingException e) {
                throw new ValidationException("Failed to serialize request data");
            }
        });
    }

    private User findUser(String username) {
        return userRepository.findByUsername(username)
                .or(() -> userRepository.findByEmail(username))
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + username));
    }

    private void captureGenerationTariff(QuizGenerationJob job, EstimationDto estimation) {
        if (estimation.tariffVersion() == null
                || estimation.tariffVersion().isBlank()
                || estimation.billingBaseTokens() == null
                || estimation.billingTokensPerThousandCharacters() == null
                || estimation.quotedContentCharacters() == null
                || estimation.quotedQuestionTypeCount() == null) {
            log.warn("Generation quote for job {} has no tariff snapshot; preserving legacy settlement compatibility",
                    job.getId());
            return;
        }

        job.captureGenerationTariff(
                estimation.tariffVersion(),
                estimation.billingBaseTokens(),
                estimation.billingTokensPerThousandCharacters(),
                estimation.quotedContentCharacters(),
                estimation.quotedQuestionTypeCount()
        );
    }

    private EstimationDto estimateQuizGeneration(
            QuizGenerationOperation operation,
            GenerateQuizFromDocumentRequest request
    ) {
        EstimationDto currentEstimate = estimationService.estimateQuizGeneration(request.documentId(), request);
        if (!operation.hasGenerationTariffSnapshot()) {
            return currentEstimate;
        }
        if (currentEstimate.quotedContentCharacters() == null
                || currentEstimate.quotedQuestionTypeCount() == null) {
            throw new GenerationOperationInconsistentException(
                    "The generation tariff snapshot cannot be applied. Retry with a new Idempotency-Key.");
        }

        GenerationTariff tariff = generationTariffService.fromSnapshot(
                operation.getBillingTariffVersion(),
                operation.getBillingBaseTokens(),
                operation.getBillingTokensPerThousandCharacters()
        );
        long maximumBillingTokens = tariff.quoteForContent(
                currentEstimate.quotedContentCharacters(),
                currentEstimate.quotedQuestionTypeCount()
        );
        return new EstimationDto(
                currentEstimate.estimatedLlmTokens(),
                maximumBillingTokens,
                currentEstimate.approxCostCents(),
                currentEstimate.currency(),
                currentEstimate.estimate(),
                EstimationDto.createHumanizedEstimate(
                        maximumBillingTokens,
                        currentEstimate.quotedContentCharacters(),
                        currentEstimate.quotedQuestionTypeCount()
                ),
                currentEstimate.estimationId(),
                tariff.version(),
                tariff.baseTokens(),
                tariff.tokensPerThousandCharacters(),
                currentEstimate.quotedContentCharacters(),
                currentEstimate.quotedQuestionTypeCount()
        );
    }

    private QuizGenerationOperation claimOperation(
            User user,
            GenerationOperationType operationType,
            String suppliedKey,
            uk.gegc.quizmaker.features.quiz.application.generation.GenerationRequestFingerprint fingerprint
    ) {
        IdempotencyKey idempotencyKey = normalizeIdempotencyKey(suppliedKey);
        return idempotencyService.claim(
                user.getId(), operationType, idempotencyKey.value(), fingerprint, idempotencyKey.legacy());
    }

    private SourceResolution resolveOrProcessUploadSource(
            User user,
            MultipartFile file,
            GenerateQuizFromUploadRequest request,
            QuizGenerationOperation operation
    ) {
        QuizGenerationIdempotencyService.SourceOperationState sourceState =
                idempotencyService.acquireSourceProcessing(operation.getId(), user.getId());
        if (sourceState == QuizGenerationIdempotencyService.SourceOperationState.REPLAY) {
            return SourceResolution.replay(existingGenerationResponse(user, idempotencyService.get(operation.getId(), user.getId())));
        }
        if (sourceState == QuizGenerationIdempotencyService.SourceOperationState.READY_TO_START) {
            return SourceResolution.document(idempotencyService.get(operation.getId(), user.getId()).getSourceDocumentId());
        }

        try {
            startAllowance.checkAvailable(user.getId(), GenerationOperationType.UPLOAD);
            DocumentDto document = processDocumentCompletely(user.getUsername(), file, request);
            verifyDocumentChunks(document.getId(), request);
            idempotencyService.attachSourceDocument(operation.getId(), user.getId(), document.getId());
            return SourceResolution.document(document.getId());
        } catch (RuntimeException exception) {
            idempotencyService.markSourceRetryable(operation.getId(), user.getId());
            throw exception;
        }
    }

    private SourceResolution resolveOrProcessTextSource(
            User user,
            GenerateQuizFromTextRequest request,
            QuizGenerationOperation operation
    ) {
        QuizGenerationIdempotencyService.SourceOperationState sourceState =
                idempotencyService.acquireSourceProcessing(operation.getId(), user.getId());
        if (sourceState == QuizGenerationIdempotencyService.SourceOperationState.REPLAY) {
            return SourceResolution.replay(existingGenerationResponse(user, idempotencyService.get(operation.getId(), user.getId())));
        }
        if (sourceState == QuizGenerationIdempotencyService.SourceOperationState.READY_TO_START) {
            return SourceResolution.document(idempotencyService.get(operation.getId(), user.getId()).getSourceDocumentId());
        }

        try {
            startAllowance.checkAvailable(user.getId(), GenerationOperationType.TEXT);
            DocumentDto document = processTextAsDocument(user.getUsername(), request);
            verifyDocumentChunks(document.getId(), request);
            idempotencyService.attachSourceDocument(operation.getId(), user.getId(), document.getId());
            return SourceResolution.document(document.getId());
        } catch (RuntimeException exception) {
            idempotencyService.markSourceRetryable(operation.getId(), user.getId());
            throw exception;
        }
    }

    private QuizGenerationResponse existingGenerationResponse(User user, QuizGenerationOperation operation) {
        UUID jobId = operation.getJobId();
        QuizGenerationJob job = jobRepository.findById(jobId)
                .orElseThrow(() -> new GenerationOperationInconsistentException(
                        "The existing quiz-generation job is unavailable. Retry with a new Idempotency-Key."));
        documentProcessingService.requireDocumentOwner(job.getDocumentId(), user.getUsername());
        startAllowance.recordReplay(operation.getOperationType());
        return new QuizGenerationResponse(
                job.getId(),
                job.getStatus(),
                "Existing quiz generation returned for this Idempotency-Key",
                operation.getEstimatedTimeSeconds() == null ? null : operation.getEstimatedTimeSeconds().longValue()
        );
    }

    private boolean isActiveJobConstraint(DataIntegrityViolationException exception) {
        for (Throwable cause = exception.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation && violation.getErrorCode() == 1062) {
                String name = violation.getConstraintName();
                return name != null && (name.equals(ACTIVE_JOB_CONSTRAINT)
                        || name.equals("quiz_generation_jobs." + ACTIVE_JOB_CONSTRAINT));
            }
        }
        return false;
    }

    private IdempotencyKey normalizeIdempotencyKey(String suppliedKey) {
        if (suppliedKey == null) {
            return new IdempotencyKey("legacy-" + UUID.randomUUID(), true);
        }
        String normalized = suppliedKey.trim();
        if (normalized.isEmpty()) {
            throw new ValidationException("Idempotency-Key must contain at least one non-whitespace character");
        }
        if (normalized.length() > 128) {
            throw new ValidationException("Idempotency-Key must not exceed 128 characters");
        }
        return new IdempotencyKey(normalized, false);
    }

    private record IdempotencyKey(String value, boolean legacy) {
    }

    private record SourceResolution(UUID documentId, QuizGenerationResponse replayResponse) {
        static SourceResolution document(UUID documentId) {
            return new SourceResolution(documentId, null);
        }

        static SourceResolution replay(QuizGenerationResponse replayResponse) {
            return new SourceResolution(null, replayResponse);
        }
    }

    @Override
    @Transactional
    public QuizGenerationStatus cancelGenerationJob(UUID jobId, String username) {
        QuizGenerationJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new ResourceNotFoundException("Quiz generation job not found with ID: " + jobId));

        if (!job.getUser().getUsername().equals(username)) {
            throw new ValidationException("Access denied: job does not belong to user");
        }

        if (job.getStatus().isTerminal()) {
            throw new ValidationException("Cannot cancel job that is already in terminal state: " + job.getStatus());
        }

        job.setStatus(uk.gegc.quizmaker.features.quiz.domain.model.GenerationStatus.CANCELLED);
        job.setCompletedAt(LocalDateTime.now());
        job.markFinalizationCancelled(LocalDateTime.now());
        job.setErrorMessage("Cancelled by user");
        jobRepository.save(job);
        checkpointService.delete(jobId);

        if (job.getBillingReservationId() != null && job.getBillingState() == BillingState.RESERVED) {
            // A cancelled job does not deliver a successful quiz. V1 charges
            // only valid questions accepted into a successful quiz, so the full
            // reservation is released even if an AI call already started.
            handleCancellationRelease(jobId, job);
        }

        return QuizGenerationStatus.fromEntity(job, featureFlags.isBilling());
    }

    private void handleCancellationRelease(UUID jobId, QuizGenerationJob job) {
        try {
            String releaseIdempotencyKey = "quiz:" + jobId + ":release";
            billingService.release(
                    job.getBillingReservationId(),
                    "Job cancelled by user",
                    jobId.toString(),
                    releaseIdempotencyKey
            );
            job.setBillingState(BillingState.RELEASED);
            job.addBillingIdempotencyKey("release", releaseIdempotencyKey);
            jobRepository.save(job);
            log.info("Released billing reservation {} for cancelled job {}", job.getBillingReservationId(), jobId);
        } catch (Exception billingError) {
            log.error("Failed to release billing reservation for cancelled job {}", jobId);
            job.setLastBillingError("{\"reason\":\"Cancellation release pending\"}");
            jobRepository.save(job);
        }
    }

    @Override
    @Transactional
    public void createQuizCollectionFromGeneratedQuestions(
            UUID jobId,
            Map<Integer, List<Question>> chunkQuestions,
            GenerateQuizFromDocumentRequest originalRequest
    ) {
        QuizGenerationJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new ResourceNotFoundException("Generation job not found: " + jobId));

        finalizeQuizCollection(job, chunkQuestions, originalRequest);
        checkpointService.delete(jobId);
    }

    @Override
    @Transactional
    public void createQuizCollectionFromCheckpoint(UUID jobId) {
        QuizGenerationJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new ResourceNotFoundException("Generation job not found: " + jobId));

        if (job.isTerminal()) {
            checkpointService.delete(jobId);
            return;
        }

        GeneratedQuizCheckpoint checkpoint = checkpointService.getRequired(jobId);
        GenerateQuizFromDocumentRequest originalRequest = deserializeGenerationRequest(job);
        finalizeQuizCollection(job, checkpoint.chunkQuestions(), originalRequest);
        checkpointService.delete(jobId);
    }

    private void finalizeQuizCollection(
            QuizGenerationJob job,
            Map<Integer, List<Question>> chunkQuestions,
            GenerateQuizFromDocumentRequest originalRequest
    ) {
        UUID jobId = job.getId();
        if (job.isTerminal()) {
            log.info("Job {} already in terminal state {}, skipping quiz creation", jobId, job.getStatus());
            return;
        }

        if (job.getFinalizationState() == QuizGenerationFinalizationState.NOT_STARTED) {
            // Compatibility for legacy in-process callers. Production event handling
            // claims finalization in its own transaction before reaching this method.
            job.beginFinalization(LocalDateTime.now());
        }
        if (job.getFinalizationState() != QuizGenerationFinalizationState.FINALIZING) {
            throw new IllegalStateException("Job " + jobId + " is not eligible for quiz finalization");
        }

        int chunkCount = (int) chunkQuestions.values().stream()
                .filter(Objects::nonNull)
                .filter(list -> !list.isEmpty())
                .count();

        List<Question> allQuestions = chunkQuestions.values().stream()
                .filter(Objects::nonNull)
                .flatMap(List::stream)
                .collect(Collectors.toList());

        User user = job.getUser();
        UUID documentId = originalRequest.documentId();

        Category category = quizAssemblyService.getOrCreateAICategory();
        Set<Tag> tags = quizAssemblyService.resolveTags(originalRequest);

        if (chunkCount > 1) {
            for (Map.Entry<Integer, List<Question>> entry : chunkQuestions.entrySet()) {
                int chunkIndex = entry.getKey();
                List<Question> questions = entry.getValue();

                if (questions == null || questions.isEmpty()) {
                    continue;
                }

                quizAssemblyService.createChunkQuiz(
                        user, questions, chunkIndex, originalRequest, category, tags, documentId
                );
            }
        }

        Quiz consolidatedQuiz = quizAssemblyService.createConsolidatedQuiz(
                user, allQuestions, originalRequest, category, tags, documentId, chunkCount
        );

        // The job completion, quizzes, and ledger commit share this transaction.
        // Any settlement exception rolls all of them back before content is visible.
        job.markCompleted(consolidatedQuiz.getId(), allQuestions.size());
        commitTokensForSuccessfulGeneration(job, allQuestions, originalRequest);
        job.markFinalizationSucceeded(LocalDateTime.now());
        jobRepository.save(job);
    }

    private GenerateQuizFromDocumentRequest deserializeGenerationRequest(QuizGenerationJob job) {
        try {
            return objectMapper.readValue(job.getRequestData(), GenerateQuizFromDocumentRequest.class);
        } catch (Exception exception) {
            throw new QuizGenerationCheckpointException(
                    "The generation request checkpoint is missing or malformed for job " + job.getId(),
                    exception
            );
        }
    }

    @Override
    public void commitTokensForSuccessfulGeneration(QuizGenerationJob job, List<Question> allQuestions,
                                                    GenerateQuizFromDocumentRequest originalRequest) {
        String jobId = job.getId().toString();
        String correlationId = "commit-" + jobId + "-" + System.currentTimeMillis();

        log.info("Starting token commit for job {} [correlationId={}]", jobId, correlationId);

        QuizGenerationJob lockedJob = jobRepository.findByIdForUpdate(job.getId())
                .orElseThrow(() -> new IllegalStateException("Job " + jobId + " not found during commit"));

        if (lockedJob.getBillingReservationId() == null) {
            if (lockedJob.getBillingState() == BillingState.NONE) {
                log.info("Job {} predates billing reservation enforcement; no settlement is required [correlationId={}]",
                        jobId, correlationId);
                return;
            }
            throw new InvalidJobStateForCommitException(jobId, lockedJob.getBillingState(),
                    "A reserved billing state requires a reservation ID");
        }

        if (!lockedJob.getBillingState().isReserved()) {
            if (lockedJob.getBillingState() == BillingState.COMMITTED) {
                log.info("Job {} already committed, returning success [correlationId={}]", jobId, correlationId);
                return;
            }
            throw new InvalidJobStateForCommitException(jobId, lockedJob.getBillingState());
        }

        String commitIdempotencyKey = "quiz:" + lockedJob.getId() + ":commit";
        if (hasBillingIdempotencyKey(lockedJob, "commit")) {
            log.info("Job {} already has commit idempotency key, returning success [correlationId={}]", jobId, correlationId);
            return;
        }

        if (!lockedJob.getStatus().isSuccess()) {
            throw new InvalidJobStateForCommitException(jobId, lockedJob.getBillingState(),
                    "Job must be in COMPLETED status to commit tokens. Current status: " + lockedJob.getStatus());
        }

        if (lockedJob.isReservationExpired()) {
            throw new InvalidJobStateForCommitException(jobId, lockedJob.getBillingState(),
                    "Reservation expired before the generation could be finalized");
        }

        long reservedTokens = lockedJob.getBillingEstimatedTokens();
        int acceptedQuestionTypeCount = allQuestions == null
                    ? 0
                    : (int) allQuestions.stream()
                            .map(Question::getType)
                            .filter(Objects::nonNull)
                            .distinct()
                            .count();
        boolean usesTariffSnapshot = lockedJob.hasGenerationTariffSnapshot();
        if (!usesTariffSnapshot && lockedJob.requiresLegacyMeteringReview()) {
            throw new InvalidJobStateForCommitException(
                    jobId,
                    lockedJob.getBillingState(),
                    "Legacy active job has no complete tariff snapshot and requires reconciliation review"
            );
        }
        long actualBillingTokens;
        long tokensToCommit;
        boolean wasCapped;

        if (usesTariffSnapshot) {
                GenerationTariff tariff = generationTariffService.fromSnapshot(
                        lockedJob.getBillingTariffVersion(),
                        lockedJob.getBillingBaseTokens(),
                        lockedJob.getBillingTokensPerThousandCharacters()
                );
                actualBillingTokens = tariff.quoteForContent(
                        lockedJob.getBillingQuotedContentCharacters(),
                        acceptedQuestionTypeCount
                );
                tokensToCommit = tariff.settlementForAcceptedQuestionTypes(
                        lockedJob.getBillingQuotedContentCharacters(),
                        acceptedQuestionTypeCount,
                        reservedTokens
                );
                wasCapped = actualBillingTokens > reservedTokens;
                lockedJob.setBillingAcceptedQuestionTypeCount(acceptedQuestionTypeCount);
        } else {
                long inputPromptTokens = lockedJob.getInputPromptTokens() != null ? lockedJob.getInputPromptTokens() : 0L;
                actualBillingTokens = estimationService.computeActualBillingTokens(
                        allQuestions,
                        originalRequest.difficulty(),
                        inputPromptTokens
                );
                tokensToCommit = Math.min(actualBillingTokens, reservedTokens);
                wasCapped = actualBillingTokens > reservedTokens;
        }

        if (wasCapped) {
                log.warn("Generation settlement for job {} reached its stored maximum quote: actual {}, quote {}",
                        jobId, actualBillingTokens, reservedTokens);
        }

        if (tokensToCommit == 0L && usesTariffSnapshot) {
            releaseZeroAcceptedQuestionTypeQuote(lockedJob, acceptedQuestionTypeCount, correlationId);
            return;
        }

        log.info("Committing {} billing tokens for job {} (actual: {}, quote: {}, acceptedQuestionTypes: {}, tariffVersion: {}) [correlationId={}]",
                    tokensToCommit, jobId, actualBillingTokens, reservedTokens, acceptedQuestionTypeCount,
                    lockedJob.getBillingTariffVersion(), correlationId);

        var commitResult = internalBillingService.commit(
                lockedJob.getBillingReservationId(),
                tokensToCommit,
                "quiz-generation",
                commitIdempotencyKey
        );

        long reserved = lockedJob.getBillingEstimatedTokens();
            long remainder = Math.max(0, reserved - tokensToCommit);
        if (remainder > 0 && (commitResult == null || commitResult.releasedTokens() == 0)) {
            try {
                log.info("Explicitly releasing remainder {} tokens for job {} [correlationId={}]", remainder, jobId, correlationId);
                internalBillingService.release(lockedJob.getBillingReservationId(), "commit-remainder", "quiz-generation", null);
            } catch (Exception ex) {
                log.warn("Failed to explicitly release remainder {} for reservation {} [correlationId={}]",
                        remainder, lockedJob.getBillingReservationId(), correlationId);
            }
        }

        if (!usesTariffSnapshot) {
                // Historical rows retain the original heuristic settlement model.
                lockedJob.setActualTokens(actualBillingTokens);
        }
        lockedJob.setBillingCommittedTokens(tokensToCommit);
        lockedJob.setWasCappedAtReserved(wasCapped);
        lockedJob.setBillingState(BillingState.COMMITTED);

        updateBillingIdempotencyKeys(lockedJob, "commit", commitIdempotencyKey);

        lockedJob.setLastBillingError(null);

        jobRepository.save(lockedJob);

        log.info("Successfully committed {} tokens for job {} (actual: {}, remainder released: {}, cappedAtQuote: {}) [correlationId={}]",
                    tokensToCommit, jobId, actualBillingTokens,
                commitResult != null ? commitResult.releasedTokens() : 0L, wasCapped, correlationId);
    }

    private void releaseZeroAcceptedQuestionTypeQuote(
            QuizGenerationJob lockedJob,
            int acceptedQuestionTypeCount,
            String correlationId
    ) {
        String releaseIdempotencyKey = "quiz:" + lockedJob.getId() + ":release-zero-accepted-types";
        internalBillingService.release(
                lockedJob.getBillingReservationId(),
                "zero-accepted-question-types",
                "quiz-generation",
                releaseIdempotencyKey
        );
        lockedJob.setBillingAcceptedQuestionTypeCount(acceptedQuestionTypeCount);
        lockedJob.setBillingCommittedTokens(0L);
        lockedJob.setBillingState(BillingState.RELEASED);
        lockedJob.setWasCappedAtReserved(false);
        updateBillingIdempotencyKeys(lockedJob, "release-zero-accepted-types", releaseIdempotencyKey);
        lockedJob.setLastBillingError(null);
        jobRepository.save(lockedJob);
        log.info("Released generation quote for job {} because no accepted question type was generated [correlationId={}]",
                lockedJob.getId(), correlationId);
    }

    @Override
    public QuizGenerationFinalizationClaim claimQuizGenerationFinalization(UUID jobId) {
        QuizGenerationFinalizationClaim claim = transactionTemplate.execute(status -> {
            QuizGenerationJob job = jobRepository.findByIdForUpdate(jobId)
                    .orElseThrow(() -> new ResourceNotFoundException("Generation job not found: " + jobId));

            if (job.getStatus().isTerminal()) {
                if (job.getStatus() == uk.gegc.quizmaker.features.quiz.domain.model.GenerationStatus.CANCELLED
                        && job.getFinalizationState() != QuizGenerationFinalizationState.CANCELLED) {
                    job.markFinalizationCancelled(LocalDateTime.now());
                    jobRepository.save(job);
                }
                return job.getFinalizationState() == QuizGenerationFinalizationState.SUCCEEDED
                        ? QuizGenerationFinalizationClaim.ALREADY_FINALIZED
                        : QuizGenerationFinalizationClaim.TERMINAL;
            }

            if (job.getFinalizationState() == QuizGenerationFinalizationState.FINALIZING) {
                return QuizGenerationFinalizationClaim.IN_PROGRESS;
            }
            if (job.getFinalizationState() != QuizGenerationFinalizationState.NOT_STARTED) {
                return QuizGenerationFinalizationClaim.TERMINAL;
            }

            job.beginFinalization(LocalDateTime.now());
            jobRepository.save(job);
            return QuizGenerationFinalizationClaim.CLAIMED;
        });
        return Objects.requireNonNull(claim, "Finalization claim transaction returned no result");
    }

    @Override
    public void handleQuizGenerationFinalizationFailure(UUID jobId) {
        FailureReleaseCandidate candidate = transactionTemplate.execute(status -> markFinalizationFailed(jobId));
        releaseFinalizationReservation(jobId, candidate);
    }

    private void releaseFinalizationReservation(UUID jobId, FailureReleaseCandidate candidate) {
        if (candidate == null || candidate.reservationId() == null) {
            return;
        }

        String releaseIdempotencyKey = "quiz:" + jobId + ":finalization-release";
        try {
            internalBillingService.release(
                    candidate.reservationId(),
                    "generation-finalization-failed",
                    "quiz-generation",
                    releaseIdempotencyKey
            );
            transactionTemplate.executeWithoutResult(status -> markFinalizationReservationReleased(jobId, releaseIdempotencyKey));
            log.info("Released reservation for failed quiz-generation finalization {}", jobId);
        } catch (Exception exception) {
            log.error("Reservation release is pending for failed quiz-generation finalization {}", jobId);
            transactionTemplate.executeWithoutResult(status -> markFinalizationReleasePending(jobId));
        }
    }

    @Override
    public int recoverStalledQuizGenerationFinalizations() {
        QuizJobProperties.Finalization properties = quizJobProperties.getFinalization();
        QuizGenerationCheckpointService.RecoveryBatch batch = checkpointService.findRecoveryBatch(
                properties.getRecoveryGraceSeconds(),
                properties.getRecoveryBatchSize()
        );
        int candidateCount = batch.checkpointedNotStarted().size()
                + batch.checkpointedFinalizing().size()
                + batch.uncheckpointedFinalizing().size()
                + batch.expiredUncheckpointed().size();
        if (candidateCount > 0) {
            log.info("Scanning bounded quiz-generation recovery batch: checkpointedNotStarted={}, "
                            + "checkpointedFinalizing={}, uncheckpointedFinalizing={}, expiredUncheckpointed={}",
                    batch.checkpointedNotStarted().size(),
                    batch.checkpointedFinalizing().size(),
                    batch.uncheckpointedFinalizing().size(),
                    batch.expiredUncheckpointed().size());
        }
        LinkedHashSet<UUID> recoveredJobIds = new LinkedHashSet<>();

        for (UUID jobId : batch.checkpointedNotStarted()) {
            if (recoverCheckpointedFinalization(jobId, false)) {
                recoveredJobIds.add(jobId);
            }
        }
        for (UUID jobId : batch.checkpointedFinalizing()) {
            if (recoverCheckpointedFinalization(jobId, true)) {
                recoveredJobIds.add(jobId);
            }
        }
        for (UUID jobId : batch.uncheckpointedFinalizing()) {
            recoverApparentlyUncheckpointedFinalization(jobId, true, recoveredJobIds);
        }
        for (UUID jobId : batch.expiredUncheckpointed()) {
            recoverApparentlyUncheckpointedFinalization(jobId, false, recoveredJobIds);
        }

        List<UUID> releasePendingJobIds = jobRepository.findIdsByFinalizationStateAndBillingState(
                QuizGenerationFinalizationState.FAILED,
                BillingState.RESERVED,
                PageRequest.of(0, properties.getRecoveryBatchSize())
        );
        for (UUID jobId : releasePendingJobIds) {
            recoverFailedFinalization(jobId, recoveredJobIds);
        }
        return recoveredJobIds.size();
    }

    private void recoverApparentlyUncheckpointedFinalization(
            UUID jobId,
            boolean reclaimInterruptedClaim,
            Set<UUID> recoveredJobIds
    ) {
        if (!recoveredJobIds.add(jobId)) {
            return;
        }

        try {
            UncheckpointedRecoveryDecision decision = Objects.requireNonNull(
                    transactionTemplate.execute(status -> markFailedIfStillUncheckpointed(jobId, reclaimInterruptedClaim)),
                    "Uncheckpointed recovery transaction returned no result"
            );
            if (decision.checkpointAvailable()) {
                if (!recoverCheckpointedFinalization(jobId, reclaimInterruptedClaim)) {
                    recoveredJobIds.remove(jobId);
                }
                return;
            }
            if (decision.skipped()) {
                recoveredJobIds.remove(jobId);
                return;
            }
            releaseFinalizationReservation(jobId, decision.failureReleaseCandidate());
        } catch (Exception exception) {
            log.error("Unable to reconcile apparently uncheckpointed quiz-generation job {}", jobId);
        }
    }

    private UncheckpointedRecoveryDecision markFailedIfStillUncheckpointed(UUID jobId, boolean reclaimInterruptedClaim) {
        QuizGenerationJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new ResourceNotFoundException("Generation job not found: " + jobId));
        if (checkpointService.exists(jobId)) {
            return UncheckpointedRecoveryDecision.checkpointFound();
        }
        // A scan is only a hint. Renewal, cancellation, or another finalizer may
        // have changed its predicates before this job lock was acquired.
        if (!stillEligibleForUncheckpointedRecovery(job, reclaimInterruptedClaim)) {
            return UncheckpointedRecoveryDecision.noLongerEligible();
        }
        return UncheckpointedRecoveryDecision.failed(markFinalizationFailed(job));
    }

    private boolean stillEligibleForUncheckpointedRecovery(QuizGenerationJob job, boolean reclaimInterruptedClaim) {
        if (job.getStatus() != GenerationStatus.PROCESSING) return false;
        LocalDateTime now = LocalDateTime.now();
        if (reclaimInterruptedClaim) {
            return job.getFinalizationState() == QuizGenerationFinalizationState.FINALIZING
                    && job.getFinalizationStartedAt() != null
                    && !job.getFinalizationStartedAt().isAfter(now.minusSeconds(
                            quizJobProperties.getFinalization().getRecoveryGraceSeconds()));
        }
        return job.getFinalizationState() == QuizGenerationFinalizationState.NOT_STARTED
                && job.getBillingState() == BillingState.RESERVED
                && job.getReservationExpiresAt() != null
                && !job.getReservationExpiresAt().isAfter(now);
    }

    private boolean recoverCheckpointedFinalization(UUID jobId, boolean reclaimInterruptedClaim) {
        QuizGenerationFinalizationClaim claim = reclaimInterruptedClaim
                ? reclaimInterruptedQuizGenerationFinalization(jobId)
                : claimQuizGenerationFinalization(jobId);
        if (!claim.shouldFinalize()) {
            if (claim == QuizGenerationFinalizationClaim.ALREADY_FINALIZED
                    || claim == QuizGenerationFinalizationClaim.TERMINAL) {
                checkpointService.delete(jobId);
            }
            return false;
        }

        try {
            transactionTemplate.executeWithoutResult(status -> createQuizCollectionFromCheckpointInTransaction(jobId));
            log.info("Recovered checkpointed quiz-generation finalization for job {}", jobId);
        } catch (Exception exception) {
            log.error("Checkpointed quiz-generation recovery failed for job {}", jobId);
            try {
                handleQuizGenerationFinalizationFailure(jobId);
            } catch (Exception compensationFailure) {
                log.error("Unable to compensate checkpointed quiz-generation finalization for job {}",
                        jobId);
            }
        }
        return true;
    }

    private QuizGenerationFinalizationClaim reclaimInterruptedQuizGenerationFinalization(UUID jobId) {
        LocalDateTime staleBefore = LocalDateTime.now().minusSeconds(
                quizJobProperties.getFinalization().getRecoveryGraceSeconds());
        QuizGenerationFinalizationClaim claim = transactionTemplate.execute(status -> {
            QuizGenerationJob job = jobRepository.findByIdForUpdate(jobId)
                    .orElseThrow(() -> new ResourceNotFoundException("Generation job not found: " + jobId));
            if (job.isTerminal()) {
                return job.getFinalizationState() == QuizGenerationFinalizationState.SUCCEEDED
                        ? QuizGenerationFinalizationClaim.ALREADY_FINALIZED
                        : QuizGenerationFinalizationClaim.TERMINAL;
            }
            if (job.getFinalizationState() != QuizGenerationFinalizationState.FINALIZING) {
                return QuizGenerationFinalizationClaim.IN_PROGRESS;
            }
            if (job.getFinalizationStartedAt() != null
                    && job.getFinalizationStartedAt().isAfter(staleBefore)) {
                return QuizGenerationFinalizationClaim.IN_PROGRESS;
            }
            job.restartInterruptedFinalization(LocalDateTime.now());
            jobRepository.save(job);
            return QuizGenerationFinalizationClaim.CLAIMED;
        });
        return Objects.requireNonNull(claim, "Interrupted finalization claim transaction returned no result");
    }

    private void createQuizCollectionFromCheckpointInTransaction(UUID jobId) {
        QuizGenerationJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new ResourceNotFoundException("Generation job not found: " + jobId));
        if (job.isTerminal()) {
            checkpointService.delete(jobId);
            return;
        }
        GeneratedQuizCheckpoint checkpoint = checkpointService.getRequired(jobId);
        finalizeQuizCollection(job, checkpoint.chunkQuestions(), deserializeGenerationRequest(job));
        checkpointService.delete(jobId);
    }

    private void recoverFailedFinalization(UUID jobId, Set<UUID> recoveredJobIds) {
        if (recoveredJobIds.add(jobId)) {
            try {
                handleQuizGenerationFinalizationFailure(jobId);
            } catch (Exception exception) {
                log.error("Unable to reconcile failed quiz-generation finalization for job {}", jobId);
            }
        }
    }

    private FailureReleaseCandidate markFinalizationFailed(UUID jobId) {
        QuizGenerationJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new ResourceNotFoundException("Generation job not found: " + jobId));
        return markFinalizationFailed(job);
    }

    private FailureReleaseCandidate markFinalizationFailed(QuizGenerationJob job) {
        UUID jobId = job.getId();
        if (job.getFinalizationState() == QuizGenerationFinalizationState.SUCCEEDED
                || job.getStatus() == uk.gegc.quizmaker.features.quiz.domain.model.GenerationStatus.COMPLETED) {
            checkpointService.delete(jobId);
            return FailureReleaseCandidate.none();
        }
        if (job.getStatus() == uk.gegc.quizmaker.features.quiz.domain.model.GenerationStatus.CANCELLED) {
            job.markFinalizationCancelled(LocalDateTime.now());
            jobRepository.save(job);
            checkpointService.delete(jobId);
            return FailureReleaseCandidate.none();
        }

        job.markFailed(GenerationFailureMessages.FINALIZATION);
        job.markFinalizationFailed("Finalization failed; reservation release is pending or complete.", LocalDateTime.now());
        jobRepository.save(job);
        checkpointService.delete(jobId);

        return job.getBillingReservationId() != null && job.getBillingState() == BillingState.RESERVED
                ? new FailureReleaseCandidate(job.getBillingReservationId())
                : FailureReleaseCandidate.none();
    }

    private void markFinalizationReservationReleased(UUID jobId, String releaseIdempotencyKey) {
        QuizGenerationJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new ResourceNotFoundException("Generation job not found: " + jobId));
        if (job.getBillingState() == BillingState.RESERVED) {
            job.setBillingState(BillingState.RELEASED);
            job.addBillingIdempotencyKey("finalization-release", releaseIdempotencyKey);
            job.setLastBillingError(null);
            jobRepository.save(job);
        }
    }

    private void markFinalizationReleasePending(UUID jobId) {
        QuizGenerationJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new ResourceNotFoundException("Generation job not found: " + jobId));
        if (job.getBillingState() == BillingState.RESERVED) {
            job.setLastBillingError("{\"reason\":\"Finalization release pending\"}");
            jobRepository.save(job);
        }
    }

    private record FailureReleaseCandidate(UUID reservationId) {
        static FailureReleaseCandidate none() {
            return new FailureReleaseCandidate(null);
        }
    }

    private record UncheckpointedRecoveryDecision(
            boolean checkpointAvailable,
            FailureReleaseCandidate failureReleaseCandidate,
            boolean skipped
    ) {
        static UncheckpointedRecoveryDecision checkpointFound() {
            return new UncheckpointedRecoveryDecision(true, FailureReleaseCandidate.none(), false);
        }

        static UncheckpointedRecoveryDecision failed(FailureReleaseCandidate candidate) {
            return new UncheckpointedRecoveryDecision(false, candidate, false);
        }

        static UncheckpointedRecoveryDecision noLongerEligible() {
            return new UncheckpointedRecoveryDecision(false, FailureReleaseCandidate.none(), true);
        }
    }

    private void updateBillingIdempotencyKeys(QuizGenerationJob job, String operation, String idempotencyKey) {
        try {
            Map<String, String> keys = new HashMap<>();
            if (job.getBillingIdempotencyKeys() != null && !job.getBillingIdempotencyKeys().trim().isEmpty()) {
                keys = objectMapper.readValue(
                        job.getBillingIdempotencyKeys(),
                        objectMapper.getTypeFactory().constructMapType(Map.class, String.class, String.class)
                );
            }

            keys.put(operation, idempotencyKey);
            job.setBillingIdempotencyKeys(objectMapper.writeValueAsString(keys));
        } catch (Exception e) {
            log.warn("Failed to update billing idempotency keys for job {}", job.getId());
        }
    }

    private boolean hasBillingIdempotencyKey(QuizGenerationJob job, String operation) {
        try {
            if (job.getBillingIdempotencyKeys() == null || job.getBillingIdempotencyKeys().trim().isEmpty()) {
                return false;
            }
            Map<String, String> keys = objectMapper.readValue(
                    job.getBillingIdempotencyKeys(),
                    objectMapper.getTypeFactory().constructMapType(Map.class, String.class, String.class)
            );
            return keys.containsKey(operation);
        } catch (Exception e) {
            log.warn("Failed to check billing idempotency keys for job {}", job.getId());
            return false;
        }
    }
}
