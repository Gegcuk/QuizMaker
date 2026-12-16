package uk.gegc.quizmaker.features.attempt.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;

@Schema(name = "BatchAnswerSubmissionRequest", description = "Atomic v1 submission in ALL_AT_ONCE mode. Each item selects its own optional feedback.")
public record BatchAnswerSubmissionRequest(
        @Schema(description = "Each item must be a non-null answer. A null item rejects the entire batch with 400.",
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotEmpty(message = "At least one answer must be submitted")
        List<@NotNull(message = "Answer must not be null") @Valid AnswerSubmissionRequest> answers
) {
}
