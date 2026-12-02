package uk.gegc.quizmaker.features.documentProcess.application;

import java.util.List;
import java.util.UUID;

/** Document-owned port for current, owner-scoped selection in the caller's publication transaction. */
public interface DocumentTextSelection {
    /**
     * The actor ID comes from authenticated server-side authority. Returns only the requested
     * UTF-16 slices, in request order. The source version remains stable until transaction end.
     */
    List<String> select(UUID actorId, UUID documentId, long expectedVersion, List<Range> ranges);

    record Range(int start, int end) { }

    final class Failure extends RuntimeException {
        public enum Reason { SOURCE_UNAVAILABLE, STALE_SOURCE, INVALID_SELECTION, PERSISTENCE_UNAVAILABLE }

        private final Reason reason;

        public Failure(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Reason reason() {
            return reason;
        }
    }
}
