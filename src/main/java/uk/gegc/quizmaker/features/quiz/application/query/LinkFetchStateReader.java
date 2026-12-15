package uk.gegc.quizmaker.features.quiz.application.query;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The link workflow must check current permission, visibility and membership for the
 * authenticated actor on every read. Return one committed snapshot, empty for an absent or
 * inaccessible fetch, and fail the read for unavailable evidence. Never fetch a URL on poll.
 */
@FunctionalInterface
public interface LinkFetchStateReader {
    Optional<Snapshot> read(UUID actorId, UUID fetchId);

    /** A null organization is personal scope within a known installation. */
    record Scope(UUID installationId, UUID organizationId) {
        public Scope { Objects.requireNonNull(installationId); }
        @Override public String toString() { return "FetchScope[redacted]"; }
    }

    record Snapshot(int schemaVersion, UUID ownerId, Scope sourceScope, Scope currentScope,
                    UUID sourceRevisionId, UUID stageRevisionId, UUID fetchId,
                    long stageVersion, SourceProgress.FetchState state) {
        @Override public String toString() { return "FetchSnapshot[redacted]"; }
    }
}
