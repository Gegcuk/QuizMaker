package uk.gegc.quizmaker.features.live.application;

import uk.gegc.quizmaker.features.live.domain.model.LiveSession.State;

import java.time.Instant;
import java.util.UUID;

/** App-level participant authority. Locks last until the caller's transaction completes. */
public interface LiveMembershipAuthority {
    ActiveMember lockForResponse(UUID sessionId, String credential);

    SnapshotMember lockForSnapshot(UUID sessionId, String credential);

    record ActiveMember(UUID id, Instant admittedAt) { }

    record SnapshotMember(UUID id, State sessionState, Instant admittedAt) { }
}
