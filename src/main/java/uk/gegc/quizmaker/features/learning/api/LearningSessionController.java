package uk.gegc.quizmaker.features.learning.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.learning.application.LearningStudyService;
import uk.gegc.quizmaker.features.learning.domain.model.LearningReview;
import java.util.UUID;
import static uk.gegc.quizmaker.features.learning.api.LearningSessionApi.*;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "quizmaker.learning.sessions-enabled", havingValue = "true")
@RequestMapping(value = "/api/v1/learning", produces = MediaType.APPLICATION_JSON_VALUE)
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "400", description = "Invalid request, duplicate question or invalid size.", content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "401", description = "Authentication required.", content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "404", description = "Unknown or inaccessible session, source or member.", content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "409", description = "Conflicting command identity, stale capture, or lock timeout. A lock timeout uses data-conflict and permits retrying the original request.", content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "422", description = "Unsupported configuration or content contract.", content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "503", description = "Storage or batch configuration unavailable; retryable database conflict.", content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "500", description = "Inconsistent retained evidence or incompatible transaction.", content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
public class LearningSessionController {
    private final LearningStudyService study;
    private final ObjectMapper json;
    private static final String SOURCE = "\"source\":{\"kind\":\"QUIZ_REVISION\",\"quizId\":\"11111111-1111-4111-8111-111111111111\",\"quizRevisionId\":\"22222222-2222-4222-8222-222222222222\",\"revisionSchemaVersion\":1}";
    private static final String COMMAND = "{\"commandId\":\"33333333-3333-4333-8333-333333333333\",\"configuration\":{\"strategy\":\"fsrs/v1\",\"version\":1}," + SOURCE;
    private static final String RESPONSE = """
            {"commandId":"33333333-3333-4333-8333-333333333333","expectedSessionVersion":1,
             "sourceItemId":"44444444-4444-4444-8444-444444444444","rating":"GOOD",
             "response":{"type":"TRUE_FALSE","answer":true}}
            """;

    @PostMapping("/enrollments")
    @Operation(summary = "Enroll questions for Learning", description = "Online, active author only, with current publication-history access. Prepare the whole publication once. The ordered batch commits together. Use the same commandId and input after losing a response.")
    @ApiResponse(responseCode = "200", description = "Original enrolled cycle identities, including exact replay.")
    @ApiResponse(responseCode = "429", description = "Shared Learning command limit reached.", headers = @Header(name = "Retry-After", description = "Whole seconds"), content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<Enrolled> enroll(@Valid @RequestBody
            @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(schema = @Schema(implementation = EnrollRequest.class),
                    examples = @ExampleObject(value = COMMAND + ",\"questionRevisionIds\":[\"44444444-4444-4444-8444-444444444444\"]}"))) EnrollRequest request) {
        request.configuration().verify();
        return ok(Enrolled.from(study.enroll(new LearningStudyService.Enroll(request.commandId(), request.source().domain(), request.questionRevisionIds()))));
    }

    @PostMapping("/sessions")
    @Operation(summary = "Start a fixed Learning session", description = "Active quiz author with current publication access. Due QUIZ_REVISION selection may shuffle once. NESTED_SET needs the separate nested-sessions-enabled opt-in, retains each exact publication and selects due enrolled items from the owner's private set in due order, once per quiz-local cycle. With both custom opt-ins, selection includes active custom/v1 cycles and retains the captured plan. EARLY and PRACTICE take one already enrolled question and require its publication with a set source. With the history-sessions-enabled opt-in, historySelection selects released assessment mistakes or unanswered questions from one QUIZ_REVISION in publication order, independently of enrollment and due time. It returns PRACTICE with no schedule effects. Unavailable history returns a problem, never EMPTY_COMPLETE. Exact replay returns the original form after current authorization and applicable disclosure checks.")
    @ApiResponse(responseCode = "200", description = "Saved form or explicit EMPTY_COMPLETE.")
    @ApiResponse(responseCode = "400", description = "Invalid request, including duplicate JSON fields, trailing content or an explicit null historySelection.",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "429", description = "Shared Learning command limit reached.", headers = @Header(name = "Retry-After", description = "Whole seconds"), content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<View> start(@Valid @RequestBody
            @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(schema = @Schema(implementation = StartRequest.class),
                    examples = {@ExampleObject(name = "Due", value = COMMAND + ",\"limit\":3}"),
                            @ExampleObject(name = "Early", value = COMMAND + ",\"limit\":1,\"selection\":{\"mode\":\"EARLY\",\"questionRevisionId\":\"44444444-4444-4444-8444-444444444444\"}}"),
                            @ExampleObject(name = "Mistakes", value = COMMAND + ",\"limit\":3,\"historySelection\":{\"mode\":\"INCORRECT_ONLY\"}}"),
                            @ExampleObject(name = "Unanswered", value = COMMAND + ",\"limit\":3,\"historySelection\":{\"mode\":\"UNSEEN_ONLY\"}}"),
                            @ExampleObject(name = "NestedSet", value = """
                                    {"commandId":"33333333-3333-4333-8333-333333333333",
                                     "source":{"kind":"NESTED_SET","setId":"11111111-1111-4111-8111-111111111111","version":1},
                                     "configuration":{"strategy":"fsrs/v1","version":1},"limit":3}
                                    """)})) StartRequest request) {
        request.configuration().verify();
        return ok(View.from(study.start(request.domain())));
    }

    @GetMapping("/sessions/{sessionId}")
    @Operation(summary = "Resume a fixed Learning session", description = "Session owner with current access to the captured publications and any private set. Reads consume no Learning command credit. Saved order survives republication, permitted set edits and later history. Scheduled sessions require usable captured schedules. History sessions recheck applicable result disclosure before returning the saved form. Completed and superseded sessions remain readable while authorized.")
    @ApiResponse(responseCode = "200", description = "Persisted order, progress and currently available actions. A SUPERSEDED session has no next item or response action and retains its accepted progress.")
    public ResponseEntity<View> resume(@PathVariable UUID sessionId) {
        return ok(View.from(study.resume(sessionId)));
    }

    @PostMapping("/sessions/{sessionId}/responses")
    @Operation(summary = "Answer and rate the next Learning item", description = "Online, session owner with current publication access and applicable history disclosure. Submit the next unanswered item in saved order and its expected session version. A due or early review advances the captured FSRS/custom strategy once. Extra practice and history sessions record progress without changing a schedule or ending other sessions. The last answer completes the session. Repeat the same command and body after a lost response. Learning responses do not create assessment results.")
    @ApiResponse(responseCode = "200", description = "Original acknowledgement with the next session item and, if advanced, the next scheduled review.")
    @ApiResponse(responseCode = "409", description = "Changed command, stale item or state, or a completed or superseded session. An exact accepted replay still returns its original acknowledgement.", content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "429", description = "Shared Learning command limit reached.", headers = @Header(name = "Retry-After", description = "Whole seconds"), content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<Acknowledgement> respond(@PathVariable UUID sessionId, @Valid @RequestBody
            @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(schema = @Schema(implementation = RespondRequest.class),
                    examples = @ExampleObject(value = RESPONSE))) RespondRequest request) {
        return ok(Acknowledgement.from(study.respond(new LearningReview.Command(sessionId, request.commandId(),
                request.expectedSessionVersion(), request.sourceItemId(), request.rating(), json.valueToTree(request.response())))));
    }

    private static <T> ResponseEntity<T> ok(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
