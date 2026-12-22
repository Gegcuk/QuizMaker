package uk.gegc.quizmaker.features.assignment.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.assignment.application.AssignmentDeadlineService;
import uk.gegc.quizmaker.features.assignment.application.AssignmentDeadlineService.ActiveAttemptOutcomes;
import uk.gegc.quizmaker.features.assignment.application.AssignmentDeadlineService.Command;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;

import static uk.gegc.quizmaker.features.assignment.api.AssignmentPublishController.IDEMPOTENCY_KEY;
import static uk.gegc.quizmaker.features.assignment.api.AssignmentPublishController.canonicalUuid;
import static uk.gegc.quizmaker.features.assignment.api.AssignmentPublishController.commandId;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.INVALID_INPUT;

@RestController
@ConditionalOnProperty(name = {AssignmentDraftController.ENABLED_PROPERTY, AssignmentDeadlineController.ENABLED_PROPERTY},
        havingValue = "true")
@RequestMapping(value = AssignmentDraftController.PATH, produces = MediaType.APPLICATION_JSON_VALUE)
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "200", description = "Committed decision or authorized exact replay.",
        content = @Content(schema = @Schema(implementation = AssignmentDeadlineController.DeadlineAcknowledgement.class)))
@ApiResponse(responseCode = "400", description = "Invalid request, time, or idempotency key.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "401", description = "Authentication required.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "403", description = "Verified assignment owner lacks the required permission.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "404", description = "Assignment or attempt unavailable in the current scope.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "409", description = "Stale version or conflicting command key.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "422", description = "Current formal exam or attempt is not open to extension.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "503", description = "Outcome unavailable. Retry the original key and body.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
public class AssignmentDeadlineController {
    public static final String ENABLED_PROPERTY = "quizmaker.assignments.deadline-extensions-enabled";
    private static final String UTC = "\\d{4}-\\d{2}-\\d{2}T(?:[01]\\d|2[0-3]):[0-5]\\d:[0-5]\\d(?:\\.\\d{1,6})?Z";
    private final AssignmentDeadlineService service;

    public AssignmentDeadlineController(AssignmentDeadlineService service) { this.service = service; }

    @PostMapping(value = "/{assignmentId}/deadline-extensions", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "extendFormalExamDeadline", summary = "Extend the closing time of an open formal exam",
            description = "Requires current ASSIGNMENT_EXTEND_DEADLINE for the exact assignment and scope. "
                    + "Existing active attempts keep their deadlines unless explicitly included. "
                    + "For an inclusive command, counts describe the decision at commit, including expired attempts queued for completion. "
                    + "Unreleased results observe the new closing time. Online only. Retry using the same UUID key and body.")
    public ResponseEntity<DeadlineAcknowledgement> extendExam(
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String assignmentId,
            @RequestHeader(IDEMPOTENCY_KEY) String[] keys,
            @Valid @RequestBody @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(
                    examples = @ExampleObject(name = "Extend the exam and include active attempts", value = """
                            {"expectedVersion":7,"newClosesAt":"2027-01-07T18:30:00Z",
                            "includeActiveAttempts":true,"reason":"Classroom network interruption"}
                            """))) ExamExtensionRequest request) {
        return extend(new Command(canonicalUuid(assignmentId), null, commandId(keys), request.expectedVersion(),
                parse(request.newClosesAt()), request.includeActiveAttempts(), request.reason()));
    }

    @PostMapping(value = "/{assignmentId}/attempts/{attemptId}/time-extensions", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "extendFormalExamAttemptTime", summary = "Extend one active learner's personal exam time",
            description = "Requires current ATTEMPT_EXTEND_TIME for the exact assignment and scope. The captured assignment "
                    + "limit still caps the effective deadline. Online only. Retry using the same UUID key and body.")
    public ResponseEntity<DeadlineAcknowledgement> extendAttempt(
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String assignmentId,
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String attemptId,
            @RequestHeader(IDEMPOTENCY_KEY) String[] keys,
            @Valid @RequestBody @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(
                    examples = @ExampleObject(name = "Extend one learner's time", value = """
                            {"expectedVersion":8,"newPersonalDeadline":"2027-01-07T18:40:00Z",
                            "reason":"Verified workstation interruption"}
                            """))) AttemptExtensionRequest request) {
        return extend(new Command(canonicalUuid(assignmentId), canonicalUuid(attemptId), commandId(keys),
                request.expectedVersion(), parse(request.newPersonalDeadline()), false, request.reason()));
    }

    private ResponseEntity<DeadlineAcknowledgement> extend(Command command) {
        var result = service.extend(command);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new DeadlineAcknowledgement(
                result.version(), result.examClosesAt(), result.earliestReleaseAt(), result.attemptDeadline(),
                result.activeAttemptOutcomes()));
    }

    private static Instant parse(String value) {
        try { return Instant.parse(value); }
        catch (DateTimeParseException failure) { throw new AssignmentPublicationException(INVALID_INPUT); }
    }

    public record ExamExtensionRequest(@NotNull @Positive Long expectedVersion,
            @NotBlank @Pattern(regexp = UTC) @Schema(format = "date-time") String newClosesAt,
            @Schema(defaultValue = "false") boolean includeActiveAttempts,
            @NotBlank @Size(max = 256) String reason) {
        @Override public String toString() { return "ExamExtensionRequest[redacted]"; }
    }

    public record AttemptExtensionRequest(@NotNull @Positive Long expectedVersion,
            @NotBlank @Pattern(regexp = UTC) @Schema(format = "date-time") String newPersonalDeadline,
            @NotBlank @Size(max = 256) String reason) {
        @Override public String toString() { return "AttemptExtensionRequest[redacted]"; }
    }

    public record DeadlineAcknowledgement(long version, Instant examClosesAt, Instant earliestReleaseAt,
            @Schema(nullable = true, description = "Effective deadline of an individually adjusted attempt, when applicable.")
            Instant attemptDeadline,
            @JsonInclude(JsonInclude.Include.NON_NULL)
            @Schema(description = "Decision-time counts for an inclusive exam extension. Extended and unchanged describe "
                    + "effective deadlines of still-open attempts. Pending expiry counts elapsed attempts queued for completion. "
                    + "Absent on older receipts and operations that did not include active attempts.")
            ActiveAttemptOutcomes activeAttemptOutcomes) { }
}
