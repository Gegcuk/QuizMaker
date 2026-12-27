package uk.gegc.quizmaker.features.attempt.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.UngradedParticipantService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.attempt.api.dto.ParticipantAttemptView;
import uk.gegc.quizmaker.features.attempt.application.ParticipantAttemptViewService;

@RestController
@RequestMapping("/api/v2/attempts")
@Tag(name = "Policy-driven Attempts")
@ConditionalOnProperty(name = "quizmaker.attempts.participant-view-enabled", havingValue = "true")
public class ParticipantAttemptViewController {
    private final ParticipantAttemptViewService views;

    private final Optional<UngradedParticipantService> ungraded;

    public ParticipantAttemptViewController(ParticipantAttemptViewService views, Optional<UngradedParticipantService> ungraded) {
        this.ungraded = ungraded;
        this.views = views;
    }

    @Operation(operationId = "readParticipantAttempt", summary = "Read a policy-driven attempt", description =
            "Read the bound participant attempt from its saved revision and form. For a sectioned attempt, only the open, eligible section may return questions and bound case text. "
            + "The section requires committed first delivery through navigation/next before this GET returns its questions. ONE_AT_A_TIME returns only the committed current question. "
            + "Section progress and its clock can be returned without questions. With readbackItemId the view returns exactly one previously delivered, accepted item from a closed section if the saved policy permits it. "
            + "Closed-item readback is read-only and omits the working position, answers and feedback. Unopened, unaccepted, undelivered and inaccessible item IDs return 404. "
            + "When branching is enabled, branchProgress contains only the committed delivered path. An authorized translated practice view can include its captured language choices and mark questions displayed in their original language. "
            + "Enabled personal practice exposes item locks, allowed actions and hint use. Only accepted items may return permitted feedback. "
            + "Item accessibility metadata follows the visibility of its enclosing item. Section accessibility metadata identifies delivered or readback content by a stable instruction code and the visible sectionId. "
            + "When HOTSPOT presentation is enabled, visible items return the original optional descriptions and stable region geometry. A released review retains permitted content if its original image is temporarily unavailable. "
            + "Requires ATTEMPT_READ. Formal exams and assigned scenarios require current access to the captured assignment publication. "
            + "When enabled, timingDetails.accommodation shows the original exam terms for a captured increase. "
            + "Use timingDetails.effectiveDeadline for the current deadline after any authorized extension. "
            + "Practice requires current quiz ownership or full question editing authority. "
            + "Wrong, missing, legacy and unauthorized attempts share 404. Result categories require committed release and current RESULT access. "
            + "Prepared sectioned practice exposes the authorized total after committed release. Its result omits item feedback and does not enable completed review. "
            + "Assessed attempt details can include legacyStatus for a saved active state or matching voluntary submission. Expiry and missing matching submission evidence omit this field. Use result for grading and release and allowedActions for command availability. "
            + "TIMED views report the saved deadline and server time without asserting terminal processing. Online only; read-only, no idempotency key, pagination or sorting. Cache-Control: no-store. Disabled by default pending separate activation.")
    @ApiResponse(responseCode = "200", description = "Attempt details returned",
            content = @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ParticipantAttemptView.class), examples = {
                        @ExampleObject(name = "policyDriven", value = """
                            {"representation":"POLICY_DRIVEN","schemaVersion":1,"attemptId":"10000000-0000-0000-0000-000000000001",
                             "quizId":"20000000-0000-0000-0000-000000000001","quizRevisionId":"30000000-0000-0000-0000-000000000001",
                             "formId":"40000000-0000-0000-0000-000000000001","stateVersion":1,"policyVersion":1,
                             "execution":"IN_PROGRESS","answerCollection":"NOT_STARTED","startedAt":"2026-11-06T12:00:00Z",
                             "legacyStatus":"IN_PROGRESS","timing":"UNTIMED","contentVisibility":"VISIBLE","items":[{"id":"50000000-0000-0000-0000-000000000001",
                             "position":0,"type":"TRUE_FALSE","questionText":"Water is a liquid at room temperature.","content":{"kind":"TRUE_FALSE"}}],
                             "allowedActions":["VIEW_ATTEMPT"]}
                            """),
                        @ExampleObject(name = "activePractice", value = """
                            {"representation":"POLICY_DRIVEN","schemaVersion":1,"attemptId":"10000000-0000-0000-0000-000000000001",
                             "quizId":"20000000-0000-0000-0000-000000000001","quizRevisionId":"30000000-0000-0000-0000-000000000001",
                             "formId":"40000000-0000-0000-0000-000000000001","stateVersion":2,"policyVersion":1,
                             "execution":"IN_PROGRESS","answerCollection":"IN_PROGRESS","startedAt":"2026-11-06T12:00:00Z",
                             "timing":"UNTIMED","contentVisibility":"VISIBLE","items":[{"id":"50000000-0000-0000-0000-000000000001",
                             "position":0,"type":"TRUE_FALSE","questionText":"Paris is the capital of France.","content":{"kind":"TRUE_FALSE"},
                             "practice":{"locked":true,"canAnswer":false,"canRequestHint":false,"hintUsed":true,
                             "feedback":{"correctness":false,"score":0,"possible":1,"correctAnswer":{"kind":"BOOLEAN","answer":true}}}}],
                             "allowedActions":["VIEW_ATTEMPT","SUBMIT_ATTEMPT"]}
                            """),
                        @ExampleObject(name = "voluntarySubmission", value = """
                            {"representation":"POLICY_DRIVEN","schemaVersion":1,"attemptId":"10000000-0000-0000-0000-000000000001",
                             "quizId":"20000000-0000-0000-0000-000000000001","quizRevisionId":"30000000-0000-0000-0000-000000000001",
                             "formId":"40000000-0000-0000-0000-000000000001","stateVersion":3,"policyVersion":1,
                             "execution":"SUBMITTED","answerCollection":"COMPLETE","startedAt":"2026-11-06T12:00:00Z",
                             "submittedAt":"2026-11-06T12:03:00Z","legacyStatus":"COMPLETED","timing":"UNTIMED",
                             "contentVisibility":"WITHHELD","allowedActions":["VIEW_ATTEMPT"]}
                            """),
                        @ExampleObject(name = "systemExpiry", value = """
                            {"representation":"POLICY_DRIVEN","schemaVersion":1,"attemptId":"10000000-0000-0000-0000-000000000001",
                             "quizId":"20000000-0000-0000-0000-000000000001","quizRevisionId":"30000000-0000-0000-0000-000000000001",
                             "formId":"40000000-0000-0000-0000-000000000001","stateVersion":3,"policyVersion":1,
                             "execution":"SUBMITTED","answerCollection":"COMPLETE","startedAt":"2026-11-06T17:45:00Z",
                             "submittedAt":"2026-11-06T18:00:00Z","timing":"TIMED",
                             "timingDetails":{"version":1,"startedAt":"2026-11-06T17:45:00Z","effectiveDeadline":"2026-11-06T18:00:00Z",
                             "graceSeconds":0,"serverTime":"2026-11-06T18:00:01Z","expired":true},
                             "contentVisibility":"WITHHELD","allowedActions":["VIEW_ATTEMPT"]}
                            """),
                        @ExampleObject(name = "timedFoundation", value = """
                            {"representation":"POLICY_DRIVEN","schemaVersion":1,"attemptId":"10000000-0000-0000-0000-000000000001",
                             "quizId":"20000000-0000-0000-0000-000000000001","quizRevisionId":"30000000-0000-0000-0000-000000000001",
                             "formId":"40000000-0000-0000-0000-000000000001","stateVersion":1,"policyVersion":1,
                             "execution":"IN_PROGRESS","answerCollection":"NOT_STARTED","startedAt":"2026-11-06T17:45:00Z",
                             "timing":"TIMED","timingDetails":{"version":1,"startedAt":"2026-11-06T17:45:00Z",
                             "effectiveDeadline":"2026-11-06T18:00:00Z","graceSeconds":0,"serverTime":"2026-11-06T17:50:00Z","expired":false},
                             "contentVisibility":"WITHHELD","allowedActions":["VIEW_ATTEMPT"]}
                            """),
                        @ExampleObject(name = "branching", value = """
                            {"representation":"POLICY_DRIVEN","schemaVersion":1,"attemptId":"10000000-0000-0000-0000-000000000001",
                             "quizId":"20000000-0000-0000-0000-000000000001","quizRevisionId":"30000000-0000-0000-0000-000000000001",
                             "formId":"40000000-0000-0000-0000-000000000001","stateVersion":1,"policyVersion":1,
                             "execution":"IN_PROGRESS","answerCollection":"NOT_STARTED","startedAt":"2026-11-06T12:00:00Z",
                             "timing":"UNTIMED","contentVisibility":"VISIBLE","items":[{"id":"50000000-0000-0000-0000-000000000001",
                             "position":0,"type":"TRUE_FALSE","questionText":"Exit signs mark evacuation routes.","content":{"kind":"TRUE_FALSE"}}],
                             "allowedActions":["VIEW_ATTEMPT","SUBMIT_ANSWER"],"branchProgress":{"formVersion":1,
                             "deliveredFormItemIds":["50000000-0000-0000-0000-000000000001"],
                             "currentFormItemId":"50000000-0000-0000-0000-000000000001","terminalReady":false,"canAdvance":false}}
                            """),
                        @ExampleObject(name = "translatedPractice", value = """
                            {"representation":"POLICY_DRIVEN","schemaVersion":1,"attemptId":"10000000-0000-0000-0000-000000000001",
                             "quizId":"20000000-0000-0000-0000-000000000001","quizRevisionId":"30000000-0000-0000-0000-000000000001",
                             "formId":"40000000-0000-0000-0000-000000000001","stateVersion":1,"policyVersion":1,
                             "execution":"IN_PROGRESS","answerCollection":"NOT_STARTED","startedAt":"2026-11-06T12:00:00Z",
                             "timing":"UNTIMED","contentVisibility":"VISIBLE","language":{"selected":"es","languageVersion":1,
                             "switchingAllowed":true,"options":[{"language":"es","mixed":true},{"language":"fr","mixed":false}]},
                             "items":[{"id":"50000000-0000-0000-0000-000000000001","position":0,"type":"TRUE_FALSE",
                             "questionText":"El agua es líquida a temperatura ambiente.","content":{"kind":"TRUE_FALSE"}},
                             {"id":"50000000-0000-0000-0000-000000000002","position":1,"type":"TRUE_FALSE",
                             "questionText":"Ice floats in water.","content":{"kind":"TRUE_FALSE"},"originalLanguageFallback":true}],
                             "allowedActions":["VIEW_ATTEMPT"]}
                            """),
                        @ExampleObject(name = "releasedPractice", value = ParticipantReviewExamples.REVIEW),
                        @ExampleObject(name = "sectionedCase", value = """
                            {"representation":"POLICY_DRIVEN","schemaVersion":1,"attemptId":"10000000-0000-0000-0000-000000000001",
                             "quizId":"20000000-0000-0000-0000-000000000001","quizRevisionId":"30000000-0000-0000-0000-000000000001",
                             "formId":"40000000-0000-0000-0000-000000000001","stateVersion":1,"policyVersion":1,
                             "execution":"IN_PROGRESS","answerCollection":"NOT_STARTED","startedAt":"2026-11-06T12:00:00Z",
                             "timing":"UNTIMED","contentVisibility":"VISIBLE",
                             "items":[{"id":"50000000-0000-0000-0000-000000000001","position":0,"type":"TRUE_FALSE",
                             "questionText":"The library opens on Saturday.","content":{"kind":"TRUE_FALSE"},
                             "accessibility":{"version":1,"instruction":"SELECT_TRUE_OR_FALSE","responseField":"ANSWER","labelAvailability":"AVAILABLE","optionsWithoutLabels":[]}}],
                             "navigation":{"currentFormItemId":"50000000-0000-0000-0000-000000000001","version":1},
                             "allowedActions":["VIEW_ATTEMPT"],
                             "section":{"sectionVersion":0,"phase":"ACTIVE","sectionId":"60000000-0000-0000-0000-000000000001",
                             "readOnly":false,"accessibility":{"instruction":"SECTION_CONTENT","labelAvailability":"UNAVAILABLE"},
                             "cases":[{"caseId":"70000000-0000-0000-0000-000000000001","version":1,
                             "text":"The library is open from Monday to Friday.","formItemIds":["50000000-0000-0000-0000-000000000001"]}]}}
                            """)
                    }
            )
    )
    @ApiResponse(responseCode = "404", description = "Attempt or requested item unavailable to this participant",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @io.swagger.v3.oas.annotations.security.SecurityRequirement(name = "bearerAuth")
    @ApiResponse(responseCode = "400", description = "Invalid attempt or readback item identifier", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "403", description = "Forbidden", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "409", description = "Target attempt is currently busy", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "Unsupported saved target representation or media integration", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "500", description = "Corrupt target evidence; no partial view", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "503", description = "Target read temporarily unavailable; no partial view", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @Parameter(name = AttemptViewQueryPrivacyFilter.READBACK_ITEM, in = ParameterIn.QUERY,
            description = "Optional form-item UUID for permitted read-only closed-section readback.",
            schema = @Schema(type = "string", format = "uuid"))
    @GetMapping("/{attemptId}")
    public ResponseEntity<?> getAttempt(
            @Parameter(description = "UUID of the attempt to retrieve", required = true)
            @PathVariable UUID attemptId,
            jakarta.servlet.http.HttpServletRequest request
    ) {
        var readbackItemId = readbackItem(request);
        var view = ungraded.flatMap(service -> service.read(attemptId, !request.getParameterMap().isEmpty()));
        if (view.isPresent()) return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view.get());
        var attempt = readbackItemId == null ? views.read(attemptId) : views.read(attemptId, readbackItemId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(attempt);
    }

    private static UUID readbackItem(jakarta.servlet.http.HttpServletRequest request) {
        var values = AttemptViewQueryPrivacyFilter.readbackParameters(request);
        if (values == null) return null;
        if (values.length != 1) throw new ResponseAcceptanceJsonConfig.InvalidRequest();
        try {
            return UUID.fromString(values[0].trim());
        } catch (IllegalArgumentException invalid) {
            throw new ResponseAcceptanceJsonConfig.InvalidRequest();
        }
    }

    @Operation(operationId = "readParticipantAttemptReview", summary = "Read a policy-driven attempt review", description = "Read the bound participant completed review. Requires ATTEMPT_READ, current resource access, committed release and per-category RESULT access. Include parameters only narrow permitted fields. Wrong, missing, legacy and unauthorized attempts share 404; pending review returns 409. Online only; no pagination, sorting or idempotency key. Cache-Control: no-store.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Attempt review returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ParticipantAttemptView.class),
                            examples = @ExampleObject(name = "releasedPractice", value = ParticipantReviewExamples.REVIEW)
                    )
            ),
            @ApiResponse(responseCode = "403", description = "Forbidden",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "404", description = "Attempt not found",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "409", description = "Conflict - Attempt is not completed yet",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "400", description = "Invalid attempt identifier", content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "422", description = "Unsupported saved target contract", content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "500", description = "Corrupt target evidence; no partial review", content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "503", description = "Target read temporarily unavailable", content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    })
    @io.swagger.v3.oas.annotations.security.SecurityRequirement(name = "bearerAuth")
    @GetMapping("/{attemptId}/review")
    public ResponseEntity<ParticipantAttemptView> getAttemptReview(
            @Parameter(description = "UUID of the attempt to review", required = true)
            @PathVariable UUID attemptId,

            @Parameter(
                    in = ParameterIn.QUERY,
                    description = "Include user's submitted answers in the response",
                    example = "true"
            )
            @RequestParam(name = "includeUserAnswers", defaultValue = "true") boolean includeUserAnswers,

            @Parameter(
                    in = ParameterIn.QUERY,
                    description = "Include correct answers and explanations in the response",
                    example = "true"
            )
            @RequestParam(name = "includeCorrectAnswers", defaultValue = "true") boolean includeCorrectAnswers,

            @Parameter(
                    in = ParameterIn.QUERY,
                    description = "Include question context (text, hint, attachments, safe content) for rendering",
                    example = "true"
            )
            @RequestParam(name = "includeQuestionContext", defaultValue = "true") boolean includeQuestionContext
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(views.review(attemptId, includeUserAnswers, includeCorrectAnswers, includeQuestionContext));
    }

    @Operation(operationId = "readParticipantAttemptAnswerKey", summary = "Read a policy-driven answer key", description = "Read the bound participant answer key after committed release. Requires ATTEMPT_READ and current per-category RESULT access. Uses the exact saved form; submitted responses are excluded. Wrong, missing, legacy and unauthorized attempts share 404. Online only; no pagination, filtering, sorting or idempotency key. Cache-Control: no-store.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Answer key returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ParticipantAttemptView.class),
                            examples = @ExampleObject(name = "releasedPractice", value = ParticipantReviewExamples.ANSWER_KEY)
                    )
            ),
            @ApiResponse(responseCode = "403", description = "Forbidden",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "404", description = "Attempt not found",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "409", description = "Conflict - Attempt is not completed yet",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "400", description = "Invalid attempt identifier", content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "422", description = "Unsupported saved target contract", content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "500", description = "Corrupt target evidence; no partial answer key", content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "503", description = "Target read temporarily unavailable", content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    })
    @io.swagger.v3.oas.annotations.security.SecurityRequirement(name = "bearerAuth")
    @GetMapping("/{attemptId}/answer-key")
    public ResponseEntity<ParticipantAttemptView> getAttemptAnswerKey(
            @Parameter(description = "UUID of the attempt", required = true)
            @PathVariable UUID attemptId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(views.review(attemptId, false, true, true));
    }
}
