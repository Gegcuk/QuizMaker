package uk.gegc.quizmaker.features.user.application;

import java.util.UUID;

/** The caller must also enforce resource ownership and scope. */
public interface TranscriptionAccess {
    /**
     * Call inside the transaction performing the protected write. Flushes pending JPA changes
     * before locking the active account, membership and matching permission until completion.
     * A name-only permission check cannot validate the grant's resource and action or hold these locks.
     * Use the returned account ID to check ownership and scope independently of request data.
     */
    UUID requireCreator();

    /** Worker only. Check the active owner of a persisted recording, never an ID supplied by a client. */
    void requireWorkerGrant(UUID storedOwner);

    /** Check current transcription access and independent quiz eligibility in the caller's transaction. */
    Reader requireReader();

    record Reader(UUID userId, boolean quizCreator) {
        @Override public String toString() { return "TranscriptionReader[redacted]"; }
    }
}
