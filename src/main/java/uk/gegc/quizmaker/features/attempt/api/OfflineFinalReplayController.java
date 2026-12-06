package uk.gegc.quizmaker.features.attempt.api;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidTypeIdException;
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
import uk.gegc.quizmaker.features.attempt.api.dto.OfflineFinalReplayRequest;
import uk.gegc.quizmaker.features.attempt.api.dto.OfflineFinalReplayResponse;
import uk.gegc.quizmaker.features.attempt.api.dto.OfflineFinalReplayResponse.Problem;
import uk.gegc.quizmaker.features.attempt.application.OfflineFinalReplayService;
import uk.gegc.quizmaker.features.attempt.application.OfflineFinalReplayService.*;
import uk.gegc.quizmaker.features.attempt.application.ResponseBatchAcceptanceService;
import uk.gegc.quizmaker.features.attempt.config.OfflineFinalReplayProperties;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type;

@RestController
@Tag(name = "Offline Practice")
@ConditionalOnProperty(name = OfflineFinalReplayProperties.ENABLED, havingValue = "true")
public class OfflineFinalReplayController {
    public static final String PATH = "/api/v2/attempts/{attemptId}/offline-packages/{packageId}/replay";
    private static final String PROBLEM = MediaType.APPLICATION_PROBLEM_JSON_VALUE;
    private final OfflineFinalReplayService replay;
    private final ObjectMapper json;
    private final Validator validator;

    public OfflineFinalReplayController(OfflineFinalReplayService replay, ObjectMapper mapper, Validator validator) {
        this.replay = replay;
        this.json = OfflineReplayJson.strictMapper(mapper).addMixIn(OfflineFinalReplayRequest.Command.class, CommandJson.class);
        this.validator = validator;
    }

    @PostMapping(value = PATH, consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "replayOfflineResponsesAndSubmit", summary = "Replay confirmed answers and an optional final submit",
            security = @SecurityRequirement(name = "bearerAuth"), description = "For untimed personal fixed-form practice only. "
            + "Requires the bound authenticated participant, current ATTEMPT_READ and ATTEMPT_CREATE, and current quiz authority. "
            + "The package is scoped to the same participant, attempt and form. Submit has no answers and must be the last command. "
            + "Draft and final replay use one package sequence. Send version 1, at most 500 contiguous positive sequences, "
            + "up to 5 MiB JSON and 32 KiB UTF-8 per text value. Each command commits independently using ordinary online rules. "
            + "The first rejected command stops processing. Earlier commits remain valid and authorized progress may include "
            + "their receipts and the current execution state, state version and next sequence. No effect of a rejected command commits. "
            + "After response loss retry the same sequence, commandId and complete command; valid exact retries return the "
            + "original result references. The route is disabled by default and uses an independent durable account quota.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = OfflineFinalReplayRequest.class), examples = @ExampleObject(value = """
                            {"version":1,"commands":[{"version":1,"sequence":1,"commandId":"00000000-0000-0000-0000-000000000001",
                            "type":"SUBMIT_ANSWER","formItemId":"00000000-0000-0000-0000-000000000002","expectedStateVersion":1,
                            "response":{"type":"TRUE_FALSE","answer":true}},
                            {"version":1,"sequence":2,"commandId":"00000000-0000-0000-0000-000000000003",
                            "type":"SUBMIT_ATTEMPT","expectedStateVersion":2,"completionConfirmed":true}]}
                            """))))
    @ApiResponse(responseCode = "200", description = "Committed or exact replayed receipts in request order",
            content = @Content(schema = @Schema(implementation = OfflineFinalReplayResponse.class)))
    @ApiResponse(responseCode = "400", description = "Malformed identifiers or JSON", content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "404", description = "Absent, inaccessible, ineligible or revoked package or attempt", content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "409", description = "Sequence gap, stale or terminal execution, command conflict, or missing exact-submit evidence", content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "410", description = "Authorized package expired", content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "413", description = "Queue exceeds 5 MiB JSON, 500 commands, or 32 KiB UTF-8 per text value",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "422", description = "Invalid command, denied submit, unsupported version, or an answer "
            + "exceeding 10,000 Unicode code points per OPEN answer or FILL_GAP entry, or 65,536 UTF-8 bytes per response",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "429", description = "Account final replay quota exceeded",
            headers = @Header(name = "Retry-After", schema = @Schema(type = "integer")), content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    @ApiResponse(responseCode = "503", description = "Service unavailable, corrupt evidence during first submit, or unknown command outcome", content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = Problem.class)))
    public ResponseEntity<OfflineFinalReplayResponse> replay(@PathVariable UUID attemptId, @PathVariable UUID packageId,
                                                             HttpServletRequest request) {
        var result = replay.replay(new Request(attemptId, packageId, () -> readBatch(request)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(OfflineFinalReplayResponse.from(result));
    }

    private Batch readBatch(HttpServletRequest request) {
        int limit = ResponseBatchAcceptanceService.MAX_BODY_BYTES;
        if (request.getContentLengthLong() > limit) throw new Failure(Reason.LIMIT);
        try {
            byte[] bytes = request.getInputStream().readNBytes(limit + 1);
            if (bytes.length > limit) throw new Failure(Reason.LIMIT);
            var input = json.readValue(bytes, OfflineFinalReplayRequest.class);
            if (input == null) throw new Failure(Reason.MALFORMED);
            if (input.commands() != null && input.commands().size() > ResponseBatchAcceptanceService.MAX_ITEMS)
                throw new Failure(Reason.LIMIT);
            if (!validator.validate(input).isEmpty()) throw new Failure(Reason.INVALID);
            return new Batch(input.version(), bytes.length, input.commands().stream().map(this::command).toList());
        } catch (InvalidTypeIdException invalid) {
            throw new Failure(Reason.INVALID);
        } catch (IOException invalid) {
            throw new Failure(Reason.MALFORMED);
        }
    }

    private Command command(OfflineFinalReplayRequest.Command command) {
        if (command instanceof OfflineFinalReplayRequest.Answer answer) {
            return new Command(answer.version(), answer.sequence(), answer.commandId(), answer.expectedStateVersion(),
                    Type.SUBMIT_ANSWER, answer.formItemId(), answer.response().type(), json.valueToTree(answer.response()), null);
        }
        var submit = (OfflineFinalReplayRequest.Submit) command;
        return new Command(submit.version(), submit.sequence(), submit.commandId(), submit.expectedStateVersion(),
                Type.SUBMIT_ATTEMPT, null, null, null, submit.completionConfirmed());
    }

    // Keep Jackson dispatch local so OpenAPI publishes closed command objects without inheritance.
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "type")
    @JsonSubTypes({@JsonSubTypes.Type(value = OfflineFinalReplayRequest.Answer.class, name = "SUBMIT_ANSWER"),
            @JsonSubTypes.Type(value = OfflineFinalReplayRequest.Submit.class, name = "SUBMIT_ATTEMPT")})
    private interface CommandJson { }
}
