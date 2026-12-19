package uk.gegc.quizmaker.features.attempt.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.WebRequest;
import jakarta.validation.Validator;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.UngradedParticipantService;
import uk.gegc.quizmaker.features.attempt.application.BranchParticipantService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.attempt.api.dto.*;
import uk.gegc.quizmaker.features.attempt.application.ResponseAcceptanceService;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;

@RestController
@RequestMapping("/api/v2/attempts")
@Tag(name = "Policy-driven Attempts")
@ConditionalOnProperty(name = "quizmaker.attempts.response-acceptance-enabled", havingValue = "true")
public class ResponseAcceptanceController {
    private final ResponseAcceptanceService responses;
    private final ObjectMapper json;
    private final Optional<UngradedParticipantService> ungraded;
    private final Validator validator;
    private final Optional<BranchParticipantService> branching;

    public ResponseAcceptanceController(ResponseAcceptanceService responses, ObjectMapper json,
            Optional<UngradedParticipantService> ungraded, Validator validator,
            Optional<BranchParticipantService> branching) {
        this.responses = responses;
        this.json = json;
        this.ungraded = ungraded;
        this.validator = validator;
        this.branching = branching;
    }

    @PostMapping(value = "/{attemptId}/responses", produces = "application/json", consumes = "application/json")
    @Operation(operationId = "acceptAttemptResponse", summary = "Accept one immutable response",
            description = "Requires authentication, ATTEMPT_CREATE and the bound participant. Formal exams require current access to the captured assignment publication. " +
                    "Practice requires current quiz ownership or full question editing authority. " +
                    "Online immediate-lock answers follow the saved delivery policy. In ONE_AT_A_TIME delivery, a fresh answer must target the current delivered item. " +
                    "For prepared sectioned practice, fresh answers require the active section and saved delivery of the item. The acknowledgement carries no item feedback. " +
                    "A fresh answer for a timed attempt must reach the server before its saved effective deadline. When branching is enabled, only questions already delivered on the bound " +
                    "scenario path accept responses. Uses saved form-item and option UUIDs, never display positions. " +
                    "The expectedStateVersion is the optimistic counter returned by the attempt view. The exact case-sensitive Idempotency-Key " +
                    "contains 1–200 printable ASCII characters without whitespace and is scoped to the authenticated user. Identical retries return " +
                    "the original acceptance/version after current authorization; changed key input or a second answer conflicts. Reuse the exact " +
                    "request after an unknown outcome. No automatic retries or partial writes. The five baseline response families, OPEN and MATCHING; arrays at most 100, " +
                    "strings at most 10000 characters and normalized response JSON at most 65536 UTF-8 bytes. Empty multi-choice/order/gap arrays retain v1 validation semantics. " +
                    "Enabled personal practice may include feedback after acceptance. No final result is released. Legacy /answers remains unchanged. " +
                    "The route is disabled by default. Practice activation follows #609 and formal exam activation follows #668.",
            parameters = @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true,
                    description = "Exact opaque command identity; do not reuse for different input", schema = @Schema(type = "string")),
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Committed acceptance or identical replay", content = @Content(
            schema = @Schema(implementation = AcceptedResponseAcknowledgement.class), examples = {@ExampleObject(name = "withheld", value = """
            {"attemptId":"00000000-0000-0000-0000-000000000001","acceptedResponseId":"00000000-0000-0000-0000-000000000003","stateVersion":2,"replayed":false}
            """), @ExampleObject(name = "practiceReplay", value = """
            {"attemptId":"00000000-0000-0000-0000-000000000001","acceptedResponseId":"00000000-0000-0000-0000-000000000003","stateVersion":2,"replayed":true,
             "feedback":{"correctness":true,"score":1,"possible":1,"correctAnswer":{"kind":"BOOLEAN","answer":true},"explanation":"Paris is the capital of France."}}
            """)}))
    @ApiResponse(responseCode = "400", description = "Malformed request or key", content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "404", description = "Absent, foreign, legacy or inaccessible attempt/item", content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "409", description = "Stale/inactive/locked, conflicting replay, busy or expired receipt", content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "Invalid response or unsupported saved contract. A confirmed field error identifies the accessible form item and its response control.",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ResponseAcceptanceProblem.class),
                    examples = @ExampleObject(name = "invalidSelectedOption", value = """
                    {"type":"https://quizzence.com/docs/errors/invalid-argument","title":"Unprocessable Entity","status":422,
                     "detail":"Response command could not be accepted","instance":"/api/v2/attempts/00000000-0000-0000-0000-000000000001/responses",
                     "code":"RESPONSE_INVALID_INPUT","timestamp":"2026-11-06T12:00:00Z",
                     "invalidField":{"formItemId":"00000000-0000-0000-0000-000000000002","field":"SELECTED_OPTION_ID"}}
                    """)))
    @ApiResponse(responseCode = "500", description = "Inconsistent saved evidence", content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "503", description = "Storage unavailable, retryable transaction or unknown commit outcome", content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<?> accept(@PathVariable UUID attemptId,
            WebRequest http,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    schema = @Schema(implementation = AcceptResponseRequest.class), examples = @ExampleObject(value = """
                    {"formItemId":"00000000-0000-0000-0000-000000000002","expectedStateVersion":1,"response":{"type":"TRUE_FALSE","answer":true}}
                    """))) @RequestBody AcceptResponseRequest request) {
        if (!validator.validate(request).isEmpty()) throw new ResponseAcceptanceJsonConfig.InvalidRequest();
        var key = CommandReceipt.Key.from(StringUtils.arrayToCommaDelimitedString(http.getHeaderValues("Idempotency-Key")));
        var command = new ResponseAcceptanceService.Command(attemptId, request.formItemId(), request.expectedStateVersion(),
                key, request.response().type(), json.valueToTree(request.response()));
        var participation = ungraded.flatMap(service -> service.accept(command));
        if (participation.isPresent()) return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(participation.get());
        var result = branching.flatMap(service -> service.accept(command)).orElseGet(() -> responses.accept(command));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(AcceptedResponseAcknowledgement.from(result));
    }
}
