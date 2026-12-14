package uk.gegc.quizmaker.features.billing.application;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

import java.math.BigDecimal;

/**
 * Billing configuration (token accounting parameters).
 */
@Configuration
@ConfigurationProperties(prefix = "billing")
@Validated
@Data
public class BillingProperties {
    /**
     * Conversion ratio: 1 billing token = X LLM tokens (ceil rounding).
     */
    @Positive
    private long tokenToLlmRatio = 1000L;

    /**
     * Safety factor to apply to estimates (>= 1.0; e.g., 1.2).
     */
    @DecimalMin("1.0")
    private double safetyFactor = 1.2d;

    /**
     * Reservation TTL in minutes before auto-expire and release.
     */
    @Positive
    private int reservationTtlMinutes = 120;

    /**
     * Single MVP currency code (e.g., usd).
     */
    private String currency = "usd";

    /**
     * Whether to enforce strict amount validation in checkout sessions.
     * When true, amount mismatches will throw exceptions.
     * When false, amount mismatches will only log warnings.
     */
    private boolean strictAmountValidation = true;

    /**
     * Whether to allow negative token balances.
     * When true, users can have negative balances (e.g., from refunds).
     * When false, balances are clamped to zero.
     */
    private boolean allowNegativeBalance = false;

    /**
     * Whether to allow email-based fallback for Stripe customer ownership verification.
     * When true, if customer metadata lacks userId, fall back to matching customer email to user email.
     * When false, require metadata userId match only (more secure, prevents email reuse/aliasing issues).
     */
    private boolean allowEmailFallbackForCustomerOwnership = false;

    /**
     * Reservation sweeper interval in milliseconds.
     * How often the sweeper runs to clean up expired reservations and release their tokens.
     * Default: 60000ms (1 minute).
     */
    @Positive
    private long reservationSweeperMs = 60000L;

    /**
     * Customer-facing quiz-generation pricing. Provider LLM usage remains
     * operational telemetry and is never converted into a customer charge.
     */
    @Valid
    private GenerationPricing generation = new GenerationPricing();

    /** No commercial rate is implied when the transcription tariff is absent. */
    @Valid
    private TranscriptionPricing transcription = new TranscriptionPricing();

    @Data
    public static class TranscriptionPricing {
        // Bind text before numeric conversion so a fractional value cannot be truncated by the binder.
        @Pattern(regexp = "[0-9]{1,19}")
        @Min(1)
        @Max(Long.MAX_VALUE)
        private String tokensPerMinute;
    }

    @Data
    public static class GenerationPricing {

        /**
         * Immutable identifier captured on each generation job. A future tariff
         * may add other inputs without changing already quoted jobs.
         */
        @NotBlank
        private String tariffVersion = "v1-content-length-per-question-type";

        /**
         * Fixed part of a quiz-generation quote. This matches the frontend
         * estimator's base charge before source-content work is added.
         */
        @PositiveOrZero
        private long baseTokens = 3L;

        /**
         * Billing tokens per 1,000 source characters for each requested
         * question type. One provider request is made per type and chunk.
         */
        @DecimalMin(value = "0.0", inclusive = false)
        private BigDecimal tokensPerThousandCharacters = new BigDecimal("0.35");
    }

}
