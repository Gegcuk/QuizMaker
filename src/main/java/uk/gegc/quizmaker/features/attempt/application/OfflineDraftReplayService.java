package uk.gegc.quizmaker.features.attempt.application;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineReplayContract.Cursor;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraft.Status;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

public interface OfflineDraftReplayService {
    record Draft(int version, long sequence, UUID commandId, Type type, UUID formItemId,
                 long expectedStateVersion, long expectedDraftVersion, QuestionType questionType, JsonNode response) {
        @Override public String toString() { return "OfflineDraft[redacted]"; }
    }

    /** The bounded transport reader runs after account admission and before command processing. */
    record Request(UUID attemptId, UUID packageId, Supplier<Batch> readBatch) {
        @Override public String toString() { return "OfflineDraftRequest[redacted]"; }
    }

    record Batch(int version, long bodyBytes, List<Draft> commands) {
        @Override public String toString() { return "OfflineDraftBatch[redacted]"; }
    }

    record Receipt(long sequence, UUID commandId, UUID formItemId, long stateVersion,
                   long draftVersion, Status status, boolean replayed) { }

    record Result(List<Receipt> receipts, Cursor cursor) {
        public Result { receipts = List.copyOf(receipts); }
    }

    enum Reason { MALFORMED, INVALID, LIMIT, UNAUTHENTICATED, UNAVAILABLE, EXPIRED, CONFLICT, SEQUENCE_GAP, STALE, FAILED }

    final class Failure extends RuntimeException {
        private final Reason reason;
        private final Result progress;

        public Failure(Reason reason) { this(reason, null); }

        public Failure(Reason reason, Result progress) {
            super(reason.name(), null, false, false);
            this.reason = reason;
            this.progress = progress;
        }

        public Reason reason() { return reason; }
        public Result progress() { return progress; }
    }

    /** Owns one transaction per command. Call from the request boundary without an ambient transaction. */
    Result replay(Request request);
}
