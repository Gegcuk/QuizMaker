package uk.gegc.quizmaker.features.attempt.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Instant;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy.CompletionMode;
import uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService;
import uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.Progress;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import uk.gegc.quizmaker.features.attempt.domain.repository.FormalExamOpportunityRepository.Closure;

@RestController
@Validated
@RequestMapping("/api/v2/attempts/assignments/{assignmentId}/formal/opportunity")
@ConditionalOnProperty(name = "quizmaker.attempts.formal-exam-flow-enabled", havingValue = "true")
@Tag(name = "Attempts v2")
@SecurityRequirement(name = "bearerAuth")
@ApiResponses({
    @ApiResponse(responseCode = "200", description = "Current authenticated learner's opportunity", content = @Content(
            mediaType = "application/json", schema = @Schema(implementation = FormalExamOpportunityController.OpportunityResponse.class))),
    @ApiResponse(responseCode = "400", description = "Invalid reference, command or key", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class))),
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = org.springframework.http.ProblemDetail.class))),
    @ApiResponse(responseCode = "404", description = "Assignment unavailable to this participant", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class))),
    @ApiResponse(responseCode = "409", description = "Stale publication, no permitted action or conflicting command", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class))),
    @ApiResponse(responseCode = "422", description = "Unsupported formal exam contract", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class))),
    @ApiResponse(responseCode = "503", description = "Current examination facts unavailable", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
})
public class FormalExamOpportunityController {
    private final FormalExamOpportunityService opportunities;

    public FormalExamOpportunityController(FormalExamOpportunityService opportunities) {
        this.opportunities = opportunities;
    }

    @GetMapping
    @Operation(operationId = "readFormalExamOpportunity", summary = "Read the current learner's exam opportunity",
            description = "Requires current start and read access to the exact published assignment. "
                    + "The current score is private and omitted before official release unless earlyScore was explicitly enabled. "
                    + "Automatic closure evidence and result-dependent action hints are omitted until pass/fail disclosure is permitted. "
                    + "The first-start-relative window cannot restart on a later attempt.")
    public ResponseEntity<OpportunityResponse> read(@PathVariable UUID assignmentId, @RequestParam UUID publicationId,
            @RequestParam @Positive int publicationNumber) {
        AttemptStartException.require(publicationNumber > 0, AttemptStartException.Reason.INVALID_INPUT);
        return response(opportunities.read(new Reference(assignmentId, publicationId, publicationNumber)));
    }

    @PostMapping("/risk-offers")
    @Operation(operationId = "offerFormalExamRiskRetake", summary = "Show the current score and a fixed risk-retake deadline",
            description = "Requires current authorization, a configured risk retake and a selected score. "
                    + "A valid risk-retake result will replace the selected result even if it is lower. "
                    + "Certificate policies with separate approval return 422 START_UNSUPPORTED_CAPABILITY. "
                    + "The offer spends no attempt. Pass its ID on start only after accepting this consequence.")
    public ResponseEntity<OpportunityResponse> offer(@PathVariable UUID assignmentId, @Valid @RequestBody Publication request) {
        return response(opportunities.offerRisk(request.reference(assignmentId)));
    }

    @PostMapping("/finalize")
    @Operation(operationId = "finalizeFormalExamOpportunity", summary = "Finish a learner-choice certificate exam",
            description = "Irreversibly closes remaining ordinary starts for the current learner. Requires a prior committed "
                    + "start and no active attempt. A new finalization returns 409 when attempts are exhausted and pass/fail disclosure "
                    + "is still restricted. Repeat the same publication and UUID Idempotency-Key after response loss.")
    public ResponseEntity<OpportunityResponse> finalizeExam(@PathVariable UUID assignmentId,
            @Valid @RequestBody Publication request, @RequestHeader("Idempotency-Key") String[] keys) {
        AssignmentStartKey.parse(keys);
        return response(opportunities.finalizeOpportunity(request.reference(assignmentId), UUID.fromString(keys[0])));
    }

    private static ResponseEntity<OpportunityResponse> response(Progress result) {
        var risk = result.riskOffer();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new OpportunityResponse(result.completionMode(),
                result.remainingAttempts(), result.closesAt(), result.finalizedAt(), result.closure(),
                result.canContinue(), result.canFinalize(), result.currentScoreBasisPoints(),
                risk == null ? null : new RiskOfferResponse(risk.id(), risk.deadline(), RiskEffect.REPLACES_EVEN_IF_LOWER)));
    }

    @Schema(name = "FormalExamOpportunityPublication", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record Publication(@NotNull UUID publicationId, @NotNull @Positive Integer publicationNumber) {
        Reference reference(UUID assignmentId) { return new Reference(assignmentId, publicationId, publicationNumber); }
        @Override public String toString() { return "FormalExamOpportunityPublication[redacted]"; }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "FormalExamOpportunity")
    public record OpportunityResponse(CompletionMode completionMode, @NotNull Long remainingAttempts,
            @NotNull Instant closesAt, Instant finalizedAt, Closure closure,
            @Schema(description = "Omitted when availability depends on an undisclosed examination outcome.") Boolean canContinue,
            @Schema(description = "Omitted when availability depends on an undisclosed examination outcome.") Boolean canFinalize,
            @Schema(minimum = "0", maximum = "10000") Integer currentScoreBasisPoints, RiskOfferResponse riskOffer) {
        @Override public String toString() { return "FormalExamOpportunity[redacted]"; }
    }

    public enum RiskEffect { REPLACES_EVEN_IF_LOWER }

    @Schema(name = "FormalExamRiskOffer")
    public record RiskOfferResponse(@NotNull UUID id, @NotNull Instant deadline, @NotNull RiskEffect effect) {
        @Override public String toString() { return "FormalExamRiskOffer[redacted]"; }
    }
}
