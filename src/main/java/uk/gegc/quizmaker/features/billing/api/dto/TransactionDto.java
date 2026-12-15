package uk.gegc.quizmaker.features.billing.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.gegc.quizmaker.features.billing.domain.model.TokenTransactionSource;
import uk.gegc.quizmaker.features.billing.domain.model.TokenTransactionType;

import java.time.LocalDateTime;
import java.util.UUID;

public record TransactionDto(
        UUID id,
        UUID userId,
        TokenTransactionType type,
        TokenTransactionSource source,
        @Schema(description = "Whole billing tokens. A transcription reserve has zero debit.") long amountTokens,
        @Schema(nullable = true, description = "For transcription, an opaque billing reference shared by related movements")
        String refId,
        @Schema(nullable = true) String idempotencyKey,
        @Schema(nullable = true) Long balanceAfterAvailable,
        @Schema(nullable = true) Long balanceAfterReserved,
        @Schema(nullable = true) String metaJson,
        LocalDateTime createdAt
) {
    @Override public String toString() { return "TransactionDto[redacted]"; }
}

