package uk.gegc.quizmaker.features.attempt.api;

import com.fasterxml.jackson.annotation.JsonInclude;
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
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService.AssignmentCommand;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService.Warning;

@RestController
@RequestMapping("/api/v2/attempts/assignments")
@ConditionalOnProperty(name = "quizmaker.attempts.formal-exam-flow-enabled", havingValue = "true")
@Tag(name = "Attempts v2")
@SecurityRequirement(name = "bearerAuth")
public class FormalExamStartController {
    private final AttemptStartService starts;
    private final boolean newStartsEnabled;

    public FormalExamStartController(AttemptStartService starts, Environment environment) {
        this.starts = starts;
        newStartsEnabled = startsEnabled(environment);
    }

    static boolean startsEnabled(Environment environment) {
        return "true".equalsIgnoreCase(environment.getProperty("quizmaker.attempt-expiry.enabled"))
                && List.of("formal-exam-start-enabled", "formal-exam-results-enabled", "flat-delivery-enabled", "participant-view-enabled",
                "navigation-commands-enabled", "response-acceptance-enabled", "submission-enabled").stream()
                .allMatch(property -> "true".equalsIgnoreCase(environment.getProperty("quizmaker.attempts." + property)));
    }

    @PostMapping(value = "/{assignmentId}/formal", consumes = "application/json", produces = "application/json")
    @Operation(operationId = "startFormalExamAttempt", summary = "Start or recover an assigned formal exam",
            description = """
                    Online only. Requires current ATTEMPT_CREATE for the exact assignment and captured roster,
                    including current organization membership where applicable. The saved publication supplies the form,
                    personal allowance, timer and result release. Read the participant view
                    for the saved deadline and current state. For a certificate exam, check the opportunity before
                    starting. To accept the disclosed risk of replacing the selected score, send its server-issued
                    riskOfferId. Omitting it starts an ordinary attempt. No client policy or timing overrides are accepted.
                    Fresh starts also require current ATTEMPT_READ for that scope, the current publication and an open
                    window. Certificate policies with separate approval return 422 START_UNSUPPORTED_CAPABILITY for a new start.
                    Repeat the original key and body after a lost acknowledgement. With current start access,
                    exact replay works during a new-start pause
                    and after publication replacement. Disabling the flow removes this operation from discovery.
                    """)
    @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true,
            schema = @Schema(type = "string", format = "uuid"), description = "One UUID. Reuse for exact retries.")
    @ApiResponse(responseCode = "200", description = "Committed start or exact replay", content = @Content(
            schema = @Schema(implementation = Acknowledgement.class), examples = @ExampleObject(value = """
                    {"attemptId":"11111111-1111-1111-8111-111111111111","formId":"22222222-2222-4222-8222-222222222222",
                     "quizRevisionId":"33333333-3333-4333-8333-333333333333","stateVersion":1,"replayed":false}
                    """)))
    @ApiResponse(responseCode = "400", description = "Invalid reference, body or key", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = org.springframework.http.ProblemDetail.class)))
    @ApiResponse(responseCode = "404", description = "Formal assignment unavailable to the current learner", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
    @ApiResponse(responseCode = "409", description = "Stale publication, closed entry, exhausted allowance, active attempt or command conflict",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
    @ApiResponse(responseCode = "422", description = "Unsupported saved formal policy or contract", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
    @ApiResponse(responseCode = "503", description = "Starts paused, storage unavailable or outcome unknown. Retry the original request.",
            headers = @Header(name = "Retry-After", description = "900 seconds for TARGET_EXECUTION_TEMPORARILY_PAUSED",
                    schema = @Schema(type = "integer", example = "900")), content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
    public ResponseEntity<Acknowledgement> start(@PathVariable UUID assignmentId,
            @Parameter(hidden = true) @RequestHeader(name = "Idempotency-Key", required = false) String[] keys,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = Request.class), examples = @ExampleObject(value = """
                            {"publicationId":"44444444-4444-4444-8444-444444444444","publicationNumber":1}
                            """)))
            @Valid @RequestBody Request request) {
        var result = starts.startFormalExam(new AssignmentCommand(1,
                new Reference(assignmentId, request.publicationId(), request.publicationNumber()),
                AssignmentStartKey.parse(keys), request.riskOfferId()), newStartsEnabled);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Acknowledgement(result.attemptId(),
                result.formId(), result.quizRevisionId(), result.stateVersion(), result.replayed(), result.warning()));
    }

    @Schema(name = "FormalExamStartRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record Request(@NotNull UUID publicationId, @NotNull @Positive Integer publicationNumber,
                          @Schema(description = "Explicit acceptance of the currently disclosed risk offer.") UUID riskOfferId) {
        public Request(UUID publicationId, Integer publicationNumber) {
            this(publicationId, publicationNumber, null);
        }
        @Override public String toString() { return "FormalExamStartRequest[redacted]"; }
    }

    @Schema(name = "FormalExamStartAcknowledgement")
    public record Acknowledgement(@NotNull UUID attemptId, @NotNull UUID formId, @NotNull UUID quizRevisionId,
                                  long stateVersion, boolean replayed, @JsonInclude(JsonInclude.Include.NON_NULL) Warning warning) {
        @Override public String toString() { return "FormalExamStartAcknowledgement[redacted]"; }
    }
}
