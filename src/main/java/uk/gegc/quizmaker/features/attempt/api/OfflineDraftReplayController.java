package uk.gegc.quizmaker.features.attempt.api;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.exc.InvalidTypeIdException;
import com.fasterxml.jackson.databind.type.LogicalType;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Validator;
import java.io.IOException;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.attempt.api.dto.OfflineDraftReplayRequest;
import uk.gegc.quizmaker.features.attempt.api.dto.OfflineDraftReplayResponse;
import uk.gegc.quizmaker.features.attempt.api.dto.OfflineDraftReplayResponse.Problem;
import uk.gegc.quizmaker.features.attempt.application.OfflineDraftReplayService;
import uk.gegc.quizmaker.features.attempt.application.OfflineDraftReplayService.*;
import uk.gegc.quizmaker.features.attempt.application.ResponseBatchAcceptanceService;
import uk.gegc.quizmaker.features.attempt.config.OfflineDraftReplayProperties;

@RestController
@Tag(name = "Offline Practice")
@ConditionalOnProperty(name = OfflineDraftReplayProperties.ENABLED, havingValue = "true")
public class OfflineDraftReplayController {
    public static final String PATH = "/api/v2/attempts/{attemptId}/offline-packages/{packageId}/draft-replay";
    private static final String PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON_VALUE;
    private final OfflineDraftReplayService replay;
    private final ObjectMapper json;
    private final Validator validator;

    public OfflineDraftReplayController(OfflineDraftReplayService replay, ObjectMapper mapper, Validator validator) {
        this.replay = replay;
        this.validator = validator;
        json = mapper.copy().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                        DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT).disable(MapperFeature.ALLOW_COERCION_OF_SCALARS);
        json.coercionConfigFor(LogicalType.Textual).setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
    }

    @PostMapping(value = PATH, consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "replayOfflineDrafts", summary = "Replay private drafts from an authorized offline package",
            security = @SecurityRequirement(name = "bearerAuth"), description = "Requires the bound authenticated participant, "
            + "current ATTEMPT_READ and ATTEMPT_CREATE, current quiz authority and a saved policy permitting private drafts. "
            + "Send version 1, at most 500 contiguous positive sequences, up to 5 MiB JSON and 32 KiB per text value. "
            + "The entire queue must satisfy the existing response limits before any command runs, including "
            + "10,000 Unicode code points per OPEN answer or FILL_GAP entry and 65,536 UTF-8 bytes per response. "
            + "Fresh commands start at the next sequence; exact retries reuse sequence, commandId and canonical draft input. "
            + "Each command commits independently. Processing stops on the first denial or conflict. Authorized progress "
            + "may include preceding receipts and the next sequence/current attempt version. Later commands stay queued. "
            + "After an unknown outcome, retry the identical queue. Drafts do not accept or grade answers. "
            + "The route is disabled by default. The account quota is shared across installations using the same store and key.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = OfflineDraftReplayRequest.class), examples = @ExampleObject(value = """
                            {"version":1,"commands":[{"version":1,"sequence":1,"commandId":"00000000-0000-0000-0000-000000000001",
                            "type":"SAVE_DRAFT","formItemId":"00000000-0000-0000-0000-000000000002","expectedStateVersion":1,
                            "expectedDraftVersion":0,"response":{"type":"TRUE_FALSE","answer":true}}]}
                            """))))
    @ApiResponse(responseCode = "200", description = "Committed or exact replayed receipts in request order",
            content = @Content(schema = @Schema(implementation = OfflineDraftReplayResponse.class)))
    @ApiResponse(responseCode = "400", description = "Malformed identifiers or JSON", content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "404", description = "Absent, inaccessible, ineligible or revoked package", content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "409", description = "Sequence gap, stale version, forbidden action or command conflict", content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "410", description = "Authorized package expired", content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "413", description = "Request exceeds a replay envelope limit of 5 MiB of JSON, 500 commands, "
            + "or 32 KiB of UTF-8 per text value.", content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "422", description = "Unsupported or invalid draft command. Within the replay envelope limits, "
            + "this includes exceeding 10,000 Unicode code points per OPEN answer or FILL_GAP entry, or 65,536 UTF-8 bytes per response.",
            content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "429", description = "Account replay quota exceeded", headers = @Header(name = "Retry-After", schema = @Schema(type = "integer")), content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "503", description = "Service unavailable or unknown command outcome", content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = Problem.class)))
    public ResponseEntity<OfflineDraftReplayResponse> replay(@PathVariable UUID attemptId, @PathVariable UUID packageId,
                                                              HttpServletRequest request) {
        var outcome = replay.replay(new Request(attemptId, packageId, () -> readBatch(request)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(OfflineDraftReplayResponse.from(outcome));
    }

    private Batch readBatch(HttpServletRequest request) {
        int limit = ResponseBatchAcceptanceService.MAX_BODY_BYTES;
        if (request.getContentLengthLong() > limit) throw new Failure(Reason.LIMIT);
        byte[] body;
        OfflineDraftReplayRequest input;
        try {
            body = request.getInputStream().readNBytes(limit + 1);
            if (body.length > limit) throw new Failure(Reason.LIMIT);
            input = json.readValue(body, OfflineDraftReplayRequest.class);
        } catch (InvalidTypeIdException invalid) {
            throw new Failure(Reason.INVALID);
        } catch (IOException invalid) {
            throw new Failure(Reason.MALFORMED);
        }
        if (input == null) throw new Failure(Reason.MALFORMED);
        if (input.commands() != null && input.commands().size() > ResponseBatchAcceptanceService.MAX_ITEMS)
            throw new Failure(Reason.LIMIT);
        if (!validator.validate(input).isEmpty()) throw new Failure(Reason.INVALID);
        var commands = input.commands().stream().map(this::command).toList();
        return new Batch(input.version(), body.length, commands);
    }

    private Draft command(OfflineDraftReplayRequest.Command value) {
        var response = value instanceof OfflineDraftReplayRequest.Save save ? save.response() : null;
        return new Draft(value.version(), value.sequence(), value.commandId(), value.type(), value.formItemId(),
                value.expectedStateVersion(), value.expectedDraftVersion(), response == null ? null : response.type(),
                response == null ? null : json.valueToTree(response));
    }
}
