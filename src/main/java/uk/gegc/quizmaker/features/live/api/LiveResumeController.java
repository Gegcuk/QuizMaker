package uk.gegc.quizmaker.features.live.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.ArraySchema;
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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.live.application.LiveEventTransport;
import uk.gegc.quizmaker.features.live.application.LiveResumeService;
import uk.gegc.quizmaker.features.live.config.LiveJoinProperties;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress.Phase;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static uk.gegc.quizmaker.features.live.api.LiveAdmissionController.GRANT_HEADER;
import static uk.gegc.quizmaker.features.live.api.LiveAdmissionController.PREFIX;

@RestController
@Tag(name = "Live Quiz")
@ConditionalOnProperty(name = {LiveJoinProperties.ENABLED, LiveResumeService.HTTP_ENABLED}, havingValue = "true")
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "200", description = "Current authorized state and the next cursor",
        content = @Content(schema = @Schema(implementation = LiveResumeController.LiveResumeResult.class), examples = @ExampleObject(value = """
                {"mode":"SNAPSHOT","snapshot":{"formatVersion":1,"roundVersion":0,"phase":"LOBBY"},
                 "cursor":{"token":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
                 "expiresAt":"2026-12-07T19:15:00Z"},"events":[]}
                """)))
@ApiResponse(responseCode = "400", description = "Invalid resource identifier",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = LiveResumeController.LiveResumeProblem.class)))
@ApiResponse(responseCode = "401", description = "Authentication required",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = LiveResumeController.LiveResumeProblem.class)))
@ApiResponse(responseCode = "404", description = "Session or current authority unavailable",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = LiveResumeController.LiveResumeProblem.class)))
@ApiResponse(responseCode = "503", description = "Current Live state temporarily unavailable",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = LiveResumeController.LiveResumeProblem.class)))
public class LiveResumeController {
    private static final String PARTICIPANT = PREFIX + "/{sessionId}";
    private static final String HOST = PARTICIPANT + "/host/{quizId}";
    private static final String CURSOR_HEADER = "X-Live-Resume-Cursor";
    private static final String CURSOR_DESCRIPTION = "The opaque cursor token from the last successful response. "
            + "Send only in this header. Missing, invalid, expired, foreign or unsupported cursors trigger a snapshot.";
    private static final String RESUME = """
            Returns the same authorized snapshot as the corresponding snapshot operation. With a usable cursor it also
            returns up to 64 contiguous committed round notifications in ascending sequence. Use the returned cursor
            to continue and deduplicate overlapping retries or transport notifications by eventId. Cursors expire after
            15 minutes. Gaps, unsupported events and larger backlogs return SNAPSHOT with no events. Resume does not
            alter a membership or the stored round. Responses are private, no-store and require an online request.
            """;
    private static final String MEMBER = "Requires the current active account, the original current Live grant, "
            + "and active membership in this session. A finished session cannot be resumed by a participant. ";
    private static final String OWNER = "Requires the recorded host, current quiz ownership, and QUIZ_UPDATE. ";

    private final LiveResumeService service;

    public LiveResumeController(LiveResumeService service) { this.service = service; }

    @GetMapping(path = PARTICIPANT + "/snapshot", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getLiveParticipantSnapshot", summary = "Read your current individual Live state",
            description = MEMBER + "Only the currently visible round and your own answer status are available. "
                    + "The response is private, no-store and includes a new cursor. Online only.",
            parameters = @Parameter(in = ParameterIn.HEADER, name = GRANT_HEADER, required = true,
                    schema = @Schema(pattern = "^[A-Za-z0-9_-]{43}$")))
    public ResponseEntity<LiveResumeResult> participantSnapshot(@PathVariable UUID sessionId, HttpServletRequest request) {
        return ok(service.participant(sessionId, LiveAdmissionController.grantHeader(request), null));
    }

