package uk.gegc.quizmaker.features.attempt.api;

import com.fasterxml.jackson.annotation.JsonInclude;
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
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.attempt.application.AssignedCompletionActivityService;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService.AssignedActivityCommand;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Key;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping(value = "/api/v2/attempts/assignments/{assignmentId}/activities/{activityId}", produces = "application/json")
@ConditionalOnProperty(name = "quizmaker.attempts.ungraded-participant-enabled", havingValue = "true")
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "400", description = "Invalid request", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
@ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
@ApiResponse(responseCode = "404", description = "Assignment or activity unavailable to the current learner", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
@ApiResponse(responseCode = "409", description = "Stale publication, closed start window, missing notice, capacity or command conflict", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
@ApiResponse(responseCode = "422", description = "Unsupported saved activity version or content", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
@ApiResponse(responseCode = "503", description = "Starts paused or unavailable. For an uncertain start, retry the original command.",
        headers = @io.swagger.v3.oas.annotations.headers.Header(name = "Retry-After", description = "900 seconds when new starts are paused",
                schema = @Schema(type = "integer")),
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
public class AssignedCompletionActivityController {
    private final AssignedCompletionActivityService activities;
    private final AttemptStartService starts;

    public AssignedCompletionActivityController(AssignedCompletionActivityService activities, AttemptStartService starts) {
        this.activities = activities;
        this.starts = starts;
    }

    @PostMapping(value = "/preview", consumes = "application/json")
    @Operation(operationId = "previewAssignedCompletionActivity", summary = "Get the assigned participation requirements and notice",
            description = """
                    Online only. Requires ATTEMPT_READ for the exact assignment, captured roster membership and current organization
                    membership where applicable. Returns the immutable requirements and an assignment-scoped notice without opening
                    an attempt. Display the notice before sending its server-issued ID and version to the start operation.
                    """)
    @ApiResponse(responseCode = "200", description = "Applicable requirements, UTC closing instant and privacy notice",
            content = @Content(schema = @Schema(implementation = PreviewResponse.class), examples = @ExampleObject(value = """
                    {"activityId":"11111111-1111-4111-8111-111111111111","quizRevisionId":"22222222-2222-4222-8222-222222222222","title":"Week one reflection",
                     "closesAt":"2026-12-22T18:00:00Z","noticeId":"33333333-3333-4333-8333-333333333333","noticeVersion":1,
                     "questionCount":2,"optionalQuestionCount":1,"requiredQuestionRevisionIds":["44444444-4444-4444-8444-444444444444"],
                     "notice":"Your answers are checked and discarded. Your participation and completion are recorded. This activity has no score or grade. An authorized teacher can see your name, status, completion time and how many questions you answered out of the total. Teachers cannot see your individual answers or question-by-question progress."}
                    """)))
    public ResponseEntity<PreviewResponse> preview(@PathVariable UUID assignmentId, @PathVariable UUID activityId,
            @Valid @RequestBody @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = PreviewRequest.class), examples = @ExampleObject(value = """
                            {"assignmentPublicationId":"44444444-4444-4444-8444-444444444444","assignmentPublicationNumber":1}
                            """))) PreviewRequest request) {
        var preview = activities.preview(new Reference(assignmentId, request.assignmentPublicationId(), request.assignmentPublicationNumber()), activityId);
        var publication = preview.publication();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new PreviewResponse(publication.id(),
                publication.quizRevisionId(), preview.title(), preview.closesAt(), preview.noticeId(), publication.noticeVersion(), publication.questionCount(),
                publication.questionCount() - publication.requirements().size(), publication.requiredQuestionRevisionIds(), preview.notice()));
    }

    @PostMapping(consumes = "application/json")
    @Operation(operationId = "startAssignedCompletionActivity", summary = "Start or reopen the assigned completion-only activity",
            description = """
                    Online only. Requires ATTEMPT_CREATE for the exact assignment and current roster and scope authority.
                    New participation uses the current assignment version and UTC start window [opensAt, closesAt).
                    One attempt is created per learner and assignment publication. An authorized learner can reopen that attempt
                    after the start window closes. Closing does not submit or time the attempt. Use the existing participant view,
                    response and confirmed submit operations. This activity uses no assessment allowance.
                    Repeat the same key and body to recover the original acknowledgement. A new key with the same valid notice can
                    return the saved start and has replayed=false. Changed inputs under a used key conflict after scope checks.
                    """)
    @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true,
            schema = @Schema(type = "string", minLength = 1, maxLength = 200, pattern = "^[!-~]+$"))
    @ApiResponse(responseCode = "200", description = "Committed, reopened or replayed start",
            content = @Content(schema = @Schema(implementation = StartResponse.class), examples = @ExampleObject(value = """
                    {"attemptId":"55555555-5555-4555-8555-555555555555","formId":"66666666-6666-4666-8666-666666666666",
                     "quizRevisionId":"22222222-2222-4222-8222-222222222222","stateVersion":1,"replayed":false}
                    """)))
    public ResponseEntity<StartResponse> start(@PathVariable UUID assignmentId, @PathVariable UUID activityId,
            WebRequest http, @Valid @RequestBody @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = StartRequest.class), examples = @ExampleObject(value = """
                            {"assignmentPublicationId":"44444444-4444-4444-8444-444444444444","assignmentPublicationNumber":1,
                             "noticeId":"33333333-3333-4333-8333-333333333333","noticeVersion":1}
                            """))) StartRequest request) {
        var keys = http.getHeaderValues("Idempotency-Key");
        var key = Key.from(keys != null && keys.length == 1 ? keys[0] : null);
        var reference = new Reference(assignmentId, request.assignmentPublicationId(), request.assignmentPublicationNumber());
        var result = starts.startAssignedCompletionActivity(new AssignedActivityCommand(reference, activityId,
                request.noticeId(), request.noticeVersion(), key));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new StartResponse(result.attemptId(),
                result.formId(), result.quizRevisionId(), result.stateVersion(), result.replayed(), result.warning()));
    }

    @Schema(name = "AssignedCompletionActivityPreviewRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record PreviewRequest(@NotNull UUID assignmentPublicationId, @NotNull @Positive Integer assignmentPublicationNumber) {
        @Override public String toString() { return "AssignedCompletionActivityPreviewRequest[redacted]"; }
    }

    @Schema(name = "AssignedCompletionActivityStartRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record StartRequest(@NotNull UUID assignmentPublicationId, @NotNull @Positive Integer assignmentPublicationNumber,
            @NotNull UUID noticeId, @NotNull @Positive Integer noticeVersion) {
        @Override public String toString() { return "AssignedCompletionActivityStartRequest[redacted]"; }
    }

    @Schema(name = "AssignedCompletionActivityPreview")
    public record PreviewResponse(UUID activityId, UUID quizRevisionId, String title, Instant closesAt, UUID noticeId, int noticeVersion,
            int questionCount, int optionalQuestionCount, List<UUID> requiredQuestionRevisionIds, String notice) {
        @Override public String toString() { return "AssignedCompletionActivityPreview[redacted]"; }
    }

    @Schema(name = "AssignedCompletionActivityStartAcknowledgement")
    public record StartResponse(UUID attemptId, UUID formId, UUID quizRevisionId, long stateVersion, boolean replayed,
            @JsonInclude(JsonInclude.Include.NON_NULL) AttemptStartService.Warning warning) {
        @Override public String toString() { return "AssignedCompletionActivityStartAcknowledgement[redacted]"; }
    }
}
