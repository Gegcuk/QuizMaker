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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.question.application.QuestionBulkDeleteService;

import java.util.List;
import java.util.UUID;

import static uk.gegc.quizmaker.features.question.application.QuestionBulkDeleteService.MAX_QUESTIONS;

@RestController
@Tag(name = "Questions")
@SecurityRequirement(name = "bearerAuth")
public class QuestionBulkDeleteController {
    private final QuestionBulkDeleteService service;

    public QuestionBulkDeleteController(QuestionBulkDeleteService service) {
        this.service = service;
    }

    @PostMapping("/api/v1/questions/bulk-delete")
    @Operation(operationId = "bulkDeleteQuestions", summary = "Delete owned draft questions in one batch",
            description = """
                    Online only. Requires QUESTION_DELETE and confirmed source ownership of every question.
                    A question may be detached or linked only to the caller's unpublished DRAFT quizzes without
                    attempts or a moderation lock. Published question revisions and questions with saved answers
                    are protected.
                    All requested questions are marked deleted in one transaction. A rejected batch changes none.
                    After an uncertain 503 outcome, read current state before retrying the original request.
                    If it already committed, repeating it returns 404 because the questions are deleted.
                    """)
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = BulkQuestionDeleteRequest.class),
                    examples = @ExampleObject(name = "Delete two draft questions", value = """
                            {"questionIds":["e52ac464-8eea-45fa-ac07-9c08150d64b1","d5bc39e8-fbd2-4d77-8a56-9346d1c37a44"]}
                            """)))
    @ApiResponse(responseCode = "200", description = "Every requested question was deleted",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = BulkQuestionDeleteResponse.class),
                    examples = @ExampleObject(name = "Two deleted questions", value = "{\"deletedCount\":2}")))
    @ApiResponse(responseCode = "400", description = "Invalid request or duplicate question IDs",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "403", description = "QUESTION_DELETE is required",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "404", description = "At least one question is missing, deleted, or outside the caller's authority",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "409", description = "The batch contains protected questions or conflicts with a concurrent change",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "415", description = "Content-Type must be application/json",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "503", description = "Persistence unavailable or the commit outcome is unknown",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<BulkQuestionDeleteResponse> bulkDelete(@Valid @RequestBody BulkQuestionDeleteRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new BulkQuestionDeleteResponse(service.delete(request.questionIds())));
    }

    @Schema(name = "BulkQuestionDeleteRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
            requiredProperties = "questionIds", description = "A JSON object of at most 8192 bytes.")
    public record BulkQuestionDeleteRequest(
            @NotNull @Size(min = 1, max = MAX_QUESTIONS)
            @ArraySchema(minItems = 1, maxItems = MAX_QUESTIONS, uniqueItems = true)
            List<@NotNull UUID> questionIds) {
        @Override
        public String toString() {
            return "BulkQuestionDeleteRequest[redacted]";
        }
    }

    @Schema(name = "BulkQuestionDeleteResponse", requiredProperties = "deletedCount")
    public record BulkQuestionDeleteResponse(@Schema(minimum = "1", maximum = "50") int deletedCount) { }
}
