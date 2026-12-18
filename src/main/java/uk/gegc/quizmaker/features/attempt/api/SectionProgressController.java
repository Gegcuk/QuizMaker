package uk.gegc.quizmaker.features.attempt.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.attempt.application.SectionProgressService;
import uk.gegc.quizmaker.features.attempt.application.SectionProgressService.Action;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Key;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Phase;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;

@RestController
@RequestMapping("/api/v2/attempts/{attemptId}/sections")
@Tag(name = "Policy-driven Attempts")
@ConditionalOnProperty(name = "quizmaker.attempts.section-commands-enabled", havingValue = "true")
@ApiResponses({
    @ApiResponse(responseCode = "400", description = "Invalid UUID, body, version or idempotency key", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class))),
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class))),
    @ApiResponse(responseCode = "404", description = "Attempt or section unavailable to this participant", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class))),
    @ApiResponse(responseCode = "409", description = "Stale, conflicting, inactive, busy or expired command", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class))),
    @ApiResponse(responseCode = "422", description = "Unsupported captured contract, confirmation or required answers missing", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class))),
    @ApiResponse(responseCode = "500", description = "Inconsistent saved evidence", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class))),
    @ApiResponse(responseCode = "503", description = "Temporary failure or unknown outcome; retry a command with the same request/key", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
})
public class SectionProgressController {
    private static final String COMMAND = " Requires ATTEMPT_CREATE, the bound participant and current quiz access."
            + " Online only. Supply the saved section version. Idempotency-Key accepts 1–200 case-sensitive printable ASCII"
            + " characters without whitespace. The same key and input return the original transition after current authorization;"
            + " changing the input conflicts. Replay follows the existing command-receipt retention window."
            + " No question content or answer data is returned. Disabled by default.";
    private static final String CLOSE_EXAMPLE = """
            {"attemptId":"00000000-0000-0000-0000-000000000001","sectionId":"00000000-0000-0000-0000-000000000002",
             "sectionVersion":1,"phase":"WAITING","commandId":"00000000-0000-0000-0000-000000000003","replayed":false}
            """;
    private static final String OPEN_EXAMPLE = """
            {"attemptId":"00000000-0000-0000-0000-000000000001","sectionId":"00000000-0000-0000-0000-000000000004",
             "sectionVersion":2,"phase":"ACTIVE","commandId":"00000000-0000-0000-0000-000000000005","replayed":false}
            """;

    private final SectionProgressService service;

    private final boolean finalSubmissionEnabled;

    public SectionProgressController(SectionProgressService service,
            @Value("${quizmaker.attempts.submission-enabled:false}") boolean finalSubmissionEnabled) {
        this.service = service;
        this.finalSubmissionEnabled = finalSubmissionEnabled;
    }

