package uk.gegc.quizmaker.features.live.api;

import com.fasterxml.jackson.databind.JsonNode;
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
import jakarta.validation.constraints.Positive;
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
import uk.gegc.quizmaker.features.live.application.LiveResponseService;
import uk.gegc.quizmaker.features.live.config.LiveJoinProperties;

@RestController
@Tag(name = "Live Quiz")
@ConditionalOnProperty(name = {LiveJoinProperties.ENABLED, LiveResponseService.HTTP_ENABLED}, havingValue = "true")
public class LiveResponseController {
    private static final String PROBLEM = MediaType.APPLICATION_PROBLEM_JSON_VALUE;
    private final LiveResponseService service;

    public LiveResponseController(LiveResponseService service) {
        this.service = service;
    }

    @PostMapping(path = LiveAdmissionController.PREFIX + "/{sessionId}/responses",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "submitLiveRoundResponse", summary = "Submit one response in the current individual Live round",
            security = @SecurityRequirement(name = "bearerAuth"),
            parameters = @Parameter(name = LiveAdmissionController.GRANT_HEADER, in = ParameterIn.HEADER, required = true,
                    description = "Current original grant for the authenticated account and its exact active membership",
                    schema = @Schema(pattern = "^[A-Za-z0-9_-]{43}$", minLength = 43, maxLength = 43)),
            description = """
                    Only the current active individual member may answer. The server samples MySQL UTC time before
                    waiting for membership and round locks. The window includes opening and excludes the deadline.
                    The round must still be open when authorized; client time never determines acceptance.
                    Use stable item and option IDs. The request body is limited to 66560 bytes.
                    After a missing or 503 acknowledgement, retry the same command ID and full body with current access.
                    The saved receipt is returned even after the round or session ends while the original grant and
                    membership remain valid. A new or changed command cannot overwrite a saved answer.
                    This operation never returns answer content, correctness, or scoring.
                    """,
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = LiveResponseRequest.class),
                            examples = @ExampleObject(value = """
                                    {"commandId":"10ca37d7-da3b-494d-8a46-68b0dad47c97","roundNumber":1,
                                     "expectedRoundVersion":2,"itemId":"20ca37d7-da3b-494d-8a46-68b0dad47c97",
                                     "response":{"type":"TRUE_FALSE","answer":true}}
                                    """))))
    @ApiResponse(responseCode = "200", description = "Durable acknowledgement, including authorized exact replay",
            content = @Content(schema = @Schema(implementation = LiveRoundResponseAcknowledgement.class)))
    @ApiResponse(responseCode = "400", description = "Malformed, oversized or invalid response command",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = LiveResponseProblem.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = LiveResponseProblem.class)))
    @ApiResponse(responseCode = "404", description = "Session or current membership authority unavailable",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = LiveResponseProblem.class)))
    @ApiResponse(responseCode = "409", description = "Authorized command conflict, wrong round or closed acceptance window",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = LiveResponseConflict.class)))
    @ApiResponse(responseCode = "503", description = "Temporarily unavailable or unknown commit outcome",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = LiveResponseProblem.class)))
    public ResponseEntity<LiveRoundResponseAcknowledgement> submit(@PathVariable UUID sessionId,
            @Valid @RequestBody LiveResponseRequest request, HttpServletRequest http) {
        var command = new LiveResponseService.Command(request.commandId(), request.roundNumber(),
                request.expectedRoundVersion(), request.itemId(), request.response());
        var saved = service.submit(sessionId, command, LiveAdmissionController.grantHeader(http));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                .body(new LiveRoundResponseAcknowledgement(saved.responseId(), saved.roundNumber(),
                        saved.roundVersion(), saved.itemId(), saved.receivedAt()));
    }

    public record LiveResponseRequest(@NotNull UUID commandId,
            @NotNull @Positive @Schema(minimum = "1") Integer roundNumber,
            @NotNull @PositiveOrZero @Schema(minimum = "0") Long expectedRoundVersion, @NotNull UUID itemId,
            @NotNull JsonNode response) {
        @Override public String toString() { return "LiveResponseRequest[redacted]"; }
    }

    public record LiveRoundResponseAcknowledgement(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID responseId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int roundNumber,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long roundVersion,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID itemId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "UTC MySQL receive time, microsecond precision")
            Instant receivedAt) { }

    public record LiveHotspotResponse(@Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = "HOTSPOT")
                                      String type, @NotNull UUID selectedRegionId) { }

    public record LiveResponseProblem(@Schema(type = "string", format = "uri-reference") URI type,
            String title, Integer status, String detail, @Schema(type = "string", format = "uri-reference") URI instance,
            Instant timestamp) { }

    public record LiveResponseConflict(@Schema(type = "string", format = "uri-reference") URI type,
            String title, Integer status, String detail, @Schema(type = "string", format = "uri-reference") URI instance,
            Instant timestamp, @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
            allowableValues = {"COMMAND_CONFLICT", "ROUND_CONFLICT", "WINDOW_CLOSED"}) String code) { }
}
