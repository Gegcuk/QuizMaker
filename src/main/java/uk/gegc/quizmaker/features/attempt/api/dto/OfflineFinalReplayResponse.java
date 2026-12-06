package uk.gegc.quizmaker.features.attempt.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.DiscriminatorMapping;
import io.swagger.v3.oas.annotations.media.Schema;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.OfflineFinalReplayService;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.Execution;

@Schema(name = "OfflineFinalReplayResponse")
public record OfflineFinalReplayResponse(List<Receipt> receipts, Cursor cursor) {
    @Override public String toString() { return "OfflineFinalReplayResponse[receiptCount=" + receipts.size() + "]"; }

    @Schema(name = "OfflineFinalReceipt", oneOf = {AnswerReceipt.class, SubmitReceipt.class}, discriminatorProperty = "type",
            discriminatorMapping = {@DiscriminatorMapping(value = "SUBMIT_ANSWER", schema = AnswerReceipt.class),
                    @DiscriminatorMapping(value = "SUBMIT_ATTEMPT", schema = SubmitReceipt.class)})
    public sealed interface Receipt permits AnswerReceipt, SubmitReceipt { }

    public record AnswerReceipt(long sequence, UUID commandId, UUID acceptedResponseId, long stateVersion, boolean replayed)
            implements Receipt {
        @JsonProperty("type") @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = "SUBMIT_ANSWER")
        public String type() { return "SUBMIT_ANSWER"; }
    }

    public record SubmitReceipt(long sequence, UUID commandId, UUID submissionId, long stateVersion, boolean replayed)
            implements Receipt {
        @JsonProperty("type") @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = "SUBMIT_ATTEMPT")
        public String type() { return "SUBMIT_ATTEMPT"; }
    }

    @Schema(name = "OfflineFinalReplayCursor", description = "Authoritative progress as observed by the last checked command.")
    public record Cursor(long nextSequence, long stateVersion, Execution execution) { }

    @Schema(name = "OfflineFinalReplayProblem", description = "RFC 7807 error with optional authorized progress on a stopped queue.")
    public record Problem(URI type, String title, int status, String detail, URI instance, String code,
                          OfflineFinalReplayResponse progress) { }

    public static OfflineFinalReplayResponse from(OfflineFinalReplayService.Result result) {
        var cursor = result.cursor();
        return new OfflineFinalReplayResponse(result.receipts().stream().map(OfflineFinalReplayResponse::receipt).toList(),
                new Cursor(cursor.nextSequence(), cursor.stateVersion(), cursor.execution()));
    }

    private static Receipt receipt(OfflineFinalReplayService.Receipt value) {
        if (value.type() == Type.SUBMIT_ANSWER) {
            return new AnswerReceipt(value.sequence(), value.commandId(), value.resultId(), value.stateVersion(), value.replayed());
        }
        return new SubmitReceipt(value.sequence(), value.commandId(), value.resultId(), value.stateVersion(), value.replayed());
    }
}
