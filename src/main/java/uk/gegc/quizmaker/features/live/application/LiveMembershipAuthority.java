package uk.gegc.quizmaker.features.live.application;

import uk.gegc.quizmaker.features.live.domain.model.LiveSession.State;

import java.time.Instant;
import java.util.UUID;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.Mode;

/** App-level participant authority. Locks last until the caller's transaction completes. */
public interface LiveMembershipAuthority {
    ActiveMember lockForResponse(UUID sessionId, String credential);

    SnapshotMember lockForSnapshot(UUID sessionId, String credential);

    RosterMember lockForRoster(UUID sessionId, String credential);

    record ActiveMember(UUID id, Instant admittedAt) { }

    record SnapshotMember(UUID id, State sessionState, Instant admittedAt) { }

    record RosterMember(UUID id, State state, Mode mode, int capacity, Integer teamCount) { }
}
