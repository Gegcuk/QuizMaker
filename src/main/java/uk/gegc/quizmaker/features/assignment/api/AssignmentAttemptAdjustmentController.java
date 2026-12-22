package uk.gegc.quizmaker.features.assignment.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAttemptAdjustmentService;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAttemptAdjustmentService.Command;

import static uk.gegc.quizmaker.features.assignment.api.AssignmentPublishController.IDEMPOTENCY_KEY;
import static uk.gegc.quizmaker.features.assignment.api.AssignmentPublishController.canonicalUuid;
import static uk.gegc.quizmaker.features.assignment.api.AssignmentPublishController.commandId;

@RestController
@ConditionalOnProperty(name = {AssignmentDraftController.ENABLED_PROPERTY, AssignmentAttemptAdjustmentController.ENABLED_PROPERTY},
        havingValue = "true")
@RequestMapping(value = AssignmentDraftController.PATH, produces = MediaType.APPLICATION_JSON_VALUE)
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "200", description = "Committed adjustment or authorized exact replay.",
        content = @Content(schema = @Schema(implementation = AssignmentAttemptAdjustmentController.AdjustmentAcknowledgement.class)))
@ApiResponse(responseCode = "400", description = "Invalid request, missing confirmation, or amount outside the supported range.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "401", description = "Authentication required.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "403", description = "Assignment owner lacks the operation permission.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "404", description = "Assignment, learner or committed start unavailable in the authorized scope.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "409", description = "Stale version, changed command, or start already restored.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "422", description = "Current assignment does not accept a new formal exam adjustment.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "503", description = "Outcome unavailable. Retry with the original key and body.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
public class AssignmentAttemptAdjustmentController {
    public static final String ENABLED_PROPERTY = "quizmaker.assignments.attempt-adjustments-enabled";
    private final AssignmentAttemptAdjustmentService service;

    public AssignmentAttemptAdjustmentController(AssignmentAttemptAdjustmentService service) { this.service = service; }

    @PostMapping(value = "/{assignmentId}/extra-attempt-grants", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "grantFormalExamAttempts", summary = "Give an enrolled learner additional exam attempts",
            description = "Requires ASSIGNMENT_MANAGE_ATTEMPTS for the exact assignment and scope. Use amount 1 to grant one "
                    + "additional attempt, including before the first start. Online only. New commands must arrive before "
                    + "the effective exam close and match its current version. An exact retry with the same UUID key and body "
                    + "returns the committed receipt after rechecking current access. The receipt is not authorization to start.")
    public ResponseEntity<AdjustmentAcknowledgement> grant(
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String assignmentId,
            @RequestHeader(IDEMPOTENCY_KEY) @Parameter(description = "One UUID idempotency key.") String[] keys,
            @Valid @RequestBody @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(
                    examples = @ExampleObject(name = "Grant one additional attempt", value = """
                            {"learnerId":"551c6604-99bd-41bc-9094-f40823d9ca09","expectedVersion":4,
                            "amount":1,"confirmed":true,"reason":"One additional assessment opportunity"}
                            """))) GrantRequest request) {
        return adjust(new Command(canonicalUuid(assignmentId), canonicalUuid(request.learnerId()), commandId(keys),
                request.expectedVersion(), request.amount(), null, null, request.reason(), request.confirmed()));
    }

    @PostMapping(value = "/{assignmentId}/attempt-restorations", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "restoreFormalExamAttempt", summary = "Restore a committed attempt lost to a verified platform fault",
            description = "Requires scoped ASSIGNMENT_MANAGE_ATTEMPTS or ATTEMPT_RESTORE_PLATFORM_FAULT. Confirm that the "
                    + "documented incident affected this learner's identified committed start. Credit that start once. "
                    + "Online only, before the effective close for new commands. An exact retry with the same UUID key "
                    + "and body rechecks current access and returns the original receipt.")
    public ResponseEntity<AdjustmentAcknowledgement> restore(
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String assignmentId,
            @RequestHeader(IDEMPOTENCY_KEY) @Parameter(description = "One UUID idempotency key.") String[] keys,
            @Valid @RequestBody @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(
                    examples = @ExampleObject(name = "Restore the attempt linked to a verified incident", value = """
                            {"learnerId":"551c6604-99bd-41bc-9094-f40823d9ca09","expectedVersion":4,
                            "attemptId":"12ad289d-a3de-4d81-ba29-6a16659b6aeb","incidentReference":"INC-347",
                            "confirmed":true,"reason":"Verified interrupted exam execution"}
                            """))) RestorationRequest request) {
        return adjust(new Command(canonicalUuid(assignmentId), canonicalUuid(request.learnerId()), commandId(keys),
                request.expectedVersion(), 1, canonicalUuid(request.attemptId()), request.incidentReference(),
                request.reason(), request.confirmed()));
    }

    private ResponseEntity<AdjustmentAcknowledgement> adjust(Command command) {
        var result = service.adjust(command);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new AdjustmentAcknowledgement(result.adjustmentId(), result.remainingAttempts()));
    }

    @Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record GrantRequest(@NotBlank @Schema(format = "uuid") String learnerId, @NotNull @Positive Long expectedVersion,
            @NotNull @Positive Long amount, @NotNull @AssertTrue Boolean confirmed, @NotBlank @Size(max = 256) String reason) {
        @Override public String toString() { return "FormalExamGrantRequest[redacted]"; }
    }

    @Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record RestorationRequest(@NotBlank @Schema(format = "uuid") String learnerId,
            @NotNull @Positive Long expectedVersion, @NotBlank @Schema(format = "uuid") String attemptId,
            @NotBlank @Size(max = 128) String incidentReference,
            @NotNull @AssertTrue Boolean confirmed, @NotBlank @Size(max = 256) String reason) {
        @Override public String toString() { return "FormalExamRestorationRequest[redacted]"; }
    }

    public record AdjustmentAcknowledgement(UUID adjustmentId,
            @Schema(description = "Remaining attempts at adjustment commit. Active attempts, cooldown, capacity and exam access still govern starts.",
                    minimum = "0") long remainingAttempts) {
        @Override public String toString() { return "FormalExamAdjustmentAcknowledgement[redacted]"; }
    }
}
