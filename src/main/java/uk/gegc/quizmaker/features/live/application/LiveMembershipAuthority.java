package uk.gegc.quizmaker.features.live.application;

import java.time.Instant;
import java.util.UUID;

/** App-level participant authority. Locks last until the caller's response transaction completes. */
public interface LiveMembershipAuthority {
    ActiveMember lockForResponse(UUID sessionId, String credential);

    record ActiveMember(UUID id, Instant admittedAt) { }
}
