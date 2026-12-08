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
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.live.application.LiveRosterService;
import uk.gegc.quizmaker.features.live.application.LiveRosterService.Paging;
import uk.gegc.quizmaker.features.live.application.LiveRosterService.Visibility;
import uk.gegc.quizmaker.features.live.config.LiveJoinProperties;
import uk.gegc.quizmaker.features.live.domain.model.LiveRosterException;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.Mode;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import static uk.gegc.quizmaker.features.live.api.LiveAdmissionController.GRANT_HEADER;
import static uk.gegc.quizmaker.features.live.api.LiveAdmissionController.PREFIX;
import static uk.gegc.quizmaker.features.live.application.LiveRosterService.DEFAULT_PAGE_SIZE;
import static uk.gegc.quizmaker.features.live.application.LiveRosterService.PSEUDONYM_PATTERN;
import static uk.gegc.quizmaker.features.live.application.LiveRosterService.VERSION_PATTERN;
import static uk.gegc.quizmaker.features.live.domain.model.LiveRosterException.Reason.INVALID;

@RestController
@Tag(name = "Live Quiz")
@SecurityRequirement(name = "bearerAuth")
@ConditionalOnProperty(name = {LiveJoinProperties.ENABLED, LiveRosterService.HTTP_ENABLED}, havingValue = "true")
@ApiResponse(responseCode = "400", description = "Invalid roster request", content = @Content(
        mediaType = "application/problem+json", schema = @Schema(implementation = LiveRosterController.RosterProblem.class)))
@ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(
        mediaType = "application/problem+json", schema = @Schema(implementation = LiveRosterController.RosterProblem.class)))
@ApiResponse(responseCode = "404", description = "Roster or current authority unavailable", content = @Content(
        mediaType = "application/problem+json", schema = @Schema(implementation = LiveRosterController.RosterProblem.class)))
@ApiResponse(responseCode = "409", description = "The visible roster changed or the page version belongs to another view",
        content = @Content(mediaType = "application/problem+json",
                schema = @Schema(implementation = LiveRosterController.RosterProblem.class)))
@ApiResponse(responseCode = "503", description = "The current roster cannot be read safely", content = @Content(
        mediaType = "application/problem+json", schema = @Schema(implementation = LiveRosterController.RosterProblem.class)))
public class LiveRosterController {
    private static final String PAGING = """
            Online only. Private, no-store. Rows are sorted by pseudonym. Take nextOffset and the version
            from the same response to continue. On 409, restart at the first page.
            """;
    private final LiveRosterService service;

    public LiveRosterController(LiveRosterService service) {
        this.service = service;
    }

    @GetMapping(path = PREFIX + "/{sessionId}/roster", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getLiveParticipantRoster", summary = "Read the current participant-visible roster",
            description = """
                    Requires a current account, its original current Live grant and active membership in an ongoing session.
                    Individual lobbies and games show active pseudonyms. In team mode only the caller's pseudonym is
                    visible before lock. After lock the caller sees the team number and active teammates.
                    """ + PAGING, parameters = {
                @Parameter(in = ParameterIn.HEADER, name = GRANT_HEADER, required = true,
                        schema = @Schema(type = "string", pattern = "^[A-Za-z0-9_-]{43}$")),
                @Parameter(in = ParameterIn.QUERY, name = "offset", schema = @Schema(type = "integer",
                        minimum = "0", maximum = "499", defaultValue = "0")),
                @Parameter(in = ParameterIn.QUERY, name = "limit", schema = @Schema(type = "integer",
                        minimum = "1", maximum = "100", defaultValue = "50")),
                @Parameter(in = ParameterIn.QUERY, name = "version", description = "Required when offset is positive",
                        schema = @Schema(type = "string", pattern = VERSION_PATTERN))})
    @ApiResponse(responseCode = "200", description = "Participant-visible roster page", content = @Content(
            schema = @Schema(implementation = ParticipantLiveRoster.class), examples = @ExampleObject(value = """
                    {"visibility":"TEAMMATES","teamNumber":2,
                     "version":"02853cd94ac4524131f9ac03b452fe5d68091e6a57c3656eb4578d0ab489be92",
                     "entries":[{"pseudonym":"Player 00123456789abcdefabc","self":true}]}
                    """)))
    public ResponseEntity<ParticipantLiveRoster> participant(@PathVariable UUID sessionId, HttpServletRequest request) {
        var roster = service.participant(sessionId, LiveAdmissionController.grantHeader(request), paging(request));
        var page = roster.page();
        var rows = page.entries().stream().map(row -> new ParticipantLiveRosterEntry(row.pseudonym(), row.self())).toList();
        return ok(new ParticipantLiveRoster(roster.visibility(), roster.teamNumber(), page.version(), page.nextOffset(), rows));
    }