    @GetMapping(value = "/progress", produces = "application/json")
    @Operation(operationId = "readAttemptSectionProgress", summary = "Read saved section progress",
            description = "Requires ATTEMPT_READ, the bound participant and current quiz access. Actions are advisory. "
                    + "FINISH_QUIZ replaces SUBMIT_SECTION on the last applicable section when final submission is enabled. "
                    + "The active section ID is absent while waiting or when all sections are closed. "
                    + "For an applicable section clock, sectionTiming shows UTC instants, including the earlier "
                    + "of the section and overall deadlines. The clock can run while delivery waits for a request. "
                    + "EXPIRED describes time, even when the expiry transition has not committed yet. "
                    + "No question content, future section IDs or delivery cursor are included. Disabled by default.",
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Current section progress", content = @Content(
            schema = @Schema(implementation = SectionProgressResponse.class),
            examples = {@ExampleObject(name = "Untimed continuation", value = """
                    {"attemptId":"00000000-0000-0000-0000-000000000001","sectionVersion":1,
                     "phase":"WAITING","allowedActions":["CONTINUE_SECTION"]}
                    """), @ExampleObject(name = "Running clock before delivery", value = """
                    {"attemptId":"00000000-0000-0000-0000-000000000001","sectionVersion":1,
                     "phase":"WAITING","allowedActions":["CONTINUE_SECTION"],
                     "sectionTiming":{"status":"RUNNING","serverTime":"2026-11-20T12:03:00Z",
                     "startsAt":"2026-11-20T12:00:00Z","effectiveDeadline":"2026-11-20T12:10:00Z"}}
                    """)}))
    public ResponseEntity<SectionProgressResponse> progress(@PathVariable UUID attemptId) {
        var view = service.read(attemptId);
        var actions = finalSubmissionEnabled ? view.allowedActions()
                : view.allowedActions().stream().filter(action -> action != Action.FINISH_QUIZ).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new SectionProgressResponse(
                view.attemptId(), view.sectionVersion(), view.phase(), view.activeSectionId(), actions,
                SectionTimingResponse.from(view.sectionTiming())));
    }

    @PostMapping(value = "/{sectionId}/submit", consumes = "application/json", produces = "application/json")
    @Operation(operationId = "submitAttemptSection", summary = "Submit and permanently close the active section",
            description = "Explicit confirmation is required. The captured completeness rule is enforced. "
                    + "Use the attempt submit operation when progress offers FINISH_QUIZ. A fresh section-only submit on the last section conflicts." + COMMAND,
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Committed close or identical replay", content = @Content(
            schema = @Schema(implementation = SectionCommandAcknowledgement.class), examples = @ExampleObject(value = CLOSE_EXAMPLE)))
    public ResponseEntity<SectionCommandAcknowledgement> submit(@PathVariable UUID attemptId, @PathVariable UUID sectionId,
            @Parameter(description = "Exact command identity") @RequestHeader("Idempotency-Key") String key,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(examples = @ExampleObject(
                    value = "{\"expectedSectionVersion\":0,\"completionConfirmed\":true}")))
            @Valid @RequestBody SubmitSectionRequest request) {
        return acknowledgement(service.submit(new SectionProgressService.Submission(attemptId, sectionId,
                request.expectedSectionVersion(), request.completionConfirmed(), Key.from(key))));
    }

    @PostMapping(value = "/continue", consumes = "application/json", produces = "application/json")
    @Operation(operationId = "continueAttemptSection", summary = "Open the next permitted section",
            description = "The server selects the next section from the immutable form. Opening is distinct from requesting its questions."
                    + COMMAND, security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Committed opening or identical replay", content = @Content(
            schema = @Schema(implementation = SectionCommandAcknowledgement.class), examples = @ExampleObject(value = OPEN_EXAMPLE)))
    public ResponseEntity<SectionCommandAcknowledgement> continueSection(@PathVariable UUID attemptId,
            @Parameter(description = "Exact command identity") @RequestHeader("Idempotency-Key") String key,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(examples = @ExampleObject(
                    value = "{\"expectedSectionVersion\":1}")))
            @Valid @RequestBody ContinueSectionRequest request) {
        return acknowledgement(service.continueSection(new SectionProgressService.Continuation(attemptId,
                request.expectedSectionVersion(), Key.from(key))));
    }

    private static ResponseEntity<SectionCommandAcknowledgement> acknowledgement(SectionProgressService.Result result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new SectionCommandAcknowledgement(
                result.attemptId(), result.sectionId(), result.sectionVersion(), result.phase(), result.commandId(), result.replayed()));
    }

    @Schema(name = "SubmitSectionRequest")
    public record SubmitSectionRequest(@NotNull @Min(0) Long expectedSectionVersion, @NotNull Boolean completionConfirmed) {}

    @Schema(name = "ContinueSectionRequest")
    public record ContinueSectionRequest(@NotNull @Min(0) Long expectedSectionVersion) {}

    @Schema(name = "SectionProgressResponse")
    public record SectionProgressResponse(UUID attemptId, long sectionVersion, Phase phase,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            UUID activeSectionId, List<Action> allowedActions,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) SectionTimingResponse sectionTiming) {}

    @Schema(name = "SectionTimingResponse", description = "Participant-safe section clock. All instants are UTC.")
    public record SectionTimingResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) SectionProgressService.ClockStatus status,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant serverTime,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant startsAt,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant effectiveDeadline,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, description = "Present during a permitted break.")
            Instant breakEndsAt) {
        static SectionTimingResponse from(SectionProgressService.TimingView clock) {
            return clock == null ? null : new SectionTimingResponse(clock.status(), clock.serverTime(), clock.startsAt(),
                    clock.effectiveDeadline(), clock.breakEndsAt());
        }
    }

    @Schema(name = "SectionCommandAcknowledgement")
    public record SectionCommandAcknowledgement(UUID attemptId, UUID sectionId, long sectionVersion,
                                                Phase phase, UUID commandId, boolean replayed) {}
}
