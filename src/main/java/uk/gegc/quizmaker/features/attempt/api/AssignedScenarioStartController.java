package uk.gegc.quizmaker.features.attempt.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService.AssignmentCommand;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService.Warning;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Key;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;

import java.time.Instant;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.INVALID_INPUT;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.require;

@RestController
@ConditionalOnProperty(name = "quizmaker.attempts.assigned-scenario-start-enabled", havingValue = "true")
@RequestMapping(value = "/api/v2/attempts/assignments", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Attempts v2")
@SecurityRequirement(name = "bearerAuth")
public class AssignedScenarioStartController {
    private final AttemptStartService starts;

    public AssignedScenarioStartController(AttemptStartService starts) {
        this.starts = starts;
    }

    @PostMapping(value = "/{assignmentId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "startAssignedScenario", summary = "Start a published assigned scenario",
            description = """
                    Online only. Requires an active authenticated learner in the captured roster with current
                    ATTEMPT_CREATE for the exact assignment and organization membership where applicable.
                    The saved closing instant is the UTC attempt deadline. The server delivers the first item
                    and persists progress. Read the attempt to retrieve the delivered item and allowed actions.
                    New starts require the current publication, an open entry window and enabled participant
                    view, response, progress and submission. Repeat the same key and body after a lost response
                    to retrieve the original attempt with current access, including during a start pause.
                    """,
            parameters = @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true,
                    schema = @Schema(type = "string", format = "uuid"), description = "Single UUID. Reuse for exact retries."))
    @ApiResponse(responseCode = "200", description = "Committed or replayed assigned scenario start.",
            content = @Content(schema = @Schema(implementation = Acknowledgement.class),
                    examples = @ExampleObject(value = """
                            {"attemptId":"11111111-1111-4111-8111-111111111111",
                             "formId":"22222222-2222-4222-8222-222222222222",
                             "quizRevisionId":"33333333-3333-4333-8333-333333333333",
                             "stateVersion":1,"deadline":"2026-12-19T18:00:00Z","replayed":false}
                            """)))
    @ApiResponse(responseCode = "400", description = "Malformed reference or key.", content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = PublicPracticeStartProblem.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required.", content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = PublicPracticeStartProblem.class)))
    @ApiResponse(responseCode = "404", description = "Assignment unavailable to the current learner.", content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = PublicPracticeStartProblem.class)))
    @ApiResponse(responseCode = "409", description = "Entry closed, version stale, limit reached, command conflict or start in progress.", content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = PublicPracticeStartProblem.class)))
    @ApiResponse(responseCode = "422", description = "Unsupported saved scenario.", content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = PublicPracticeStartProblem.class)))
    @ApiResponse(responseCode = "503", description = "Start paused, retryable, unavailable or unconfirmed. Retry the original command.",
            headers = @Header(name = "Retry-After", description = "900 seconds for TARGET_EXECUTION_TEMPORARILY_PAUSED",
                    schema = @Schema(type = "integer")), content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = PublicPracticeStartProblem.class)))
    public ResponseEntity<Acknowledgement> start(@PathVariable UUID assignmentId,
            @Parameter(hidden = true) @RequestHeader(name = "Idempotency-Key", required = false) String[] keys,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = Request.class),
                            examples = @ExampleObject(value = """
                                    {"publicationId":"44444444-4444-4444-8444-444444444444","publicationNumber":1}
                                    """)))
            @Valid @RequestBody Request request) {
        var started = starts.startAssignedScenario(new AssignmentCommand(1,
                new Reference(assignmentId, request.publicationId(), request.publicationNumber()), key(keys)));
        var result = started.result();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Acknowledgement(result.attemptId(),
                result.formId(), result.quizRevisionId(), result.stateVersion(), started.deadline(), result.replayed(), result.warning()));
    }

    private static Key key(String[] keys) {
        require(keys != null && keys.length == 1 && keys[0].length() == 36, INVALID_INPUT);
        try {
            var uuid = UUID.fromString(keys[0]);
            require(uuid.toString().equalsIgnoreCase(keys[0]), INVALID_INPUT);
            return Key.from(uuid.toString());
        } catch (IllegalArgumentException invalid) {
            throw new AttemptStartException(INVALID_INPUT);
        }
    }

    @Schema(name = "AssignedScenarioStartRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record Request(@NotNull UUID publicationId,
                          @NotNull @Positive @Schema(description = "Immutable publication number returned by publish.")
                          Integer publicationNumber) {
        @Override public String toString() { return "AssignedScenarioStartRequest[redacted]"; }
    }

    @Schema(name = "AssignedScenarioStartAcknowledgement")
    public record Acknowledgement(@NotNull UUID attemptId, @NotNull UUID formId, @NotNull UUID quizRevisionId,
                                  long stateVersion, @NotNull Instant deadline, boolean replayed,
                                  @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                                  Warning warning) {
        @Override public String toString() { return "AssignedScenarioStartAcknowledgement[redacted]"; }
    }
}
