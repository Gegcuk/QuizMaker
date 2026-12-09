package uk.gegc.quizmaker.features.live.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.live.application.LiveCurrentQuestionService;
import uk.gegc.quizmaker.features.live.application.LiveResponseService;
import uk.gegc.quizmaker.features.live.application.LiveResumeService;
import uk.gegc.quizmaker.features.live.config.LiveJoinProperties;

import java.util.UUID;

import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON_VALUE;
import static uk.gegc.quizmaker.features.live.api.LiveAdmissionController.GRANT_HEADER;

@RestController
@Tag(name = "Live Quiz")
@SecurityRequirement(name = "bearerAuth")
@ConditionalOnProperty(name = {LiveJoinProperties.ENABLED, LiveResumeService.HTTP_ENABLED,
        LiveResponseService.HTTP_ENABLED}, havingValue = "true")
public class LiveCurrentQuestionController {
    static final String PATH = LiveAdmissionController.PREFIX + "/{sessionId}/rounds/{roundVersion}/items/{itemId}";
    private final LiveCurrentQuestionService questions;

    public LiveCurrentQuestionController(LiveCurrentQuestionService questions) {
        this.questions = questions;
    }

    @GetMapping(path = PATH, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getLiveCurrentQuestion", summary = "Read the current individual Live question",
            description = """
                    Use roundVersion and openItemId from the participant snapshot or resume response. The current authenticated
                    account must have an active individual membership and present its original current session grant.
                    Only the matching committed open item is visible, from the opening instant up to the exclusive MySQL deadline.
                    Late members can read questions beginning with their first eligible opening. Publication updates do not change
                    the session's pinned question. Supported text formats are TRUE_FALSE, MCQ_SINGLE, MCQ_MULTI, FILL_GAP, OPEN,
                    and COMPLIANCE. The content contains presentation data only. MCQ choices and COMPLIANCE statements
                    use their stable UUIDs in response submission. For FILL_GAP, send each gap's integer id as gapId
                    and the answer text as answer in response.answers. If selecting a displayed option, send its text.
                    FILL_GAP option UUIDs are for display and are not answer values.
                    For a stale version or item, read a new snapshot. Online only, private and no-store.
                    """,
            parameters = @Parameter(in = ParameterIn.HEADER, name = GRANT_HEADER, required = true,
                    description = "Original current grant for this account, session and membership",
                    schema = @Schema(pattern = "^[A-Za-z0-9_-]{43}$", minLength = 43, maxLength = 43)))
    @ApiResponse(responseCode = "200", description = "Presentation for the current eligible question",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = LiveCurrentQuestion.class),
                    examples = @ExampleObject(value = """
                            {"roundNumber":1,"roundVersion":2,"itemId":"00000000-0000-4000-8000-000000000002",
                             "type":"TRUE_FALSE","questionText":"Water freezes at 0 °C at standard pressure.",
                             "content":{"kind":"TRUE_FALSE"}}
                            """)))
    @ApiResponse(responseCode = "400", description = "Invalid identifier or round version",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = LiveResumeController.LiveResumeProblem.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = LiveResumeController.LiveResumeProblem.class)))
    @ApiResponse(responseCode = "404", description = "Question or current membership authority unavailable",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = LiveResumeController.LiveResumeProblem.class)))
    @ApiResponse(responseCode = "503", description = "Live state or saved presentation unsupported or unavailable",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = LiveResumeController.LiveResumeProblem.class)))
    public ResponseEntity<LiveCurrentQuestion> read(@PathVariable UUID sessionId,
            @Parameter(schema = @Schema(minimum = "0")) @PathVariable long roundVersion,
            @PathVariable UUID itemId, HttpServletRequest request) {
        var question = questions.read(sessionId, roundVersion, itemId, LiveAdmissionController.grantHeader(request));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                .body(LiveCurrentQuestion.from(question));
    }
}
