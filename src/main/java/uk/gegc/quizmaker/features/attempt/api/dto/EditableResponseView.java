package uk.gegc.quizmaker.features.attempt.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

@Schema(name = "EditableResponseView", description = "Private response summary in saved form order at one attempt state version.")
public record EditableResponseView(UUID attemptId, long stateVersion, boolean canEdit, boolean canSubmit, List<Item> items) {
    public enum Status { EMPTY, EDITABLE, PENDING_CONFIRMATION }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "EditableResponseItem")
    public record Item(UUID formItemId, long draftVersion, Status status,
                       @Schema(description = "The participant's own value, using stable option IDs. "
                               + "Omitted for empty items and marks with no proposal.",
                               oneOf = {AcceptResponseRequest.Single.class, AcceptResponseRequest.Multiple.class,
                                       AcceptResponseRequest.Truth.class, AcceptResponseRequest.Ordering.class,
                                       AcceptResponseRequest.Gaps.class, AcceptResponseRequest.Open.class,
                                       AcceptResponseRequest.Matching.class, AcceptResponseRequest.Compliance.class})
                       AcceptResponseRequest.Response response) {
        @Override public String toString() { return "EditableResponseItem[redacted]"; }
    }

    @Override public String toString() { return "EditableResponseView[redacted]"; }
}
