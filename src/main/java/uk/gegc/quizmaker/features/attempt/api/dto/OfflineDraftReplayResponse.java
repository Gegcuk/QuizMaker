package uk.gegc.quizmaker.features.attempt.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.OfflineDraftReplayService;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraft.Status;

@Schema(name = "OfflineDraftReplayResponse")
public record OfflineDraftReplayResponse(List<Receipt> receipts, Cursor cursor) {
    @Override public String toString() { return "OfflineDraftReplayResponse[receiptCount=" + receipts.size() + "]"; }

    @Schema(name = "OfflineDraftReceipt")
    public record Receipt(long sequence, UUID commandId, UUID formItemId, long stateVersion,
                          long draftVersion, Status status, boolean replayed) { }

    @Schema(name = "OfflineDraftReplayCursor")
    public record Cursor(long nextSequence, long stateVersion) { }

    @Schema(name = "OfflineDraftReplayProblem", description = "RFC 7807 error with optional authorized progress on a stopped queue.")
    public record Problem(URI type, String title, int status, String detail, URI instance, String code,
                          OfflineDraftReplayResponse progress) { }

    public static OfflineDraftReplayResponse from(OfflineDraftReplayService.Result result) {
        var receipts = result.receipts().stream().map(receipt -> new Receipt(receipt.sequence(), receipt.commandId(),
                receipt.formItemId(), receipt.stateVersion(), receipt.draftVersion(), receipt.status(), receipt.replayed())).toList();
        return new OfflineDraftReplayResponse(receipts, new Cursor(result.cursor().nextSequence(), result.cursor().stateVersion()));
    }
}
