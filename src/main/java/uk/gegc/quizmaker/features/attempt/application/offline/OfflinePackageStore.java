package uk.gegc.quizmaker.features.attempt.application.offline;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Header;

/** Uses the caller's transaction. Participant operations serialize on the canonical attempt root. */
public interface OfflinePackageStore {
    record Stored(Header header, UUID commandId, boolean revoked) {
        @Override public String toString() { return "OfflinePackageStored[redacted]"; }
    }

    boolean ownsPracticeStart(UUID attemptId, UUID subjectId, UUID revisionId);

    boolean used(UUID attemptId);
    Optional<Stored> lockPackage(UUID attemptId);
    /** Returns no payload for an absent package and rejects an oversized payload before transferring its bytes. */
    Optional<byte[]> readPayload(UUID attemptId, long maxBytes);
    void insert(Stored row, byte[] bytes);
    void revoke(UUID attemptId, Instant revokedAt);

    /** Bounded maintenance operations. The eligibility check independently enforces expiry at read time. */
    int clearExpiredPayloads(Instant now, int limit);
    int removeExpiredMetadata(Instant now, int limit);
}
