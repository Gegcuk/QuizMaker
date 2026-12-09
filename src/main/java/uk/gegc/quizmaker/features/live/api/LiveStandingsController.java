package uk.gegc.quizmaker.features.live.api;

import com.fasterxml.jackson.annotation.JsonInclude;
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
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.live.application.LiveStandingsService;
import uk.gegc.quizmaker.features.live.application.LiveStandingsService.Page;
import uk.gegc.quizmaker.features.live.application.LiveStandingsService.Paging;
import uk.gegc.quizmaker.features.live.application.LiveStandingsService.Visibility;
import uk.gegc.quizmaker.features.live.config.LiveJoinProperties;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.StandingsPolicy;
import uk.gegc.quizmaker.features.live.domain.model.LiveStandingsException;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import static uk.gegc.quizmaker.features.live.api.LiveAdmissionController.GRANT_HEADER;
import static uk.gegc.quizmaker.features.live.api.LiveAdmissionController.PREFIX;
import static uk.gegc.quizmaker.features.live.application.LiveStandingsService.VERSION_PATTERN;

@RestController
@Tag(name = "Live Quiz")
@SecurityRequirement(name = "bearerAuth")
@ConditionalOnProperty(name = {LiveJoinProperties.ENABLED, LiveStandingsService.HTTP_ENABLED}, havingValue = "true")
@ApiResponse(responseCode = "400", description = "Invalid request", content = @Content(
        mediaType = "application/problem+json", schema = @Schema(implementation = LiveStandingsController.StandingsProblem.class)))
@ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(
        mediaType = "application/problem+json", schema = @Schema(implementation = LiveStandingsController.StandingsProblem.class)))
@ApiResponse(responseCode = "404", description = "Session or current authority unavailable", content = @Content(
        mediaType = "application/problem+json", schema = @Schema(implementation = LiveStandingsController.StandingsProblem.class)))
@ApiResponse(responseCode = "409", description = "Stale version, changed command or publication unavailable for this phase or policy",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = LiveStandingsController.StandingsProblem.class)))
@ApiResponse(responseCode = "503", description = "Current standings temporarily unavailable", content = @Content(
        mediaType = "application/problem+json", schema = @Schema(implementation = LiveStandingsController.StandingsProblem.class)))
public class LiveStandingsController {
    private static final String PARTICIPANT = PREFIX + "/{sessionId}/standings";
    private static final String HOST = PREFIX + "/{sessionId}/host/{quizId}/standings";
    private static final String PAGING = """
            Online only. Private, no-store. Take nextOffset and version from the last response to continue.
            On 409 restart at the first page. Order is points descending, tie time ascending, earlier accepted
            completion, then a stable pseudonym. Timing is server-measured in microseconds.
            """;
    private static final String HOST_SCOPE = "Requires the recorded host, current quiz ownership, and QUIZ_UPDATE. ";

    private final LiveStandingsService service;

    public LiveStandingsController(LiveStandingsService service) {
        this.service = service;
    }

    @GetMapping(path = PARTICIPANT, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getLiveParticipantStandings", summary = "Read released individual standings",
            description = """
                    Requires a current account, original current Live grant and active membership, including after finish.
                    HIDDEN and PENDING omit entries and version. Only the currently released round range is visible.
                    END_OF_SESSION remains PENDING until the final round is closed and all accepted responses have
                    committed scores. Score processing can continue after the answer acknowledgement.
                    """ + PAGING, parameters = {
                @Parameter(in = ParameterIn.HEADER, name = GRANT_HEADER, required = true,
                        schema = @Schema(pattern = "^[A-Za-z0-9_-]{43}$")),
                @Parameter(in = ParameterIn.QUERY, name = "offset", schema = @Schema(type = "integer", minimum = "0", maximum = "499", defaultValue = "0")),
                @Parameter(in = ParameterIn.QUERY, name = "limit", schema = @Schema(type = "integer", minimum = "1", maximum = "100", defaultValue = "50")),
                @Parameter(in = ParameterIn.QUERY, name = "version", description = "Required when offset is positive",
                        schema = @Schema(pattern = VERSION_PATTERN))})
    @ApiResponse(responseCode = "200", description = "Released page or current visibility", content = @Content(
            schema = @Schema(implementation = ParticipantStandings.class), examples = @ExampleObject(value = """
                    {"visibility":"HIDDEN"}
                    """)))
    public ResponseEntity<ParticipantStandings> participant(@PathVariable UUID sessionId, HttpServletRequest request) {
        var page = service.participant(sessionId, LiveAdmissionController.grantHeader(request), paging(request));
        return ok(new ParticipantStandings(page.visibility(), page.version(), page.nextOffset(),
                entries(page)));
    }

