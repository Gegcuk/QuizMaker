package uk.gegc.quizmaker.features.attempt.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.attempt.api.dto.ExamTimingView;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService.*;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;

@RestController
@RequestMapping("/api/v2/attempts/assignments/{assignmentId}/formal/accommodation")
@ConditionalOnProperty(prefix = "quizmaker.attempts", name = {"formal-exam-flow-enabled", "accommodation-api-enabled"}, havingValue = "true")
@Tag(name = "Attempts v2")
@SecurityRequirement(name = "bearerAuth")
@ApiResponses({
    @ApiResponse(responseCode = "400", description = "Invalid publication, offer or key", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class))),
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = org.springframework.http.ProblemDetail.class))),
    @ApiResponse(responseCode = "404", description = "Exam unavailable to this learner", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class))),
    @ApiResponse(responseCode = "409", description = "Closed, stale publication, limit, capacity or command conflict", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class))),
    @ApiResponse(responseCode = "422", description = "Unsupported exam policy or version", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class))),
    @ApiResponse(responseCode = "503", description = "Temporarily unavailable or unknown outcome. Retry the same request.",
            headers = @Header(name = "Retry-After", description = "900 seconds when new starts are paused",
                    schema = @Schema(type = "integer", example = "900")), content = @Content(
                    mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
})
public class AccommodatedExamController {
    private final AttemptStartService starts;
    private final boolean enabled;

    public AccommodatedExamController(AttemptStartService starts, Environment environment) {
        this.starts = starts;
        this.enabled = FormalExamStartController.startsEnabled(environment);
    }