    @GetMapping(path = PREFIX + "/{sessionId}/host/{quizId}/roster", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getLiveHostRoster", summary = "Read active roster and draft assignments as host",
            description = """
                    Requires the recorded host, current quiz ownership and QUIZ_UPDATE. Individual rosters use
                    pseudonyms. Team rosters include the current lock state and each active member's assigned
                    team number when assigned, including during preparation.
                    """ + PAGING, parameters = {
                @Parameter(in = ParameterIn.QUERY, name = "offset", schema = @Schema(type = "integer",
                        minimum = "0", maximum = "499", defaultValue = "0")),
                @Parameter(in = ParameterIn.QUERY, name = "limit", schema = @Schema(type = "integer",
                        minimum = "1", maximum = "100", defaultValue = "50")),
                @Parameter(in = ParameterIn.QUERY, name = "version", description = "Required when offset is positive",
                        schema = @Schema(type = "string", pattern = VERSION_PATTERN))})
    @ApiResponse(responseCode = "200", description = "Host roster page", content = @Content(
            schema = @Schema(implementation = HostLiveRoster.class), examples = @ExampleObject(value = """
                    {"mode":"TEAM","locked":false,
                     "version":"02853cd94ac4524131f9ac03b452fe5d68091e6a57c3656eb4578d0ab489be92",
                     "entries":[{"pseudonym":"Player 00123456789abcdefabc","teamNumber":2}]}
                    """)))
    public ResponseEntity<HostLiveRoster> host(@PathVariable UUID sessionId, @PathVariable UUID quizId,
                                              HttpServletRequest request) {
        var roster = service.host(quizId, sessionId, paging(request));
        var page = roster.page();
        var rows = page.entries().stream().map(row -> new HostLiveRosterEntry(row.pseudonym(), row.teamNumber())).toList();
        return ok(new HostLiveRoster(roster.mode(), roster.locked(), page.version(), page.nextOffset(), rows));
    }

    private static Paging paging(HttpServletRequest request) {
        try {
            String offset = single(request, "offset");
            String limit = single(request, "limit");
            return new Paging(offset == null ? 0 : Integer.parseInt(offset),
                    limit == null ? DEFAULT_PAGE_SIZE : Integer.parseInt(limit), single(request, "version"));
        } catch (NumberFormatException failure) {
            throw new LiveRosterException(INVALID);
        }
    }

    private static String single(HttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        if (values != null && values.length != 1) throw new LiveRosterException(INVALID);
        return values == null ? null : values[0];
    }

    private static <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(body);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ParticipantLiveRoster(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) Visibility visibility,
            @Schema(minimum = "1", maximum = "500", description = "Present only for TEAMMATES") Integer teamNumber,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, pattern = VERSION_PATTERN) String version,
            @Schema(minimum = "1", maximum = "499") Integer nextOffset,
            @NotNull @ArraySchema(maxItems = 100)
            List<ParticipantLiveRosterEntry> entries) {
        @Override public String toString() { return "ParticipantLiveRoster"; }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record HostLiveRoster(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) Mode mode,
            @Schema(description = "Present only for TEAM") Boolean locked,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, pattern = VERSION_PATTERN) String version,
            @Schema(minimum = "1", maximum = "499") Integer nextOffset,
            @NotNull @ArraySchema(maxItems = 100)
            List<HostLiveRosterEntry> entries) {
        @Override public String toString() { return "HostLiveRoster"; }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record HostLiveRosterEntry(@Schema(requiredMode = Schema.RequiredMode.REQUIRED, pattern = PSEUDONYM_PATTERN)
            String pseudonym, @Schema(minimum = "1", maximum = "500") Integer teamNumber) { }

    public record ParticipantLiveRosterEntry(@Schema(requiredMode = Schema.RequiredMode.REQUIRED, pattern = PSEUDONYM_PATTERN)
            String pseudonym, @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean self) { }

    public record RosterProblem(@Schema(type = "string", format = "uri-reference") URI type,
                               String title, int status, String detail,
                               @Schema(type = "string", format = "uri-reference") URI instance) { }
}
