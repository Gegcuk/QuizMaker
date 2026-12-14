package uk.gegc.quizmaker.features.user.application;

import java.util.UUID;

/** Admission and new transcription commands only. The caller must also enforce resource ownership and scope. */
public interface TranscriptionAccess {
    /**
     * Resolve the current active account and hold its effective grant through the caller's transaction.
     * No user, role or permission identifier is accepted from the request.
     */
    UUID requireCreator();
}
