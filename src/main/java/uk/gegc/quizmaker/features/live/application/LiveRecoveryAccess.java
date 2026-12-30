package uk.gegc.quizmaker.features.live.application;

import java.util.UUID;

/** Gate the existing session, dispatch and scoring reads inside their owning transactions. */
public interface LiveRecoveryAccess {
    boolean available(UUID sessionId);
}
