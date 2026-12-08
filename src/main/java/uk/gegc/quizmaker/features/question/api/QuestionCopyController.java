package uk.gegc.quizmaker.features.question.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.question.application.QuestionCopyService;
import uk.gegc.quizmaker.features.question.application.QuestionCopyService.Scope;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/questions/{questionId}")
@Tag(name = "Questions")
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "400", description = "Invalid command or identifier",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "401", description = "Authentication required",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "404", description = "Operation unavailable in the requested resource scope",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "409", description = "Command identifier reused with different inputs or a retryable write conflict",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "415", description = "The command requires Content-Type application/json",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "503", description = "Persistence unavailable. Retry with the original command and inputs.",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
@RequiredArgsConstructor
public class QuestionCopyController {
    private final QuestionCopyService service;

    @PutMapping(path = "/copy-grants/{recipientId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "grantQuestionCopy", summary = "Grant permission to copy this question in its quiz",
            description = "Online only. The recorded source owner needs QUESTION_READ and QUESTION_UPDATE. The recipient "
                    + "must have both read and authoring access to the exact quiz and QUESTION_READ, QUESTION_CREATE and QUIZ_UPDATE. "
                    + "An exact command retry never reactivates a revoked grant. Changing inputs under the same command ID conflicts.")
    @ApiResponse(responseCode = "204", description = "Grant recorded or an earlier acknowledgement replayed")
    public ResponseEntity<Void> grant(@PathVariable UUID questionId, @PathVariable UUID recipientId,
                                      @Valid @RequestBody QuestionCopyCommand request) {
        service.grant(new Scope(request.quizId(), questionId), recipientId, request.commandId());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping(path = "/copy-grants/{recipientId}/revoke", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "revokeQuestionCopy", summary = "Revoke permission to make new copies",
            description = "Online only. Requires the current recorded source owner, QUESTION_READ and QUESTION_UPDATE. "
                    + "Revocation applies to this question, quiz and recipient, and preserves existing copies. "
                    + "Replaying the exact command does not revoke a newer grant.")
    @ApiResponse(responseCode = "204", description = "Revocation recorded or an earlier acknowledgement replayed")
    public ResponseEntity<Void> revoke(@PathVariable UUID questionId, @PathVariable UUID recipientId,
                                       @Valid @RequestBody QuestionCopyCommand request) {
        service.revoke(new Scope(request.quizId(), questionId), recipientId, request.commandId());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping(path = "/copies", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "createQuestionCopy", summary = "Create an independently editable copy of a question",
            description = "Online only. Requires current read and authoring access to the quiz and QUESTION_READ, QUESTION_CREATE and QUIZ_UPDATE. "
                    + "A new copy requires that exact editable draft quiz. Questions owned by another author require that author's "
                    + "current grant. A new copy attaches only to the specified quiz and does not change any publication. "
                    + "Retry with the same command ID and body to receive the original identifiers while permissions and any required "
                    + "grant still hold. After publication, a public quiz provides the read access needed for an exact retry. "
                    + "Reusing an actor's command ID with different inputs returns 409 after authorization for the requested question.")
    @ApiResponse(responseCode = "201", description = "Editable copy created or its original acknowledgement replayed",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = QuestionCopyResponse.class)))
    @ApiResponse(responseCode = "422", description = "The source content or its retained images cannot be copied",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<QuestionCopyResponse> copy(@PathVariable UUID questionId,
                                                     @Valid @RequestBody QuestionCopyCommand request) {
        var receipt = service.copy(new Scope(request.quizId(), questionId), request.commandId());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(new QuestionCopyResponse(receipt.questionId(), receipt.sourceQuestionRevisionId()));
    }

    @Schema(name = "QuestionCopyCommand", additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
            description = "One JSON object, at most 512 bytes. Duplicate or unknown properties are rejected.")
    public record QuestionCopyCommand(
            @NotNull @Schema(example = "10d72dbf-6ff9-4694-8f84-267ea8038a2a") UUID quizId,
            @NotNull @Schema(example = "7773b594-b0fd-4b1b-b2f7-e3c17dca2618") UUID commandId) {
        @Override public String toString() { return "QuestionCopyCommand[redacted]"; }
    }

    @Schema(name = "QuestionCopyResponse", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record QuestionCopyResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                    example = "6c4f7914-02ef-4c97-a35a-0614f9cb9130") UUID questionId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                    example = "c366c1db-6fc8-4bc4-a661-baa730ac4705") UUID sourceQuestionRevisionId) {
        @Override public String toString() { return "QuestionCopyResponse[redacted]"; }
    }
}
