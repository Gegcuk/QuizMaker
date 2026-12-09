package uk.gegc.quizmaker.features.live.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.live.application.LiveAdmissionService;
import uk.gegc.quizmaker.features.live.config.LiveJoinProperties;

@RestController
@Tag(name = "Live Quiz")
@ConditionalOnProperty(name = LiveJoinProperties.ENABLED, havingValue = "true")
public class LiveAdmissionController {
    public static final String PREFIX = "/api/v2/live/sessions";
    public static final String GRANT_HEADER = "X-Live-Join-Grant";
    private static final String PROBLEM = MediaType.APPLICATION_PROBLEM_JSON_VALUE;
    private final LiveAdmissionService service;

    public LiveAdmissionController(LiveAdmissionService service) {
        this.service = service;
    }

    @PostMapping(path = PREFIX + "/{sessionId}/join", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "joinLiveSession", summary = "Claim a seat in an individual Live session",
            security = @SecurityRequirement(name = "bearerAuth"),
            parameters = @Parameter(name = GRANT_HEADER, in = ParameterIn.HEADER, required = true,
                    description = "Opaque, case-sensitive, 43-character Live grant",
                    schema = @Schema(minLength = 43, maxLength = 43, pattern = "^[A-Za-z0-9_-]{43}$")),
            description = """
                    Requires an authenticated, active account and a current grant for that exact account and session.
                    An account or session ID alone confers no access. A fresh command can join before the session
                    finishes, subject to capacity. After start, only rounds opened after the admission commits are
                    eligible. A missed round exposes no item and contributes no score or tie time.
                    On an unknown outcome retry the same session, full body and grant. An exact retry returns the stored
                    membership and time even if the lobby has filled or started, while the same grant and account
                    remain current and the participant has not left or been removed. A different command or grant
                    cannot create a second membership for the account.
                    The account quota is shared across replicas on the same store and key. This route is opt-in and
                    adds no offline, team, or guest support. Web and iOS clients send the grant only in the header.
                    """,
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = LiveJoinRequest.class),
                            examples = @ExampleObject(value = """
                                    {"commandId":"00ca37d7-da3b-494d-8a46-68b0dad47c97"}
                                    """))))
    @ApiResponse(responseCode = "200", description = "The durable membership acknowledgement, including exact replay",
            content = @Content(schema = @Schema(implementation = LiveJoinAcknowledgement.class)))
    @ApiResponse(responseCode = "400", description = "Invalid identifier or command body. Send one JSON object with no trailing content.",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = LiveJoinProblem.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = LiveJoinProblem.class)))
    @ApiResponse(responseCode = "404", description = "Session or applicable grant is unavailable",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = LiveJoinProblem.class)))
    @ApiResponse(responseCode = "409", description = "FULL, CLOSED for a finished session, or COMMAND_CONFLICT after verifying the grant",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = LiveJoinConflict.class)))
    @ApiResponse(responseCode = "429", description = "Account quota exceeded",
            headers = @Header(name = "Retry-After", description = "Whole seconds until a request may be admitted",
                    schema = @Schema(type = "integer", minimum = "1")),
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = LiveJoinProblem.class)))
    @ApiResponse(responseCode = "503", description = "Admission unavailable or result unknown",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = LiveJoinProblem.class)))
    public ResponseEntity<LiveJoinAcknowledgement> join(@PathVariable UUID sessionId,
            @Valid @RequestBody LiveJoinRequest request, HttpServletRequest http) {
        var membership = service.join(sessionId, request.commandId(), grantHeader(http));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                .body(new LiveJoinAcknowledgement(membership.id(), membership.admittedAt()));
    }

    static String grantHeader(HttpServletRequest http) {
        return LiveRequestPrivacy.grant(http);
    }

    public record LiveJoinRequest(@NotNull UUID commandId) { }

    public record LiveJoinAcknowledgement(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID membershipId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "UTC server time, with microsecond precision")
            Instant admittedAt) { }

    public record LiveJoinProblem(@Schema(type = "string", format = "uri-reference") URI type,
            String title, Integer status, String detail, @Schema(type = "string", format = "uri-reference") URI instance,
            Instant timestamp) { }

    @Schema(description = "RFC 7807 Problem Detail for an authorized admission conflict")
    public record LiveJoinConflict(@Schema(type = "string", format = "uri-reference") URI type,
            String title, Integer status, String detail, @Schema(type = "string", format = "uri-reference") URI instance,
            Instant timestamp,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) ConflictCode code) {
        public enum ConflictCode { FULL, CLOSED, COMMAND_CONFLICT }
    }
}