    @PostMapping(path = PARTICIPANT + "/resume", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "resumeLiveParticipantState", summary = "Resume your individual Live state",
            description = MEMBER + RESUME, parameters = {
            @Parameter(in = ParameterIn.HEADER, name = GRANT_HEADER, required = true,
                    schema = @Schema(pattern = "^[A-Za-z0-9_-]{43}$")),
            @Parameter(in = ParameterIn.HEADER, name = CURSOR_HEADER, description = CURSOR_DESCRIPTION,
                    schema = @Schema(type = "string"))})
    public ResponseEntity<LiveResumeResult> participantResume(@PathVariable UUID sessionId, HttpServletRequest request) {
        return ok(service.participant(sessionId, LiveAdmissionController.grantHeader(request), cursorHeader(request)));
    }

    @GetMapping(path = HOST + "/snapshot", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getLiveHostSnapshot", summary = "Read the current Live round as host",
            description = OWNER + "Returns current round metadata and a new cursor. Private, no-store and online only.")
    public ResponseEntity<LiveResumeResult> hostSnapshot(@PathVariable UUID sessionId, @PathVariable UUID quizId) {
        return ok(service.host(quizId, sessionId, null));
    }

    @PostMapping(path = HOST + "/resume", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "resumeLiveHostState", summary = "Resume the current Live state as host",
            description = OWNER + RESUME, parameters = @Parameter(in = ParameterIn.HEADER, name = CURSOR_HEADER,
                    description = CURSOR_DESCRIPTION, schema = @Schema(type = "string")))
    public ResponseEntity<LiveResumeResult> hostResume(@PathVariable UUID sessionId, @PathVariable UUID quizId,
                                                      HttpServletRequest request) {
        return ok(service.host(quizId, sessionId, cursorHeader(request)));
    }

    private static String cursorHeader(HttpServletRequest request) {
        // Keep credentials and cursors out of the resolved arguments logged by MVC.
        var headers = request.getHeaders(CURSOR_HEADER);
        String cursor = headers.hasMoreElements() ? headers.nextElement() : null;
        return headers.hasMoreElements() ? "" : cursor;
    }

    private static ResponseEntity<LiveResumeResult> ok(LiveResumeService.Result result) {
        var snapshot = result.snapshot();
        var round = snapshot.round();
        var payload = new LiveResumeResult(result.mode(), new LiveSnapshot(snapshot.formatVersion(),
                snapshot.roundVersion(), snapshot.phase(), round == null ? null : new LiveSnapshotRound(round.number(),
                round.openItemId(), round.openedAt(), round.deadline(), round.closedAt(), round.answered())),
                new LiveCursor(result.cursor().token(), result.cursor().expiresAt()), result.events().stream()
                .map(event -> new LiveResumeEvent(event.eventId(), event.sequence(), event.formatVersion(), event.type()))
                .toList());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(payload);
    }

    public record LiveResumeResult(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) LiveResumeService.Mode mode,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LiveSnapshot snapshot,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LiveCursor cursor,
            @ArraySchema(maxItems = LiveResumeService.MAX_EVENTS, arraySchema = @Schema(requiredMode = Schema.RequiredMode.REQUIRED))
            List<LiveResumeEvent> events) {
        @Override public String toString() { return "LiveResumeResult[" + mode + "]"; }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LiveSnapshot(@Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1", maximum = "1") int formatVersion,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0") long roundVersion,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Phase phase,
            @Schema(description = "Omitted when no round is visible to this caller") LiveSnapshotRound round) { }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LiveSnapshotRound(@Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1") int number,
            @Schema(description = "Present only for the visible open round") UUID openItemId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant openedAt,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant deadline,
            @Schema(description = "UTC server close time, present after close") Instant closedAt,
            @Schema(description = "Only the participant's own answer status. Omitted for hosts") Boolean answered) { }

    public record LiveCursor(@Schema(requiredMode = Schema.RequiredMode.REQUIRED, pattern = "^[A-Za-z0-9_-]{66}$")
            String token, @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Exclusive UTC expiry")
            Instant expiresAt) {
        @Override public String toString() { return "LiveCursor[redacted]"; }
    }

    public record LiveResumeEvent(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID eventId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "2") long sequence,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1", maximum = "1") int formatVersion,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LiveEventTransport.Type type) { }

    public record LiveResumeProblem(@Schema(type = "string", format = "uri-reference") URI type,
            String title, Integer status, String detail, @Schema(type = "string", format = "uri-reference") URI instance,
            Instant timestamp) { }
}
