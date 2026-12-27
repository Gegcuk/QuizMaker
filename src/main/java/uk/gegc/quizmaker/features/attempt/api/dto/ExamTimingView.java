package uk.gegc.quizmaker.features.attempt.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService.ExamTiming;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.TimingPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming;

@Schema(name = "FormalExamTiming", description = "Terms at preview or start. A preview reserves no time. "
        + "Show the shorter available time when cappedByClose is true. UTC deadline, no grace.")
public record ExamTimingView(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1", maximum = "1") int version,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1") long nominalSeconds,
        @NotNull @Schema(description = "Seconds available at the sampled instant, including fractional seconds.") BigDecimal availableSeconds,
        @NotNull Instant deadline,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean cappedByClose) {
    public static ExamTimingView from(ExamTiming timing) {
        var available = timing.availableAtStart();
        var seconds = BigDecimal.valueOf(available.getSeconds()).add(BigDecimal.valueOf(available.getNano(), 9));
        return new ExamTimingView(1, timing.nominalDuration().getSeconds(), seconds, timing.deadline(), timing.cappedByClose());
    }

    public static ExamTimingView captured(TimingPolicy original, Instant startedAt) {
        var deadline = AttemptTiming.calculateDeadlines(original, startedAt).effectiveDeadline();
        var available = Duration.between(startedAt, deadline);
        return from(new ExamTiming(original.duration(), available, deadline, available.compareTo(original.duration()) < 0));
    }

    @Override public String toString() { return "FormalExamTiming[redacted]"; }
}
