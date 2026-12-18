package uk.gegc.quizmaker.features.attempt.api;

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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.attempt.api.dto.*;
import uk.gegc.quizmaker.features.attempt.application.AttemptSubmissionService;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.submission.AttemptSubmissionException;

@RestController
@RequestMapping("/api/v2/attempts")
@Tag(name = "Policy-driven Attempts")
@ConditionalOnProperty(name = "quizmaker.attempts.submission-enabled", havingValue = "true")
public class AttemptSubmissionController {
    private final boolean sectionCommandsEnabled;
    private final AttemptSubmissionService submissions;
    private final Optional<UngradedParticipantService> ungraded;
    private final Validator validator;
    private final Optional<BranchParticipantService> branching;

    public AttemptSubmissionController(AttemptSubmissionService submissions, Optional<UngradedParticipantService> ungraded, Validator validator,
            Optional<BranchParticipantService> branching,
            @Value("${quizmaker.attempts.section-commands-enabled:false}") boolean sectionCommandsEnabled) {
        this.submissions = submissions;
        this.ungraded = ungraded;
        this.validator = validator;
        this.branching = branching;
        this.sectionCommandsEnabled = sectionCommandsEnabled;
    }
    @PostMapping(value = "/{attemptId}/submit", consumes = "application/json", produces = "application/json")
    @Operation(operationId = "submitAttempt", summary = "Submit an attempt once",
            description = "Online voluntary submission for authenticated practice and supported formal exams. A fresh submission for a timed attempt must reach the server before its saved effective deadline. " +
                    "With a saved editable policy, the state version must match the current saved responses; eligible editable responses are finalized and pending proposals remain unanswered. When branching is enabled, the path must first reach terminal readiness " +
                    "and require-all applies to the delivered form. Requires ATTEMPT_CREATE and the bound participant. " +
                    "Formal exams require current access to the captured assignment publication. Practice requires current quiz ownership or full question editing authority. " +
                    "No caller user, policy, scope, deadline or answer payload is accepted. Use the current optimistic state version and explicitly confirm completion, including unanswered items. " +
                    "For FINISH_QUIZ on a sectioned attempt, also send its active sectionId and expectedSectionVersion. " +
                    "The same command closes the last applicable section and submits the attempt. Sectioned finish requires section commands to be enabled. " +
                    "The saved require-all setting is authoritative: when enabled, missing answers deny without writes; otherwise omissions remain unanswered. " +
                    "Idempotency-Key is case-sensitive, 1–200 printable ASCII characters without whitespace, scoped to the authenticated user across commands. " +
                    "For an assessed attempt, an identical retry rechecks current authorization and the recorded voluntary submission before returning the original version, terminal state and advisory actions. " +
                    "Inconsistent submission evidence returns SUBMISSION_CORRUPT. Changed input or fresh terminal submission conflicts. " +
                    "After an unknown outcome, reconcile by resending the exact same command/key; no automatic retries. The response is not a grading or release acknowledgement. " +
                    "Submission is atomic. The route is disabled by default. Practice activation follows #609 and formal exam activation follows #668; legacy /complete and existing web/iOS contracts are unchanged.",
            parameters = @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true,
                    description = "Exact opaque command identity; do not reuse for different input", schema = @Schema(type = "string")),
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Committed submission or identical replay", content = @Content(
            schema = @Schema(implementation = AttemptSubmitAcknowledgement.class), examples = @ExampleObject(value = """
            {"attemptId":"00000000-0000-0000-0000-000000000001","submissionId":"00000000-0000-0000-0000-000000000002",
             "stateVersion":10,"replayed":false,"execution":"SUBMITTED","answerCollection":"COMPLETE","allowedActions":["VIEW_ATTEMPT"]}
            """)))
    @ApiResponse(responseCode = "400", description = "Malformed request/key", content = @Content(schema = @Schema(implementation = AttemptSubmitProblem.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(schema = @Schema(implementation = AttemptSubmitProblem.class)))
    @ApiResponse(responseCode = "404", description = "Missing or inaccessible attempt", content = @Content(schema = @Schema(implementation = AttemptSubmitProblem.class)))
    @ApiResponse(responseCode = "409", description = "Conflicting key/input, stale version, terminal state, busy command or expired receipt", content = @Content(schema = @Schema(implementation = AttemptSubmitProblem.class)))
    @ApiResponse(responseCode = "422", description = "Incomplete required answers, confirmation required or unsupported saved capability", content = @Content(schema = @Schema(implementation = AttemptSubmitProblem.class)))
    @ApiResponse(responseCode = "500", description = "SUBMISSION_CORRUPT for inconsistent assessed submission evidence, including a mismatched replay receipt. No partial writes.",
            content = @Content(schema = @Schema(implementation = AttemptSubmitProblem.class)))
    @ApiResponse(responseCode = "503", description = "Unavailable, fully rolled-back retryable conflict or unknown commit outcome; keep command identity", content = @Content(schema = @Schema(implementation = AttemptSubmitProblem.class)))
    public ResponseEntity<?> submit(@PathVariable UUID attemptId,
            WebRequest http,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    schema = @Schema(implementation = AttemptSubmitRequest.class), examples = {@ExampleObject(name = "Flat attempt", value = """
                    {"expectedStateVersion":9,"completionConfirmed":true}
                    """), @ExampleObject(name = "Last section", value = """
                    {"expectedStateVersion":9,"completionConfirmed":true,
                     "sectionId":"00000000-0000-0000-0000-000000000003","expectedSectionVersion":2}
                    """)})) @RequestBody AttemptSubmitRequest request) {
        boolean sectioned = request.sectionId() != null;
        if (!validator.validate(request).isEmpty() || sectioned != (request.expectedSectionVersion() != null))
            throw new AttemptSubmissionJsonConfig.InvalidRequest();
        var key = CommandReceipt.Key.from(StringUtils.arrayToCommaDelimitedString(http.getHeaderValues("Idempotency-Key")));
        var command = new AttemptSubmissionService.Command(attemptId, request.expectedStateVersion(),
                request.completionConfirmed(), key, request.sectionId(), request.expectedSectionVersion());
        if (sectioned) {
            if (!sectionCommandsEnabled) throw new AttemptSubmissionException(AttemptSubmissionException.Reason.UNSUPPORTED);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(AttemptSubmitAcknowledgement.from(submissions.submit(command)));
        }
        var completion = ungraded.flatMap(service -> service.submit(command));
        if (completion.isPresent()) return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(completion.get());
        var result = branching.flatMap(service -> service.submit(command)).orElseGet(() -> submissions.submit(command));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(AttemptSubmitAcknowledgement.from(result));
    }
}
