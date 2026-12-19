package uk.gegc.quizmaker.features.attempt.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.WebRequest;
import uk.gegc.quizmaker.features.attempt.application.CompletionActivityStartService;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Key;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v2/attempts/quizzes/{quizId}/activities/{publicationId}")
@ConditionalOnProperty(name = "quizmaker.attempts.ungraded-participant-enabled", havingValue = "true")
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "400", description = "Invalid request", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
@ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
@ApiResponse(responseCode = "404", description = "Activity or current resource authority unavailable", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
@ApiResponse(responseCode = "409", description = "Stale publication, missing notice proof, conflicting key or in-progress command", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
@ApiResponse(responseCode = "422", description = "Unsupported saved activity version or content", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
@ApiResponse(responseCode = "503", description = "Starts paused or outcome unavailable. For uncertain starts retry the original command.", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
public class CompletionActivityStartController {
    private final CompletionActivityStartService activities;

    public CompletionActivityStartController(CompletionActivityStartService activities) {
        this.activities = activities;
    }

    @PostMapping(value = "/preview", produces = "application/json")
    @Operation(operationId = "previewCompletionActivity", summary = "Get participation requirements and notice",
            description = """
                    Online only. Requires ATTEMPT_READ and current quiz ownership or full question and answer editing rights.
                    Returns the notice for this participant and exact current activity publication without starting an attempt.
                    Display the notice before starting. Repeating preview returns the same notice ID for this publication.
                    The notice ID establishes presentation evidence only in this authenticated participant and publication scope.
                    """)
    @ApiResponse(responseCode = "200", description = "Applicable requirements and notice",
            content = @Content(schema = @Schema(implementation = PreviewResponse.class), examples = @ExampleObject(value = """
                    {"publicationId":"e926159a-55b8-4479-8f05-9471ff878a63",
                     "quizRevisionId":"3ca35091-d961-484a-8529-2350672c2202","noticeVersion":1,
                     "noticeId":"40cf0d2a-fa5a-4455-ad6b-7d03357bfae1","questionCount":2,
                     "requiredQuestionRevisionIds":["98c06f85-ebb1-4640-af5d-bb9dda35bf08"],
                     "notice":"Your answers are checked and discarded. Your participation and completion are recorded. This activity has no score or grade."}
                    """)))
    public ResponseEntity<PreviewResponse> preview(@PathVariable UUID quizId, @PathVariable UUID publicationId) {
        var preview = activities.preview(quizId, publicationId);
        var p = preview.publication();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new PreviewResponse(
                p.id(), p.quizRevisionId(), p.noticeVersion(), preview.noticeId(), p.questionCount(),
                p.requiredQuestionRevisionIds(), preview.notice()));
    }

    @PostMapping(consumes = "application/json", produces = "application/json")
    @Operation(operationId = "startCompletionActivity", summary = "Start or recover a completion-only attempt",
            description = """
                    Online only. Requires ATTEMPT_CREATE and current quiz ownership or full question and answer editing
                    rights. Send the server-issued notice ID and version after displaying the notice from preview.
                    A mismatched or unissued notice returns START_NOTICE_REQUIRED for a fresh eligible start.
                    The exact key, quiz, activity publication and body recover the original attempt and initial state version
                    after republication or a new-start pause, subject to current access and the canonical receipt lifecycle.
                    Changed inputs under a used key conflict. Use GET /api/v2/attempts/{attemptId} for live state.
                    The start uses no assessment allowance.
                    """)
    @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true,
            schema = @Schema(type = "string", minLength = 1, maxLength = 200, pattern = "^[!-~]+$"))
    @ApiResponse(responseCode = "200", description = "Committed start or exact replay",
            content = @Content(schema = @Schema(implementation = StartResponse.class), examples = @ExampleObject(value = """
                    {"attemptId":"381b2195-d70d-4c53-b3cd-ea643df8eb94","formId":"7c993006-1b5d-4d7c-9673-8b547d3f98f7",
                     "quizRevisionId":"3ca35091-d961-484a-8529-2350672c2202","stateVersion":1,"replayed":false}
                    """)))
    public ResponseEntity<StartResponse> start(@PathVariable UUID quizId, @PathVariable UUID publicationId, WebRequest http,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    schema = @Schema(implementation = StartRequest.class), examples = @ExampleObject(value = """
                            {"noticeId":"40cf0d2a-fa5a-4455-ad6b-7d03357bfae1","noticeVersion":1}
                            """)))
            @Valid @RequestBody StartRequest request) {
        var keys = http.getHeaderValues("Idempotency-Key");
        var key = Key.from(keys != null && keys.length == 1 ? keys[0] : null);
        var attempt = activities.start(new CompletionActivityStartService.Command(quizId, publicationId,
                request.noticeId(), request.noticeVersion(), key));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new StartResponse(attempt.attemptId(),
                attempt.formId(), attempt.quizRevisionId(), attempt.stateVersion(), attempt.replayed()));
    }

    @Schema(name = "CompletionActivityPreview")
    public record PreviewResponse(UUID publicationId, UUID quizRevisionId, int noticeVersion, UUID noticeId,
            int questionCount, List<UUID> requiredQuestionRevisionIds, String notice) {
        @Override public String toString() { return "CompletionActivityPreview[redacted]"; }
    }

    @Schema(name = "StartCompletionActivityRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record StartRequest(@NotNull UUID noticeId, @NotNull @Positive Integer noticeVersion) {
        @Override public String toString() { return "StartCompletionActivityRequest[redacted]"; }
    }

    @Schema(name = "CompletionActivityStartAcknowledgement")
    public record StartResponse(UUID attemptId, UUID formId, UUID quizRevisionId, long stateVersion, boolean replayed) {
        @Override public String toString() { return "CompletionActivityStartAcknowledgement[redacted]"; }
    }
}
