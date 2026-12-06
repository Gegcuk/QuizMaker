package uk.gegc.quizmaker.features.live.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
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
import uk.gegc.quizmaker.features.live.application.LiveMembershipService;
import uk.gegc.quizmaker.features.live.application.LiveMembershipService.Command;
import uk.gegc.quizmaker.features.live.application.LiveMembershipService.EndedMembership;
import uk.gegc.quizmaker.features.live.config.LiveJoinProperties;
import uk.gegc.quizmaker.features.live.domain.model.LiveMembershipEnd;

import static uk.gegc.quizmaker.features.live.api.LiveAdmissionController.GRANT_HEADER;
import static uk.gegc.quizmaker.features.live.api.LiveAdmissionController.PREFIX;

@RestController
@Tag(name = "Live Quiz")
@ConditionalOnProperty(name = {LiveJoinProperties.ENABLED, LiveMembershipService.HTTP_ENABLED}, havingValue = "true")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "Invalid identifier or command body",
                content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                        schema = @Schema(implementation = LiveMembershipController.LiveMembershipProblem.class))),
        @ApiResponse(responseCode = "401", description = "Authentication required",
                content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                        schema = @Schema(implementation = LiveMembershipController.LiveMembershipProblem.class))),
        @ApiResponse(responseCode = "404", description = "Live membership or required authority is unavailable",
                content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                        schema = @Schema(implementation = LiveMembershipController.LiveMembershipProblem.class))),
        @ApiResponse(responseCode = "503", description = "Membership operation unavailable or outcome unknown",
                content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                        schema = @Schema(implementation = LiveMembershipController.LiveMembershipProblem.class)))
})
public class LiveMembershipController {
    private static final String CONFLICT = "The membership version or terminal command conflicts";
    private final LiveMembershipService service;

    public LiveMembershipController(LiveMembershipService service) {
        this.service = service;
    }

    @PostMapping(path = PREFIX + "/{sessionId}/reconnect", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "reconnectLiveMembership", summary = "Restore an existing individual Live membership",
            security = @SecurityRequirement(name = "bearerAuth"),
            parameters = @Parameter(name = GRANT_HEADER, in = ParameterIn.HEADER, required = true,
                    description = "Original grant for this account and membership. Expiry is unchanged.",
                    schema = @Schema(minLength = 43, maxLength = 43, pattern = "^[A-Za-z0-9_-]{43}$")),
            description = "Resolves the current active account and its exact existing membership. Repeating the request "
                    + "returns the same active membership without using another seat. Expiry, revocation, departure, "
                    + "removal and session completion prevent restoration. No request body or snapshot is needed.")
    @ApiResponse(responseCode = "200", description = "The same active membership",
            content = @Content(schema = @Schema(implementation = LiveReconnectAcknowledgement.class)))
    public ResponseEntity<LiveReconnectAcknowledgement> reconnect(@PathVariable UUID sessionId, HttpServletRequest http) {
        var membership = service.reconnect(sessionId, LiveAdmissionController.grantHeader(http));
        return ok(new LiveReconnectAcknowledgement(membership.membershipId(), membership.admittedAt(), membership.version()));
    }

    @PostMapping(path = PREFIX + "/{sessionId}/leave", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "leaveLiveMembership", summary = "End your own individual Live membership",
            security = @SecurityRequirement(name = "bearerAuth"),
            parameters = @Parameter(name = GRANT_HEADER, in = ParameterIn.HEADER, required = true,
                    description = "Original, current grant for the authenticated participant and membership",
                    schema = @Schema(minLength = 43, maxLength = 43, pattern = "^[A-Za-z0-9_-]{43}$")),
            description = "Requires an active account and the grant originally used for the caller's membership. "
                    + "An exact retry with current authority returns the saved departure. It never restores participation. "
                    + "After an unknown outcome repeat the same session, full command and grant.")
    @ApiResponse(responseCode = "200", description = "Saved departure, including authorized exact replay",
            content = @Content(schema = @Schema(implementation = LiveMembershipEndAcknowledgement.class)))
    @ApiResponse(responseCode = "409", description = CONFLICT, content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = LiveMembershipConflict.class)))
    public ResponseEntity<LiveMembershipEndAcknowledgement> leave(@PathVariable UUID sessionId,
            @RequestBody @Valid LiveLeaveRequest request, HttpServletRequest http) {
        var result = service.leave(sessionId, new Command(request.commandId(), request.expectedVersion()),
                LiveAdmissionController.grantHeader(http));
        return ok(LiveMembershipEndAcknowledgement.from(result));
    }

    @PostMapping(path = PREFIX + "/{sessionId}/memberships/{membershipId}/remove",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "removeLiveMembership", summary = "Remove a participant from your individual Live session",
            security = @SecurityRequirement(name = "bearerAuth"),
            description = "Requires the recorded host, current ownership of the specified quiz and QUIZ_UPDATE. "
                    + "Removal ends the exact membership without deleting historical evidence. After an unknown outcome "
                    + "retry the same session, membership and full command. Replay rechecks current host authority.")
    @ApiResponse(responseCode = "200", description = "Saved removal, including authorized exact replay",
            content = @Content(schema = @Schema(implementation = LiveMembershipEndAcknowledgement.class)))
    @ApiResponse(responseCode = "409", description = CONFLICT, content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = LiveMembershipConflict.class)))
    public ResponseEntity<LiveMembershipEndAcknowledgement> remove(@PathVariable UUID sessionId,
            @PathVariable UUID membershipId, @RequestBody @Valid LiveRemoveRequest request) {
        var result = service.remove(request.quizId(), sessionId, membershipId,
                new Command(request.commandId(), request.expectedVersion()));
        return ok(LiveMembershipEndAcknowledgement.from(result));
    }

    private static <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(body);
    }

    public record LiveLeaveRequest(@NotNull @Schema(example = "00ca37d7-da3b-494d-8a46-68b0dad47c97") UUID commandId,
            @NotNull @PositiveOrZero @Schema(minimum = "0", example = "0") Integer expectedVersion) { }

    public record LiveRemoveRequest(@NotNull @Schema(example = "0b2ab6fc-05d9-4983-8702-7c7295896544") UUID quizId,
            @NotNull @Schema(example = "08896f18-3856-4d78-91d2-bb1d646ca820") UUID commandId,
            @NotNull @PositiveOrZero @Schema(minimum = "0", example = "0") Integer expectedVersion) { }

    public record LiveReconnectAcknowledgement(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID membershipId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "UTC server time, microsecond precision")
            Instant admittedAt, @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "0") int version) { }

    public record LiveMembershipEndAcknowledgement(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID membershipId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "1") int version,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LiveMembershipEnd state,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "UTC server time, microsecond precision")
            Instant endedAt) {
        static LiveMembershipEndAcknowledgement from(EndedMembership result) {
            return new LiveMembershipEndAcknowledgement(result.membershipId(), result.version(), result.state(), result.endedAt());
        }
    }

    public record LiveMembershipProblem(@Schema(type = "string", format = "uri-reference") URI type,
            String title, Integer status, String detail, @Schema(type = "string", format = "uri-reference") URI instance,
            Instant timestamp) { }

    public record LiveMembershipConflict(@Schema(type = "string", format = "uri-reference") URI type,
            String title, Integer status, String detail, @Schema(type = "string", format = "uri-reference") URI instance,
            Instant timestamp,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = "COMMAND_CONFLICT") String code) { }
}