    @Operation(operationId = "previewAccommodatedExam", summary = "Check the learner's available exam time",
            description = "Online D38 exam only. Requires current ATTEMPT_CREATE and ATTEMPT_READ for the published roster "
                    + "and organization. Reserves no attempt or seat. Show both warnings before accepting. "
                    + "Discard the offer to decline. Use the same key for start. No client timing overrides.")
    @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true, schema = @Schema(type = "string", format = "uuid"))
    @PostMapping(value = "/preview", consumes = "application/json", produces = "application/json")
    @ApiResponse(responseCode = "200", description = "Current terms without reservation", content = @Content(
            schema = @Schema(implementation = Offer.class), examples = @ExampleObject(value = """
                    {"timing":{"version":1,"nominalSeconds":2700,"availableSeconds":1500,
                    "deadline":"2026-11-06T18:00:00Z","cappedByClose":true},"previousIncreaseEnded":false,
                    "offerReference":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
                    """)))
    public ResponseEntity<Offer> preview(@PathVariable UUID assignmentId,
            @Parameter(hidden = true) @RequestHeader(name = "Idempotency-Key", required = false) String[] keys,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    schema = @Schema(implementation = FormalExamOpportunityController.Publication.class),
                    examples = @ExampleObject(value = """
                            {"publicationId":"44444444-4444-4444-8444-444444444444","publicationNumber":1}
                            """)))
            @Valid @RequestBody FormalExamOpportunityController.Publication request) {
        var command = new AssignmentCommand(1, request.reference(assignmentId), AssignmentStartKey.parse(keys));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Offer.from(starts.previewAccommodatedExam(command)));
    }

    @Operation(operationId = "startAccommodatedExam", summary = "Accept the offered time or recover a committed exam",
            description = "Online D38 only. Rechecks current assignment, roster and organization access and eligibility. "
                    + "Send the preview reference only after accepting its timing. CONFIRMATION_REQUIRED spends no attempt. "
                    + "Show the new offer and resubmit its reference with the same key only after explicit agreement. "
                    + "After response loss retry the exact key and body, even while new starts are paused. "
                    + "STARTED includes the original terms. Resume via participant details for the current deadline.")
    @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true, schema = @Schema(type = "string", format = "uuid"))
    @PostMapping(value = "/start", consumes = "application/json", produces = "application/json")
    @ApiResponse(responseCode = "200", description = "Committed attempt or revised offer requiring confirmation",
            content = @Content(schema = @Schema(type = "object", oneOf = {Started.class, Revised.class}), examples = {
                @ExampleObject(name = "revised", value = """
                        {"status":"CONFIRMATION_REQUIRED","offer":{"timing":{"version":1,"nominalSeconds":1800,
                        "availableSeconds":1800,"deadline":"2026-11-06T17:30:00Z","cappedByClose":false},
                        "offerReference":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                        "previousIncreaseEnded":true}}
                        """),
                @ExampleObject(name = "started", value = """
                        {"status":"STARTED","start":{"attemptId":"11111111-1111-1111-8111-111111111111",
                        "formId":"22222222-2222-2222-8222-222222222222","quizRevisionId":"33333333-3333-3333-8333-333333333333",
                        "stateVersion":1,"replayed":false},"timing":{"version":1,"nominalSeconds":1800,
                        "availableSeconds":1800,"deadline":"2026-11-06T17:30:00Z","cappedByClose":false}}
                        """)}))
    public ResponseEntity<Outcome> start(@PathVariable UUID assignmentId,
            @Parameter(hidden = true) @RequestHeader(name = "Idempotency-Key", required = false) String[] keys,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    schema = @Schema(implementation = Confirmation.class), examples = @ExampleObject(value = """
                            {"publicationId":"44444444-4444-4444-8444-444444444444","publicationNumber":1,
                            "offerReference":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
                            """)))
            @Valid @RequestBody Confirmation request) {
        AttemptStartException.require(request.offerReference() != null, AttemptStartException.Reason.INVALID_INPUT);
        var command = new AssignmentCommand(1, new Reference(assignmentId, request.publicationId(), request.publicationNumber()),
                AssignmentStartKey.parse(keys));
        var outcome = starts.startAccommodatedExam(new AccommodatedExamCommand(command, request.offerReference()), enabled);
        var response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        if (outcome instanceof ExamTimingConfirmationRequired revised) {
            return response.body(new Revised("CONFIRMATION_REQUIRED", Offer.from(revised.offer())));
        }
        var committed = (AccommodatedExamStarted) outcome;
        var result = committed.start();
        return response.body(new Started("STARTED", new FormalExamStartController.Acknowledgement(
                result.attemptId(), result.formId(), result.quizRevisionId(), result.stateVersion(), result.replayed(),
                result.warning()), ExamTimingView.from(committed.timing())));
    }

    @Schema(name = "ExamTimeConfirmation", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record Confirmation(@NotNull UUID publicationId, @NotNull @Positive Integer publicationNumber,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, pattern = "^[0-9a-f]{64}$",
                    description = "Opaque server reference from the accepted offer.") String offerReference) {
        @Override public String toString() { return "ExamTimeConfirmation[redacted]"; }
    }

    @Schema(name = "FormalExamTimingOffer")
    public record Offer(@NotNull ExamTimingView timing,
            @NotNull @Schema(pattern = "^[0-9a-f]{64}$") String offerReference,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Show that a previous increase ended.")
            boolean previousIncreaseEnded) {
        static Offer from(ExamTimingOffer offer) {
            return new Offer(ExamTimingView.from(offer.timing()), offer.reference(), offer.previousIncreaseEnded());
        }
        @Override public String toString() { return "FormalExamTimingOffer[redacted]"; }
    }

    public sealed interface Outcome permits Revised, Started { }

    @Schema(name = "ExamTimingConfirmationRequired")
    public record Revised(@NotNull @Schema(allowableValues = "CONFIRMATION_REQUIRED") String status,
                          @NotNull Offer offer) implements Outcome { }

    @Schema(name = "AccommodatedExamStarted")
    public record Started(@NotNull @Schema(allowableValues = "STARTED") String status,
                          @NotNull FormalExamStartController.Acknowledgement start, @NotNull ExamTimingView timing)
            implements Outcome { }
}
