package uk.gegc.quizmaker.features.quiz.api.dto.imports;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.UUID;

@Schema(name = "ImportErrorDto", description = "Error details for a single imported item")
public record ImportErrorDto(
    int index,
    UUID itemId,
    String field,
    @Schema(description = "Safe details for the affected quiz. Technical failures use fixed messages.")
    String message,
    @Schema(description = "A business validation category, ImportConflict for contention or stale scope, "
            + "DataIntegrityViolationException for a storage constraint, or ImportFailed for other technical failures.",
            example = "ImportConflict")
    String code
) {
}
