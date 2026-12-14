package uk.gegc.quizmaker.features.user.application;

import java.util.UUID;

/** Admission and new transcription commands only. The caller must also enforce resource ownership and scope. */
public interface TranscriptionAccess {
    /**
     * Call inside the transaction performing the protected write. Flushes pending JPA changes
     * before locking the active account, membership and matching permission until completion.
     * A name-only permission check cannot validate the grant's resource and action or hold these locks.
     * Use the returned account ID to check ownership and scope independently of request data.
     */
    UUID requireCreator();
}
