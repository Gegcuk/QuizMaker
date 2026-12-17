package uk.gegc.quizmaker.features.quiz.domain.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import uk.gegc.quizmaker.features.user.domain.model.User;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "quiz_generation_jobs")
@Data
@NoArgsConstructor
public class QuizGenerationJob {

    private static final double MIN_PROGRESS_PERCENTAGE = 0.0;
    private static final double MAX_ACTIVE_PROGRESS_PERCENTAGE = 99.0;
    private static final double MAX_PROGRESS_PERCENTAGE = 100.0;
    private static final int PROGRESS_SCALE = 2;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "document_id", nullable = false)
    private UUID documentId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "username", referencedColumnName = "username", nullable = false)
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private GenerationStatus status;

    @Column(name = "started_at", nullable = false)
    private LocalDateTime startedAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    @Column(name = "total_chunks")
    private Integer totalChunks;

    @Column(name = "processed_chunks")
    private Integer processedChunks = 0;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "generated_quiz_id")
    private UUID generatedQuizId;

    @Column(name = "request_data", columnDefinition = "JSON")
    private String requestData;

    @Column(name = "estimated_completion")
    private LocalDateTime estimatedCompletion;

    @Column(name = "progress_percentage")
    private Double progressPercentage = 0.0;

    @Column(name = "current_chunk")
    private String currentChunk;

    @Column(name = "total_questions_generated")
    private Integer totalQuestionsGenerated = 0;

    @Column(name = "generation_time_seconds")
    private Long generationTimeSeconds;

    // Billing fields for token consumption tracking
    @Column(name = "billing_reservation_id")
    private UUID billingReservationId;

    @Column(name = "reservation_expires_at")
    private LocalDateTime reservationExpiresAt;

    @Column(name = "billing_estimated_tokens", nullable = false)
    private Long billingEstimatedTokens = 0L;

    @Column(name = "billing_committed_tokens", nullable = false)
    private Long billingCommittedTokens = 0L;

    @Enumerated(EnumType.STRING)
    @Column(name = "billing_state", nullable = false)
    private BillingState billingState = BillingState.NONE;

    @Column(name = "billing_idempotency_keys", columnDefinition = "JSON")
    private String billingIdempotencyKeys;

    @Column(name = "last_billing_error", columnDefinition = "JSON")
    private String lastBillingError;

    @Column(name = "input_prompt_tokens")
    private Long inputPromptTokens;

    @Column(name = "estimation_version")
    private String estimationVersion;

    @Column(name = "actual_tokens")
    private Long actualTokens;

    /**
     * Provider-reported LLM usage. This is operational telemetry and is never
     * overwritten with, or used as, the customer billing amount.
     */
    @Column(name = "provider_llm_tokens")
    private Long providerLlmTokens;

    @Enumerated(EnumType.STRING)
    @Column(name = "provider_usage_state", nullable = false, length = 24)
    private ProviderUsageState providerUsageState = ProviderUsageState.NOT_RECORDED;

    /**
     * Immutable customer-pricing snapshot for new jobs. Null fields identify a
     * job created before tariff snapshots existed and preserve its legacy path.
     */
    @Column(name = "billing_tariff_version")
    private String billingTariffVersion;

    @Column(name = "billing_base_tokens")
    private Long billingBaseTokens;

    @Column(name = "billing_tokens_per_thousand_characters", precision = 10, scale = 4)
    private BigDecimal billingTokensPerThousandCharacters;

    @Column(name = "billing_quoted_content_characters")
    private Long billingQuotedContentCharacters;

    @Column(name = "billing_quoted_question_type_count")
    private Integer billingQuotedQuestionTypeCount;

    @Column(name = "billing_accepted_question_type_count")
    private Integer billingAcceptedQuestionTypeCount;

    @Column(name = "was_capped")
    private Boolean wasCappedAtReserved = false;

    @Column(name = "has_started_ai_calls")
    private Boolean hasStartedAiCalls = false;

    @Column(name = "first_ai_call_at")
    private LocalDateTime firstAiCallAt;

    @Column(name = "total_tasks")
    private Integer totalTasks;

    @Column(name = "completed_tasks")
    private Integer completedTasks = 0;

    @Enumerated(EnumType.STRING)
    @Column(name = "finalization_state", nullable = false)
    private QuizGenerationFinalizationState finalizationState = QuizGenerationFinalizationState.NOT_STARTED;

    @Column(name = "finalization_started_at")
    private LocalDateTime finalizationStartedAt;

    @Column(name = "finalization_completed_at")
    private LocalDateTime finalizationCompletedAt;

    @Column(name = "finalization_error", length = 255)
    private String finalizationError;

    @Version
    @Column(name = "version")
    private Long version;

    @PrePersist
    protected void onCreate() {
        if (startedAt == null) {
            startedAt = LocalDateTime.now();
        }
        if (status == null) {
            status = GenerationStatus.PENDING;
        }
        if (processedChunks == null) {
            processedChunks = 0;
        }
        if (progressPercentage == null) {
            progressPercentage = 0.0;
        }
        if (totalQuestionsGenerated == null) {
            totalQuestionsGenerated = 0;
        }
        if (billingEstimatedTokens == null) {
            billingEstimatedTokens = 0L;
        }
        if (billingCommittedTokens == null) {
            billingCommittedTokens = 0L;
        }
        if (billingState == null) {
            billingState = BillingState.NONE;
        }
        if (completedTasks == null) {
            completedTasks = 0;
        }
        if (finalizationState == null) {
            finalizationState = QuizGenerationFinalizationState.NOT_STARTED;
        }
        if (providerUsageState == null) {
            providerUsageState = ProviderUsageState.NOT_RECORDED;
        }
        progressPercentage = normalizeProgressPercentageForStatus(progressPercentage, status);
    }

    public void beginFinalization(LocalDateTime now) {
        if (finalizationState != QuizGenerationFinalizationState.NOT_STARTED) {
            throw new IllegalStateException("Quiz generation finalization has already started: " + finalizationState);
        }
        finalizationState = QuizGenerationFinalizationState.FINALIZING;
        finalizationStartedAt = now;
        finalizationCompletedAt = null;
        finalizationError = null;
    }

    public void restartInterruptedFinalization(LocalDateTime now) {
        if (finalizationState != QuizGenerationFinalizationState.FINALIZING) {
            throw new IllegalStateException("Quiz generation finalization is not in progress: " + finalizationState);
        }
        finalizationStartedAt = now;
        finalizationCompletedAt = null;
        finalizationError = null;
    }

    public void markFinalizationSucceeded(LocalDateTime now) {
        finalizationState = QuizGenerationFinalizationState.SUCCEEDED;
        finalizationCompletedAt = now;
        finalizationError = null;
    }

    public void markFinalizationFailed(String message, LocalDateTime now) {
        finalizationState = QuizGenerationFinalizationState.FAILED;
        finalizationCompletedAt = now;
        finalizationError = message;
    }

    public void markFinalizationCancelled(LocalDateTime now) {
        finalizationState = QuizGenerationFinalizationState.CANCELLED;
        finalizationCompletedAt = now;
        finalizationError = null;
    }

    @PreUpdate
    protected void onUpdate() {
        if (status == GenerationStatus.COMPLETED || status == GenerationStatus.FAILED) {
            if (completedAt == null) {
                completedAt = LocalDateTime.now();
            }
            if (generationTimeSeconds == null && startedAt != null) {
                generationTimeSeconds = Duration.between(startedAt, completedAt).getSeconds();
            }
        }

        recalculateProgressPercentage();
    }

    /**
     * Update progress for the generation job (chunk-level)
     */
    public void updateProgress(int processedChunks, String currentChunk) {
        if (processedChunks < 0) {
            throw new IllegalArgumentException("processedChunks must not be negative");
        }

        int currentProcessedChunks = this.processedChunks != null ? this.processedChunks : 0;
        if (processedChunks >= currentProcessedChunks) {
            this.currentChunk = currentChunk;
        }
        this.processedChunks = Math.max(currentProcessedChunks, processedChunks);

        recalculateProgressPercentage();
    }

    /**
     * Update task progress by incrementing completed tasks
     * @param completedDelta Number of tasks completed (usually 1)
     * @param statusMessage Human-readable status message (e.g., "Chunk 1/4 · MCQ_SINGLE · done")
     */
    public void updateTaskProgressIncrement(int completedDelta, String statusMessage) {
        if (completedDelta < 0) {
            throw new IllegalArgumentException("completedDelta must not be negative");
        }

        this.completedTasks = (this.completedTasks != null ? this.completedTasks : 0) + completedDelta;
        this.currentChunk = statusMessage;

        recalculateProgressPercentage();
    }

    /**
     * Mark the job as completed successfully
     */
    public void markCompleted(UUID generatedQuizId, int totalQuestions) {
        this.status = GenerationStatus.COMPLETED;
        this.generatedQuizId = generatedQuizId;
        this.totalQuestionsGenerated = totalQuestions;
        this.completedAt = LocalDateTime.now();
        this.progressPercentage = 100.0;
        
        // Ensure completedTasks equals totalTasks when available
        if (this.totalTasks != null) {
            this.completedTasks = this.totalTasks;
        }
        // Ensure processedChunks equals totalChunks to maintain consistency
        if (this.totalChunks != null) {
            this.processedChunks = this.totalChunks;
        }
    }

    /**
     * Mark the job as failed
     */
    public void markFailed(String errorMessage) {
        this.status = GenerationStatus.FAILED;
        this.errorMessage = GenerationFailureMessages.safe(errorMessage);
        this.completedAt = LocalDateTime.now();
        this.progressPercentage = normalizeProgressPercentageForStatus(progressPercentage, status);
    }

    /**
     * Check if the job is in a terminal state
     */
    public boolean isTerminal() {
        return status == GenerationStatus.COMPLETED ||
                status == GenerationStatus.FAILED ||
                status == GenerationStatus.CANCELLED;
    }

    /**
     * Get the duration of the job in seconds
     */
    public Long getDurationSeconds() {
        if (startedAt == null) {
            return 0L;
        }
        LocalDateTime endTime = completedAt != null ? completedAt : LocalDateTime.now();
        return Duration.between(startedAt, endTime).getSeconds();
    }

    /**
     * Get estimated time remaining in seconds
     */
    public Long getEstimatedTimeRemainingSeconds() {
        double normalizedProgress = getProgressPercentage();
        if ((status != null && status.isTerminal()) || normalizedProgress <= 0) {
            return 0L;
        }

        Long elapsedSeconds = getDurationSeconds();
        double progress = normalizedProgress / 100.0;

        if (progress <= 0) {
            return 0L;
        }

        long totalEstimatedSeconds = (long) (elapsedSeconds / progress);
        return totalEstimatedSeconds - elapsedSeconds;
    }

    public Double getProgressPercentage() {
        return normalizeProgressPercentageForStatus(progressPercentage, status);
    }

    public void setProgressPercentage(Double progressPercentage) {
        this.progressPercentage = normalizeProgressPercentage(progressPercentage);
    }

    public static double calculateProgressPercentage(Integer completed, Integer total) {
        if (total == null || total <= 0) {
            return MIN_PROGRESS_PERCENTAGE;
        }

        int completedCount = completed != null ? completed : 0;
        return normalizeProgressPercentage(completedCount * MAX_PROGRESS_PERCENTAGE / total);
    }

    /**
     * Calculate progress for work that has not completed durable finalization yet.
     */
    public static double calculateActiveProgressPercentage(Integer completed, Integer total) {
        return Math.min(MAX_ACTIVE_PROGRESS_PERCENTAGE, calculateProgressPercentage(completed, total));
    }

    public static double normalizeProgressPercentage(Double progressPercentage) {
        if (progressPercentage == null || !Double.isFinite(progressPercentage)) {
            return MIN_PROGRESS_PERCENTAGE;
        }

        double boundedPercentage = Math.max(
                MIN_PROGRESS_PERCENTAGE,
                Math.min(MAX_PROGRESS_PERCENTAGE, progressPercentage)
        );
        return BigDecimal.valueOf(boundedPercentage)
                .setScale(PROGRESS_SCALE, RoundingMode.HALF_UP)
                .doubleValue();
    }

    /**
     * Reserve 100% for a durably completed job. Failed, cancelled, pending, and
     * processing jobs retain their last progress but can never imply success.
     */
    public static double normalizeProgressPercentageForStatus(
            Double progressPercentage,
            GenerationStatus status
    ) {
        if (status == GenerationStatus.COMPLETED) {
            return MAX_PROGRESS_PERCENTAGE;
        }
        return Math.min(MAX_ACTIVE_PROGRESS_PERCENTAGE, normalizeProgressPercentage(progressPercentage));
    }

    /**
     * Detect malformed or legacy persisted values before status mapping normalizes them.
     */
    public ProgressInvariantViolation detectProgressInvariantViolation() {
        if (progressPercentage == null
                || !Double.isFinite(progressPercentage)
                || progressPercentage < MIN_PROGRESS_PERCENTAGE
                || progressPercentage > MAX_PROGRESS_PERCENTAGE) {
            return ProgressInvariantViolation.INVALID_PERCENTAGE;
        }
        if (status == GenerationStatus.COMPLETED && progressPercentage < MAX_PROGRESS_PERCENTAGE) {
            return ProgressInvariantViolation.COMPLETED_BELOW_100;
        }
        if (status != GenerationStatus.COMPLETED && progressPercentage >= MAX_PROGRESS_PERCENTAGE) {
            return ProgressInvariantViolation.NON_COMPLETED_AT_100;
        }
        return null;
    }

    private void recalculateProgressPercentage() {
        if (status == GenerationStatus.COMPLETED) {
            progressPercentage = MAX_PROGRESS_PERCENTAGE;
            return;
        }

        double calculatedProgress;
        if (totalTasks != null && totalTasks > 0) {
            calculatedProgress = calculateActiveProgressPercentage(completedTasks, totalTasks);
        } else if (totalChunks != null && totalChunks > 0) {
            calculatedProgress = calculateActiveProgressPercentage(processedChunks, totalChunks);
        } else {
            calculatedProgress = MIN_PROGRESS_PERCENTAGE;
        }

        double currentProgress = normalizeProgressPercentageForStatus(progressPercentage, status);
        progressPercentage = normalizeProgressPercentageForStatus(
                Math.max(currentProgress, calculatedProgress),
                status
        );
    }

    public enum ProgressInvariantViolation {
        INVALID_PERCENTAGE,
        COMPLETED_BELOW_100,
        NON_COMPLETED_AT_100
    }

    /**
     * Check if the job has billing activity
     */
    public boolean hasBillingActivity() {
        return billingState != null && !billingState.isNone();
    }

    /**
     * Check if tokens are currently reserved for this job
     */
    public boolean hasReservedTokens() {
        return billingState != null && billingState.isReserved();
    }

    /**
     * Check if tokens have been committed for this job
     */
    public boolean hasCommittedTokens() {
        return billingState != null && billingState.isCommitted();
    }

    public void captureGenerationTariff(
            String tariffVersion,
            long baseTokens,
            BigDecimal tokensPerThousandCharacters,
            long quotedContentCharacters,
            int quotedQuestionTypeCount
    ) {
        if (tariffVersion == null || tariffVersion.isBlank()) {
            throw new IllegalArgumentException("tariffVersion must not be blank");
        }
        if (baseTokens < 0L) {
            throw new IllegalArgumentException("baseTokens must not be negative");
        }
        if (tokensPerThousandCharacters == null || tokensPerThousandCharacters.signum() <= 0) {
            throw new IllegalArgumentException("tokensPerThousandCharacters must be greater than zero");
        }
        if (quotedContentCharacters < 0L) {
            throw new IllegalArgumentException("quotedContentCharacters must not be negative");
        }
        if (quotedQuestionTypeCount < 0) {
            throw new IllegalArgumentException("quotedQuestionTypeCount must not be negative");
        }

        this.billingTariffVersion = tariffVersion;
        this.billingBaseTokens = baseTokens;
        this.billingTokensPerThousandCharacters = tokensPerThousandCharacters;
        this.billingQuotedContentCharacters = quotedContentCharacters;
        this.billingQuotedQuestionTypeCount = quotedQuestionTypeCount;
    }

    public boolean hasGenerationTariffSnapshot() {
        return billingTariffVersion != null
                && !billingTariffVersion.isBlank()
                && billingBaseTokens != null
                && billingBaseTokens >= 0L
                && billingTokensPerThousandCharacters != null
                && billingTokensPerThousandCharacters.signum() > 0
                && billingQuotedContentCharacters != null
                && billingQuotedContentCharacters >= 0L
                && billingQuotedQuestionTypeCount != null
                && billingQuotedQuestionTypeCount >= 0;
    }

    public void recordProviderUsage(Long tokens) {
        if (tokens == null) {
            if (providerUsageState != ProviderUsageState.LEGACY_REVIEW) {
                providerUsageState = ProviderUsageState.INCOMPLETE;
            }
            return;
        }
        if (tokens < 0L) {
            throw new IllegalArgumentException("provider LLM tokens must not be negative");
        }
        providerLlmTokens = Math.addExact(providerLlmTokens == null ? 0L : providerLlmTokens, tokens);
        if (providerUsageState == ProviderUsageState.NOT_RECORDED) {
            providerUsageState = ProviderUsageState.COMPLETE;
        }
    }

    public void markProviderAttemptStarted() {
        if (providerUsageState != ProviderUsageState.LEGACY_REVIEW) {
            providerUsageState = ProviderUsageState.INCOMPLETE;
        }
    }

    public void reconcileProviderUsageCompleteness(boolean allAttemptsReported) {
        if (providerUsageState != ProviderUsageState.LEGACY_REVIEW) {
            providerUsageState = allAttemptsReported
                    ? ProviderUsageState.COMPLETE
                    : ProviderUsageState.INCOMPLETE;
        }
    }

    /**
     * Compatibility helper for legacy in-memory callers. Production provider
     * accounting uses {@code ProviderUsageService} with a durable attempt ID.
     */
    public void addProviderLlmTokens(long tokens) {
        recordProviderUsage(tokens);
    }

    public boolean requiresLegacyMeteringReview() {
        return providerUsageState == ProviderUsageState.LEGACY_REVIEW;
    }

    /**
     * Check if the reservation has expired
     */
    public boolean isReservationExpired() {
        return reservationExpiresAt != null && LocalDateTime.now().isAfter(reservationExpiresAt);
    }

    /**
     * Get the remaining time until reservation expires (in seconds)
     */
    public Long getReservationTimeRemainingSeconds() {
        if (reservationExpiresAt == null) {
            return null;
        }
        LocalDateTime now = LocalDateTime.now();
        if (now.isAfter(reservationExpiresAt)) {
            return 0L;
        }
        return Duration.between(now, reservationExpiresAt).getSeconds();
    }

    /**
     * Add a billing idempotency key to the job's audit trail
     */
    public void addBillingIdempotencyKey(String operation, String key) {
        if (key == null || key.isBlank()) {
            return;
        }
        
        try {
            ObjectMapper mapper = new ObjectMapper();
            Map<String, String> keys = new HashMap<>();
            
            // Parse existing keys if present
            if (billingIdempotencyKeys != null && !billingIdempotencyKeys.isBlank()) {
                keys = mapper.readValue(billingIdempotencyKeys, Map.class);
            }
            
            // Add new key
            keys.put(operation, key);
            
            // Serialize back to JSON
            billingIdempotencyKeys = mapper.writeValueAsString(keys);
        } catch (Exception e) {
            // If JSON parsing fails, create a simple map with the new key
            billingIdempotencyKeys = "{\"" + operation + "\":\"" + key + "\"}";
        }
    }

    /**
     * Get a billing idempotency key by operation
     */
    public String getBillingIdempotencyKey(String operation) {
        if (billingIdempotencyKeys == null || billingIdempotencyKeys.isBlank()) {
            return null;
        }
        
        try {
            ObjectMapper mapper = new ObjectMapper();
            Map<String, String> keys = mapper.readValue(billingIdempotencyKeys, Map.class);
            return keys.get(operation);
        } catch (Exception e) {
            return null;
        }
    }
}
