package uk.gegc.quizmaker.features.assignment.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.assignment.application.AssignmentStopService;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentStop;

import static uk.gegc.quizmaker.features.assignment.api.AssignmentPublishController.IDEMPOTENCY_KEY;
import static uk.gegc.quizmaker.features.assignment.api.AssignmentPublishController.canonicalUuid;
import static uk.gegc.quizmaker.features.assignment.api.AssignmentPublishController.commandId;

@RestController
@ConditionalOnProperty(name = {AssignmentDraftController.ENABLED_PROPERTY, AssignmentStopController.ENABLED_PROPERTY}, havingValue = "true")
@RequestMapping(value = AssignmentDraftController.PATH, produces = MediaType.APPLICATION_JSON_VALUE)
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "200", description = "The command has completed. An authorized exact replay returns the recorded outcome.",
        content = @Content(schema = @Schema(implementation = AssignmentStopController.StopAcknowledgement.class)))
@ApiResponse(responseCode = "400", description = "Invalid request, confirmation, identifier, or idempotency key.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "401", description = "Authentication required.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "403", description = "The verified owner in scope lacks a required permission.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "404", description = "Assignment or attempt unavailable in the current scope.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "409", description = "Stale assignment version, conflicting replay, or incompatible current state.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "422", description = "The authorized assignment has no published version to stop.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "500", description = "The stored command or assignment evidence could not be processed.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "503", description = "The outcome could not be confirmed. A bulk command can have committed partial progress. Retry the original request.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
public class AssignmentStopController {
    public static final String ENABLED_PROPERTY = "quizmaker.assignments.stop-enabled";
    private static final String KEY_HELP = "Use one UUID per command. Retry with the same key and body after a 202 or an uncertain outcome.";
    private static final String KEY_EXAMPLE = "55555555-5555-4555-8555-555555555555";
    private static final String CANCEL_EXAMPLE = """
            {"expectedVersion":7,"reasonCode":"INCORRECT_ASSIGNMENT","confirmed":true}
            """;

    private final AssignmentStopService assignments;

    public AssignmentStopController(AssignmentStopService assignments) { this.assignments = assignments; }

    @PostMapping(value = "/{assignmentId}/revoke", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Parameter(name = IDEMPOTENCY_KEY, in = ParameterIn.HEADER, required = true, description = KEY_HELP,
            schema = @Schema(type = "string", format = "uuid"), example = KEY_EXAMPLE)
    @Operation(operationId = "revokeAssignmentAvailability", summary = "Stop new starts for an assignment",
            description = "Requires current ASSIGNMENT_REVOKE for the exact assignment and scope. "
                    + "Existing attempts retain their captured publication and can finish. Online only.")
    public ResponseEntity<StopAcknowledgement> revoke(
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String assignmentId,
            @Parameter(hidden = true) @RequestHeader(name = IDEMPOTENCY_KEY, required = false) String[] keys,
            @Valid @RequestBody @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(
            examples = @ExampleObject(name = "Stop new starts", value = "{\"expectedVersion\":7}"))) RevokeRequest request) {
        return respond(new AssignmentStop.Command(canonicalUuid(assignmentId), commandId(keys), request.expectedVersion(),
                AssignmentStop.Operation.REVOKE, null, null, false));
    }

    @PostMapping(value = "/{assignmentId}/attempts/{attemptId}/emergency-cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Parameter(name = IDEMPOTENCY_KEY, in = ParameterIn.HEADER, required = true, description = KEY_HELP,
            schema = @Schema(type = "string", format = "uuid"), example = KEY_EXAMPLE)
    @Operation(operationId = "emergencyCancelAssignmentAttempt", summary = "Cancel one active assignment attempt",
            description = "Requires current ATTEMPT_EMERGENCY_CANCEL for the exact assignment and scope. "
                    + "A committed cancellation closes the attempt without submission or grading and does not stop other starts. Online only.")
    public ResponseEntity<StopAcknowledgement> cancelAttempt(
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String assignmentId,
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String attemptId,
            @Parameter(hidden = true) @RequestHeader(name = IDEMPOTENCY_KEY, required = false) String[] keys,
            @Valid @RequestBody @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(
                    examples = @ExampleObject(name = "Cancel one active attempt", value = CANCEL_EXAMPLE))) CancellationRequest request) {
        return cancel(assignmentId, canonicalUuid(attemptId), keys, AssignmentStop.Operation.CANCEL_ONE, request);
    }

    @PostMapping(value = "/{assignmentId}/emergency-cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Parameter(name = IDEMPOTENCY_KEY, in = ParameterIn.HEADER, required = true, description = KEY_HELP,
            schema = @Schema(type = "string", format = "uuid"), example = KEY_EXAMPLE)
    @Operation(operationId = "emergencyCancelAssignment", summary = "Close an assignment and cancel its active attempts",
            description = "Requires both current ASSIGNMENT_REVOKE and ATTEMPT_EMERGENCY_CANCEL for the exact assignment and scope. "
                    + "Stops new starts first. Each attempt commits independently. Resend the original key and body until complete. "
                    + "A currently authorized operator can confirm an unfinished operation using a fresh key, the current "
                    + "assignment version and a reason code for the new confirmation. The acknowledgement includes progress from both commands. "
                    + "Terminal attempts are skipped and existing results, certificates and consumed allowances are retained. Online only.")
    @ApiResponse(responseCode = "202", description = "Durable bulk progress. Repeat the original key and body to continue.",
            content = @Content(schema = @Schema(implementation = StopAcknowledgement.class),
                    examples = @ExampleObject(name = "More attempts remain",
                            value = "{\"version\":8,\"complete\":false,\"cancelledCount\":16,\"skippedCount\":0}")))
    public ResponseEntity<StopAcknowledgement> cancelAssignment(
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String assignmentId,
            @Parameter(hidden = true) @RequestHeader(name = IDEMPOTENCY_KEY, required = false) String[] keys,
            @Valid @RequestBody @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(
                    examples = @ExampleObject(name = "Cancel an assignment", value = CANCEL_EXAMPLE))) CancellationRequest request) {
        return cancel(assignmentId, null, keys, AssignmentStop.Operation.CANCEL_ALL, request);
    }

    private ResponseEntity<StopAcknowledgement> cancel(String assignmentId, UUID attemptId, String[] keys,
            AssignmentStop.Operation operation, CancellationRequest request) {
        return respond(new AssignmentStop.Command(canonicalUuid(assignmentId), commandId(keys), request.expectedVersion(),
                operation, attemptId, request.reasonCode(), request.confirmed()));
    }

    private ResponseEntity<StopAcknowledgement> respond(AssignmentStop.Command command) {
        var result = assignments.execute(command);
        return ResponseEntity.status(result.complete() ? HttpStatus.OK : HttpStatus.ACCEPTED).cacheControl(CacheControl.noStore())
                .body(new StopAcknowledgement(result.version(), result.complete(), result.cancelledCount(), result.skippedCount()));
    }

    @Schema(name = "AssignmentRevokeRequest")
    public record RevokeRequest(@NotNull @Positive @Schema(description = "Current assignment row version.") Long expectedVersion) { }

    @Schema(name = "AssignmentEmergencyCancellationRequest")
    public record CancellationRequest(@NotNull @Positive @Schema(description = "Current assignment row version.") Long expectedVersion,
                                      @NotNull AssignmentStop.Reason reasonCode,
                                      @NotNull @AssertTrue @Schema(allowableValues = "true") Boolean confirmed) { }

    @Schema(name = "AssignmentStopAcknowledgement")
    public record StopAcknowledgement(long version, boolean complete, long cancelledCount, long skippedCount) { }
}
