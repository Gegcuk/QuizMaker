package uk.gegc.quizmaker.features.attempt.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.attempt.api.dto.AcceptResponseRequest;
import uk.gegc.quizmaker.features.attempt.api.dto.EditableResponseView;
import uk.gegc.quizmaker.features.attempt.application.DraftCommandService;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCommandException;

@RestController
@ConditionalOnProperty(name = "quizmaker.attempts.editable-responses-enabled", havingValue = "true")
@Tag(name = "Policy-driven Attempts")
public class EditableResponseController {
    private final DraftCommandService drafts;
    private final ObjectMapper json;

    public EditableResponseController(DraftCommandService drafts, ObjectMapper json) {
        this.drafts = drafts;
        this.json = json;
    }

    @GetMapping(value = "/api/v2/attempts/{attemptId}/editable-responses", produces = "application/json")
    @Operation(operationId = "readEditableResponses", summary = "Restore own editable responses and pending proposals",
            description = "Online read of a flat active attempt with a saved editable policy. Requires ATTEMPT_READ, "
                    + "the bound participant and current quiz ownership or full content editing authority. Bounded by the saved "
                    + "form, in its order, without pagination. canEdit and canSubmit use current access, timing, and completeness. "
                    + "Use stateVersion and draftVersion when editing. No scoring, "
                    + "answer keys, other participants' data or legacy draft payloads. Cache-Control: no-store.",
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponse(responseCode = "200", description = "Current editable and pending responses",
            content = @Content(schema = @Schema(implementation = EditableResponseView.class), examples = @ExampleObject(value = """
                    {"attemptId":"00000000-0000-0000-0000-000000000001","stateVersion":2,"canEdit":true,"canSubmit":false,"items":[
                      {"formItemId":"00000000-0000-0000-0000-000000000002","draftVersion":1,
                       "status":"PENDING_CONFIRMATION","response":{"type":"TRUE_FALSE","answer":true}}
                    ]}
                    """)))
    @ApiResponse(responseCode = "400", description = "Malformed identifier", content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "404", description = "Unavailable or inaccessible attempt", content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "409", description = "Attempt is closed or busy", content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "500", description = "Inconsistent saved evidence", content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "503", description = "Storage unavailable", content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<EditableResponseView> read(@PathVariable UUID attemptId) {
        var view = drafts.readEditable(attemptId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new EditableResponseView(view.attemptId(),
                view.stateVersion(), view.canEdit(), view.canSubmit(), view.items().stream().map(this::item).toList()));
    }

    private EditableResponseView.Item item(DraftCommandService.EditableItem item) {
        var status = item.intent() == null ? EditableResponseView.Status.EMPTY
                : EditableResponseView.Status.valueOf(item.intent().name());
        try {
            var response = item.response() == null ? null : json.treeToValue(item.response(), AcceptResponseRequest.Response.class);
            return new EditableResponseView.Item(item.formItemId(), item.draftVersion(), status, response);
        } catch (JsonProcessingException invalid) {
            throw new DraftCommandException(DraftCommandException.Reason.CORRUPT);
        }
    }
}