    @GetMapping(path = HOST, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getLiveHostStandings", summary = "Preview individual standings as host", description =
            HOST_SCOPE + "NEVER omits entries and version. Scoring may still be pending. " + PAGING, parameters = {
                @Parameter(in = ParameterIn.QUERY, name = "offset", schema = @Schema(type = "integer", minimum = "0", maximum = "499", defaultValue = "0")),
                @Parameter(in = ParameterIn.QUERY, name = "limit", schema = @Schema(type = "integer", minimum = "1", maximum = "100", defaultValue = "50")),
                @Parameter(in = ParameterIn.QUERY, name = "version", description = "Required when offset is positive",
                        schema = @Schema(pattern = VERSION_PATTERN))})
    @ApiResponse(responseCode = "200", description = "Current host preview or hidden policy", content = @Content(
            schema = @Schema(implementation = HostStandings.class), examples = @ExampleObject(value = """
                    {"policy":"NEVER","visibility":"HIDDEN","scoringPending":false}
                    """)))
    public ResponseEntity<HostStandings> host(@PathVariable UUID sessionId, @PathVariable UUID quizId,
                                              HttpServletRequest request) {
        var host = service.host(quizId, sessionId, paging(request));
        var page = host.page();
        return ok(new HostStandings(host.policy(), page.visibility(), host.scoringPending(), page.version(),
                page.nextOffset(), entries(page)));
    }

    @PostMapping(path = HOST + "/publish", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "publishLiveHostStandings", summary = "Publish a ready individual standings version",
            description = HOST_SCOPE + """
                    Only for HOST_RELEASE with a current nonempty preview and no accepted answers awaiting scores.
                    Send a single JSON command document. Repeat the same commandId and previewVersion after an uncertain
                    outcome. Exact replay returns
                    the original publication version after checking current host authority. Online, private, no-store.
                    """)
    @ApiResponse(responseCode = "200", description = "Publication receipt", content = @Content(
            schema = @Schema(implementation = PublishedStandings.class), examples = @ExampleObject(value = """
                    {"version":"02853cd94ac4524131f9ac03b452fe5d68091e6a57c3656eb4578d0ab489be92"}
                    """)))
    public ResponseEntity<PublishedStandings> publish(@PathVariable UUID sessionId, @PathVariable UUID quizId,
                                                      @Valid @RequestBody PublishStandings request) {
        return ok(new PublishedStandings(service.publish(quizId, sessionId, request.commandId(), request.previewVersion())));
    }

    private static Paging paging(HttpServletRequest request) {
        String offset = single(request, "offset");
        String limit = single(request, "limit");
        try {
            return new Paging(offset == null ? 0 : Integer.parseInt(offset),
                    limit == null ? 50 : Integer.parseInt(limit), single(request, "version"));
        } catch (NumberFormatException failure) {
            throw new LiveStandingsException(LiveStandingsException.Reason.INVALID);
        }
    }

    private static String single(HttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        if (values != null && values.length != 1) throw new LiveStandingsException(LiveStandingsException.Reason.INVALID);
        return values == null ? null : values[0];
    }

    private static List<StandingEntry> entries(Page page) {
        return page.version() == null ? null : page.entries().stream().map(row -> new StandingEntry(
                row.rank(), row.pseudonym(), row.points(), row.tieTimeMicros())).toList();
    }

    private static <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(body);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ParticipantStandings(Visibility visibility, @Schema(pattern = VERSION_PATTERN) String version,
                                       Integer nextOffset, List<StandingEntry> entries) {
        @Override public String toString() { return "ParticipantStandings"; }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record HostStandings(StandingsPolicy policy, Visibility visibility, boolean scoringPending,
                                @Schema(pattern = VERSION_PATTERN) String version, Integer nextOffset, List<StandingEntry> entries) {
        @Override public String toString() { return "HostStandings"; }
    }

    public record StandingEntry(@Schema(minimum = "1", maximum = "500") int rank, String pseudonym,
                                @Schema(minimum = "0") int points, @Schema(minimum = "0",
            description = "Sum of server-measured tie times, in microseconds") long tieTimeMicros) { }

    public record PublishStandings(@NotNull UUID commandId, @NotNull @Pattern(regexp = VERSION_PATTERN) String previewVersion) {
        @Override public String toString() { return "PublishStandings"; }
    }

    public record PublishedStandings(@Schema(pattern = VERSION_PATTERN) String version) {
        @Override public String toString() { return "PublishedStandings"; }
    }

    public record StandingsProblem(URI type, String title, int status, String detail, URI instance) { }
}
