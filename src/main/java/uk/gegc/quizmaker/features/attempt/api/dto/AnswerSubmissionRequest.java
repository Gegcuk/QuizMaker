package uk.gegc.quizmaker.features.attempt.api.dto;

import uk.gegc.quizmaker.features.question.application.QuestionContracts;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

@com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
@Schema(
        name = "AnswerSubmissionRequest",
        description = "Submit a v1 answer. Preferences only narrow eligible feedback after acceptance. Null or absent preferences default to false."
)
public record AnswerSubmissionRequest(
        @Schema(
                description = "UUID of the question to answer",
                requiredMode = Schema.RequiredMode.REQUIRED,
                example = "3fa85f64-5717-4562-b3fc-2c963f66afa6"
        )
        @NotNull(message = "Question ID is required")
        UUID questionId,

        @Schema(
                description = "The actual response payload for the question",
                requiredMode = Schema.RequiredMode.REQUIRED,
                example = "{\"answer\":true}"
        )
        @NotNull(message = "Response payload must not be null")
        JsonNode response,

        @Schema(
                deprecated = true, defaultValue = "false", types = {"boolean", "null"},
                description = "Request isCorrect for this accepted answer.",
                example = "false"
        )
        Boolean includeCorrectness,

        @Schema(
                deprecated = true, defaultValue = "false", types = {"boolean", "null"},
                description = "Request correctAnswer for this accepted item.",
                example = "false"
        )
        Boolean includeCorrectAnswer,

        @Schema(
                deprecated = true, defaultValue = "false", types = {"boolean", "null"},
                description = "Request the authored explanation if available.",
                example = "false"
        )
        Boolean includeExplanation
) {
    public AnswerSubmissionRequest {
        // Default values for optional fields
        if (includeCorrectness == null) {
            includeCorrectness = false;
        }
        if (includeCorrectAnswer == null) {
            includeCorrectAnswer = false;
        }
        if (includeExplanation == null) {
            includeExplanation = false;
        }
    }
    /** Optional wire metadata; absence is the legacy v1 contract. */
    @com.fasterxml.jackson.annotation.JsonSetter("contractVersion")
    public void acceptContractVersion(com.fasterxml.jackson.databind.JsonNode version) {
        QuestionContracts.requireVersion(version);
    }

}
