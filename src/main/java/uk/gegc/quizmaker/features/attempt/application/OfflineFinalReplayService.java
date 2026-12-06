package uk.gegc.quizmaker.features.attempt.application;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.Execution;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

public interface OfflineFinalReplayService {
    /** The bounded reader is invoked only after the independent account quota admits the request. */
    record Request(UUID attemptId, UUID packageId, Supplier<Batch> readBatch) {
        @Override public String toString() { return "OfflineFinalReplayRequest[redacted]"; }
    }

    record Batch(int version, long bodyBytes, List<Command> commands) {
        @Override public String toString() { return "OfflineFinalReplayBatch[redacted]"; }
    }

    record Command(int version, long sequence, UUID commandId, long expectedStateVersion, Type type,
                   UUID formItemId, QuestionType questionType, JsonNode response, Boolean completionConfirmed) {
        @Override public String toString() { return "OfflineFinalCommand[redacted]"; }
    }

    record Receipt(long sequence, UUID commandId, Type type, UUID resultId, long stateVersion, boolean replayed) { }
    record Progress(long nextSequence, long stateVersion, Execution execution) { }
    record Result(List<Receipt> receipts, Progress cursor) {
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

    /** Owns one transaction per command. Call without an ambient transaction. */
    Result replay(Request request);
}
