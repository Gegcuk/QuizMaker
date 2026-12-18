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
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;

@RestController
@RequestMapping("/api/v2/attempts")
@ConditionalOnProperty(name = "quizmaker.attempts.practice-flow-enabled", havingValue = "true")
public class PublicPracticeStartController {
    private final AttemptStartService starts;
    private final boolean newStartsEnabled;

    public PublicPracticeStartController(AttemptStartService starts,
            @Value("${quizmaker.attempts.practice-start-enabled:false}") boolean newStartsEnabled) {
        this.starts = starts;
        this.newStartsEnabled = newStartsEnabled;
    }

    @PostMapping(value = "/quizzes/{quizId}", consumes = "application/json", produces = "application/json")
    @Operation(operationId = "startPublicPracticeAttempt", summary = "Start or recover a personal practice attempt",
            description = "Online opt-in to FREE_PRACTICE/v1. Ordinary practice is untimed with the full fixed form and free navigation. "
                    + "Requires ATTEMPT_CREATE and current ownership or full question and answer editing rights for this quiz. "
                    + "A fresh start requires the current exact publication. For a server-prepared sectioned launch, send the "
                    + "structured revision ID and its configured base publication version. The server sets the policy, identity, "
                    + "and form. Sectioned starts return sectionProgressUrl. Its response gives the section version, allowed "
                    + "actions and, when timed, server time and deadline. An untimed section has no section clock. "
                    + "Start and replay never deliver a question. Use the explicit navigation next command for first delivery. "
                    + "After a lost acknowledgement, repeat the same body and case-sensitive key. Exact receipt replay "
                    + "checks current access, works across republication or a new-start pause, and returns the original "
                    + "attempt and initial state version. The receipt is retained until 30 days after terminal completion. "
                    + "Read the participant view for live state. No legacy start is implicit. This operation is absent when "
                    + "the practice flow is disabled. When only new starts are paused, an authorized fresh start returns 503.",
            security = @SecurityRequirement(name = "bearerAuth"))
    @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true,
            schema = @Schema(type = "string", minLength = 1, maxLength = 200, pattern = "^[!-~]+$"),
            description = "One exact key scoped to the authenticated user across v2 commands.")
    @ApiResponse(responseCode = "200", description = "Committed start or exact replay",
            content = @Content(schema = @Schema(implementation = PublicPracticeStartAcknowledgement.class),
                    examples = {@ExampleObject(name = "Flat start", value = """
                            {"attemptId":"f3a904cd-a2f2-45c0-a935-f694356dbf4e",
                             "formId":"a1a185a3-61d8-46c5-9a0a-c70bb6931044",
                             "quizRevisionId":"a34e07ad-79fd-4273-b831-cd03ad9e3d60","stateVersion":1,"replayed":false}
                            """), @ExampleObject(name = "Sectioned start replay", value = """
                            {"attemptId":"f3a904cd-a2f2-45c0-a935-f694356dbf4e",
                             "formId":"a1a185a3-61d8-46c5-9a0a-c70bb6931044",
                             "quizRevisionId":"a34e07ad-79fd-4273-b831-cd03ad9e3d60","stateVersion":1,"replayed":true,
                             "sectionProgressUrl":"/api/v2/attempts/f3a904cd-a2f2-45c0-a935-f694356dbf4e/sections/progress"}
                            """)}))
    @ApiResponse(responseCode = "400", description = "Invalid request or key", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = org.springframework.http.ProblemDetail.class)))
    @ApiResponse(responseCode = "404", description = "Missing or inaccessible quiz publication", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
    @ApiResponse(responseCode = "409", description = "Key conflict, stale publication, busy command, active attempt or expired receipt",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
    @ApiResponse(responseCode = "422", description = "Unsupported saved publication, form or question family",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
    @ApiResponse(responseCode = "503", description = "New starts paused, published case content unavailable, service temporarily "
            + "unavailable, or commit outcome unknown. Keep the original key and body.",
            headers = @Header(name = "Retry-After", description = "900 seconds for TARGET_EXECUTION_TEMPORARILY_PAUSED",
                    schema = @Schema(type = "integer", example = "900")),
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = PublicPracticeStartProblem.class)))
    public ResponseEntity<PublicPracticeStartAcknowledgement> start(@PathVariable UUID quizId, WebRequest http,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    schema = @Schema(implementation = PublicPracticeStartRequest.class), examples = @ExampleObject(value = """
                            {"quizRevisionId":"a34e07ad-79fd-4273-b831-cd03ad9e3d60","publicationVersion":1}
                            """))) @Valid @RequestBody PublicPracticeStartRequest request) {
        var keys = http.getHeaderValues("Idempotency-Key");
        var key = CommandReceipt.Key.from(keys != null && keys.length == 1 ? keys[0] : null);
        var result = starts.startPublicPractice(new AttemptStartService.PublicPracticeCommand(quizId,
                request.quizRevisionId(), request.publicationVersion(), key), newStartsEnabled);
        String progressUrl = result.sectioned() ? "/api/v2/attempts/" + result.attemptId() + "/sections/progress" : null;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new PublicPracticeStartAcknowledgement(
                result.attemptId(), result.formId(), result.quizRevisionId(), result.stateVersion(), result.replayed(), progressUrl));
    }

    @Schema(name = "PublicPracticeStartRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record PublicPracticeStartRequest(
            @NotNull @Schema(example = "a34e07ad-79fd-4273-b831-cd03ad9e3d60") UUID quizRevisionId,
            @NotNull @Positive @Schema(example = "1") Long publicationVersion) {
        @Override public String toString() { return "PublicPracticeStartRequest[redacted]"; }
    }

    @Schema(name = "PublicPracticeStartAcknowledgement")
    public record PublicPracticeStartAcknowledgement(@NotNull UUID attemptId, @NotNull UUID formId,
            @NotNull UUID quizRevisionId, @Positive long stateVersion, boolean replayed,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            @Schema(description = "Present for sectioned attempts. Read this path for current section progress and timing.")
            String sectionProgressUrl) {
        @Override public String toString() { return "PublicPracticeStartAcknowledgement[redacted]"; }
    }
}
