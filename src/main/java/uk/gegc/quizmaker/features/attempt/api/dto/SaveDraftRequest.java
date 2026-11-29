package uk.gegc.quizmaker.features.attempt.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import uk.gegc.quizmaker.features.attempt.application.DraftCommandService.Intent;

@Schema(name = "SaveDraftRequest", description = "Private provisional value. Saving never confirms an answer or grants feedback.")
public record SaveDraftRequest(@NotNull @Min(0) Long expectedStateVersion,
                               @NotNull @Min(0) @Max(Long.MAX_VALUE - 1) Long expectedDraftVersion,
                               @Valid @Schema(oneOf = {AcceptResponseRequest.Single.class, AcceptResponseRequest.Multiple.class,
                                       AcceptResponseRequest.Truth.class, AcceptResponseRequest.Ordering.class, AcceptResponseRequest.Gaps.class,
                                       AcceptResponseRequest.Open.class, AcceptResponseRequest.Matching.class, AcceptResponseRequest.Compliance.class})
                               AcceptResponseRequest.Response response,
                               @Schema(description = "Omit for ordinary drafts. SAVE_EDITABLE requires a response. "
                                       + "MARK_PENDING_CONFIRMATION optionally carries a response. CONFIRM_PROPOSAL "
                                       + "takes the stored proposal at the expected draft version and requires no response body field.")
                               Intent intent) {
    @Override public String toString() { return "SaveDraftRequest[redacted]"; }
}
