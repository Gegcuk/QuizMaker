package uk.gegc.quizmaker.features.question.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.question.application.QuestionBulkUpdateService;
import uk.gegc.quizmaker.features.question.application.QuestionBulkUpdateService.Outcome;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;

import java.util.List;
import java.util.UUID;

import static uk.gegc.quizmaker.features.question.application.QuestionBulkUpdateService.MAX_QUESTIONS;
import static uk.gegc.quizmaker.features.question.application.QuestionBulkUpdateService.MAX_TAGS;

@RestController
@Tag(name = "Questions")
@SecurityRequirement(name = "bearerAuth")
public class QuestionBulkUpdateController {
    private static final String REQUEST_EXAMPLE = """
            {"questionIds":["e52ac464-8eea-45fa-ac07-9c08150d64b1","d5bc39e8-fbd2-4d77-8a56-9346d1c37a44"],
             "difficulty":"HARD","addTagIds":["2fdd58fe-c9c5-4896-bff0-fb3635cf69f0"]}
            """;
    private static final String RESPONSE_EXAMPLE = """
            {"items":[{"questionId":"e52ac464-8eea-45fa-ac07-9c08150d64b1","outcome":"UPDATED"},
                      {"questionId":"d5bc39e8-fbd2-4d77-8a56-9346d1c37a44","outcome":"NOT_FOUND"}]}
            """;

    private final QuestionBulkUpdateService updates;

    public QuestionBulkUpdateController(QuestionBulkUpdateService updates) {
        this.updates = updates;
    }

    @PatchMapping("/api/v1/questions/bulk-update")
    @Operation(operationId = "bulkUpdateQuestions", summary = "Update difficulty and add tags to questions",
            description = """
                    Online only. Requires QUESTION_UPDATE. Each question must be editable through all its active
                    linked quizzes, or through confirmed source ownership when it has no active quiz.
                    QUIZ_MODERATE and QUESTION_ADMIN permit scoped editing under the existing moderation rules.
                    Supply a difficulty, tag IDs to add, or both. Tags already attached are retained. Each
                    question commits independently and the response preserves request order. NOT_FOUND covers
                    missing, deleted and inaccessible questions. CONFLICT is retryable. TAGS_UNAVAILABLE means
                    a requested tag disappeared during the batch. UNAVAILABLE includes an uncertain commit
                    outcome. Read current state before retrying an uncertain write if another editor may
                    have changed it. Repeating an add does not duplicate a tag. This operation has no
                    idempotency key. Published revisions remain fixed.
                    """)
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = BulkQuestionUpdateRequest.class),
                    examples = @ExampleObject(name = "Set difficulty and add a tag", value = REQUEST_EXAMPLE)))
    @ApiResponse(responseCode = "200", description = "One outcome per question, including partial success",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = BulkQuestionUpdateResponse.class),
                    examples = @ExampleObject(name = "Partial success", value = RESPONSE_EXAMPLE)))
    @ApiResponse(responseCode = "400", description = "Invalid request, duplicate IDs or unavailable tag before processing",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "403", description = "QUESTION_UPDATE is required",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "415", description = "Content-Type must be application/json",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "503", description = "Persistence unavailable before processing began",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<BulkQuestionUpdateResponse> bulkUpdate(@Valid @RequestBody BulkQuestionUpdateRequest request) {
        var items = updates.update(request.questionIds(), request.difficulty(), request.addTagIds()).stream()
                .map(item -> new BulkQuestionUpdateItem(item.questionId(), item.outcome())).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new BulkQuestionUpdateResponse(items));
    }

    @Schema(name = "BulkQuestionUpdateRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
            description = "A JSON object of at most 8192 bytes. Supply a difficulty, nonempty addTagIds, or both.")
    public record BulkQuestionUpdateRequest(
            @NotNull @Size(min = 1, max = MAX_QUESTIONS)
            @ArraySchema(minItems = 1, maxItems = MAX_QUESTIONS, uniqueItems = true)
            List<@NotNull UUID> questionIds,
            @Schema(description = "Legacy difficulty. Absent, null or the current category preserves the exact grade. A different category conflicts for grade 1 or 5.")
            Difficulty difficulty,
            @Size(min = 1, max = MAX_TAGS)
            @ArraySchema(minItems = 1, maxItems = MAX_TAGS, uniqueItems = true,
                    arraySchema = @Schema(description = "Existing tags to add. Absent or null leaves tags unchanged."))
            List<@NotNull UUID> addTagIds) {
        @Override
        public String toString() {
            return "BulkQuestionUpdateRequest[redacted]";
        }
    }

    @Schema(name = "BulkQuestionUpdateResponse", requiredProperties = "items")
    public record BulkQuestionUpdateResponse(
            @ArraySchema(minItems = 1, maxItems = MAX_QUESTIONS) List<BulkQuestionUpdateItem> items) { }

    @Schema(name = "BulkQuestionUpdateItem", requiredProperties = {"questionId", "outcome"})
    public record BulkQuestionUpdateItem(UUID questionId, Outcome outcome) {
        @Override
        public String toString() {
            return "BulkQuestionUpdateItem[" + outcome + "]";
        }
    }
}
