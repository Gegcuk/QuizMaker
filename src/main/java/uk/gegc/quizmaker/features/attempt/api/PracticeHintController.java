package uk.gegc.quizmaker.features.attempt.api;

import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.WebRequest;
import uk.gegc.quizmaker.features.attempt.application.PracticeHintService;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;

@RestController
@RequestMapping("/api/v2/attempts")
@Tag(name = "Policy-driven Attempts")
@ConditionalOnProperty(name = "quizmaker.attempts.practice-feedback-enabled", havingValue = "true")
public class PracticeHintController {
    private final PracticeHintService hints;

    public PracticeHintController(PracticeHintService hints) { this.hints = hints; }

    @Schema(name = "PracticeHintRequest")
    public record PracticeHintRequest(@NotNull UUID formItemId, @NotNull @Min(1) Long expectedStateVersion) {
        @Override public String toString() { return "PracticeHintRequest"; }
    }

    @Schema(name = "PracticeHintAcknowledgement")
    public record PracticeHintAcknowledgement(UUID attemptId, UUID formItemId, long stateVersion, boolean replayed,
                                               @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String hint) {
        @Override public String toString() { return "PracticeHintAcknowledgement"; }
    }

    @PostMapping(value = "/{attemptId}/hints", consumes = "application/json", produces = "application/json")
    @Operation(operationId = "requestPracticeHint", summary = "Request an authored practice hint",
            description = "Online personal practice only. Requires ATTEMPT_CREATE, the authenticated participant and current quiz ownership or full editing rights. "
                    + "Use a visible unanswered saved item and current state version. No score penalty or answer version change. "
                    + "Retry an uncertain outcome with the same body and key. Replay rechecks authority and returns the original version without another use. "
                    + "Changed input conflicts. No client flag enables a restricted hint. Cache-Control: no-store.",
            parameters = @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true,
                    description = "Exact case-sensitive identity scoped to this user", schema = @Schema(type = "string", pattern = "^[!-~]{1,200}$")),
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Hint delivered or replayed", content = @Content(
            schema = @Schema(implementation = PracticeHintAcknowledgement.class), examples = @ExampleObject(value = """
            {"attemptId":"00000000-0000-0000-0000-000000000001","formItemId":"00000000-0000-0000-0000-000000000002","stateVersion":1,"replayed":false,"hint":"The city is on the Seine."}
            """)))
    @ApiResponse(responseCode = "400", description = "Malformed input or key", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "404", description = "Inaccessible attempt, item or hint", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "409", description = "Locked, inactive, stale, busy, expired or conflicting request",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(name = "locked", value = """
                    {"type":"https://quizzence.com/docs/errors/illegal-state","title":"Conflict","status":409,
                     "detail":"Response command could not be accepted","code":"RESPONSE_CONFLICT",
                     "instance":"/api/v2/attempts/00000000-0000-0000-0000-000000000001/hints"}
                    """)))
    @ApiResponse(responseCode = "422", description = "Unsupported saved contract", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "500", description = "Inconsistent evidence", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "503", description = "Unavailable, retryable or unknown outcome", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<PracticeHintAcknowledgement> request(@PathVariable UUID attemptId, WebRequest http,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    schema = @Schema(implementation = PracticeHintRequest.class), examples = @ExampleObject(value = """
                    {"formItemId":"00000000-0000-0000-0000-000000000002","expectedStateVersion":1}
                    """))) @Valid @RequestBody PracticeHintRequest body) {
        var keys = http.getHeaderValues("Idempotency-Key");
        if (keys == null || keys.length != 1) throw new ResponseAcceptanceJsonConfig.InvalidRequest();
        var result = hints.request(new PracticeHintService.Command(attemptId, body.formItemId(),
                body.expectedStateVersion(), CommandReceipt.Key.from(keys[0])));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new PracticeHintAcknowledgement(
                result.attemptId(), result.formItemId(), result.stateVersion(), result.replayed(), result.hint()));
    }
}
