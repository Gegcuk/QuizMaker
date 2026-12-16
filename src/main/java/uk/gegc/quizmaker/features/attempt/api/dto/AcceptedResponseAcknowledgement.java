package uk.gegc.quizmaker.features.attempt.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ItemFeedback;
import uk.gegc.quizmaker.features.attempt.application.ResponseAcceptanceService;

@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
@Schema(name = "AcceptedResponseAcknowledgement", description = "Original acceptance and version, with optional server-authorized practice feedback.")
public record AcceptedResponseAcknowledgement(UUID attemptId, UUID acceptedResponseId, long stateVersion, boolean replayed, ItemFeedback feedback) {
    @Override public String toString() { return "AcceptedResponseAcknowledgement"; }
    public static AcceptedResponseAcknowledgement from(ResponseAcceptanceService.Result value) {
        return new AcceptedResponseAcknowledgement(value.attemptId(), value.acceptedResponseId(), value.stateVersion(), value.replayed(), value.feedback());
    }
}
