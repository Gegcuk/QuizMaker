package uk.gegc.quizmaker.features.recording.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.recording.api.dto.RecordingStatus;
import uk.gegc.quizmaker.features.recording.application.RecordingStatusService;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON_VALUE;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = RecordingStatusService.ENABLED, havingValue = "true")
@SecurityRequirement(name = "bearerAuth")
public class RecordingStatusController {
    public static final String PATH = "/api/v1/recordings/{recordingId}";
    private final RecordingStatusService statuses;

    @GetMapping(path = PATH, produces = APPLICATION_JSON_VALUE)
    @Operation(operationId = "getRecordingStatus", summary = "Read a private recording's current state",
            tags = "Recordings", description = """
            Online, owner only. Requires current TRANSCRIPTION_CREATE and matching scope. Read again after reconnect.
            Reading never confirms, retries, reserves tokens or starts work. All known background states return 200,
            including INVALID_SOURCE, PROCESSING_UNAVAILABLE (local check), PROVIDER_UNAVAILABLE (temporary outage)
            and RECONCILIATION_PENDING (uncertain outcome, wait for resolution). PUBLISHING is not delivery.
            After definitive failure, reuse within reuseUntil requires fresh confirmation. Only an eligible owner
            with QUIZ_CREATE can see a separate generation offer. AWAITING_GENERATION_CONFIRMATION is delivered.
            Optional fields are omitted when inapplicable. Unknown states must not enable new actions.
            """)
    @ApiResponse(responseCode = "200", description = "Current state, private and no-store",
            content = @Content(mediaType = APPLICATION_JSON_VALUE, schema = @Schema(implementation = RecordingStatus.class),
                    examples = @ExampleObject(value = """
                            {"recordingId":"b6a60c4c-9e64-40a7-9071-3cbb94830d13",
                             "sourceRevisionId":"95de8070-4141-4650-a41a-930b3b505668",
                             "stageVersion":4,"state":"INSUFFICIENT_FUNDS","expiresAt":"2026-12-15T14:00:00Z",
                             "tracks":[],"transcriptionOffer":{"offerId":"c21f25c1-b3c2-4236-a336-072e7f489dd7",
                             "tokens":304},"actions":["TOP_UP"]}
                            """)))
    @ApiResponse(responseCode = "400", description = "invalid-argument — malformed recording UUID",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = RecordingProblem.class)))
    @ApiResponse(responseCode = "401", description = "unauthorized — sign in again",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = RecordingProblem.class)))
    @ApiResponse(responseCode = "403", description = "access-denied — missing current transcription permission",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = RecordingProblem.class)))
    @ApiResponse(responseCode = "404", description = "resource-not-found — missing or outside owner scope",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = RecordingProblem.class)))
    @ApiResponse(responseCode = "503", description = "processing-failed — state unavailable, inconsistent or unsupported",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = RecordingProblem.class)))
    public ResponseEntity<RecordingStatus> read(
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String recordingId) {
        UUID id;
        try {
            id = UUID.fromString(recordingId);
            if (!id.toString().equalsIgnoreCase(recordingId)) throw new IllegalArgumentException();
        } catch (IllegalArgumentException malformed) {
            throw new RecordingStatusService.ReadFailure(RecordingStatusService.Failure.INVALID_ID);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(statuses.read(id));
    }

    public record RecordingProblem(URI type, String title, int status, String detail,
            @Schema(type = "string", format = "uri-reference") URI instance, Instant timestamp) { }
}
