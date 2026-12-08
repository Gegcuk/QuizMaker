package uk.gegc.quizmaker.features.live.application;

import java.time.Instant;
import java.util.UUID;
import uk.gegc.quizmaker.features.live.domain.model.LiveMembershipEnd;

public interface LiveMembershipService {
    String HTTP_ENABLED = "quizmaker.live.membership.enabled";

    ActiveMembership reconnect(UUID sessionId, String credential);

    EndedMembership leave(UUID sessionId, Command command, String credential);

    EndedMembership remove(UUID quizId, UUID sessionId, UUID membershipId, Command command);

    ActiveMembership reconnectTeam(UUID sessionId, String credential);

    EndedMembership leaveTeam(UUID sessionId, Command command, String credential);

    EndedMembership removeFromTeam(UUID quizId, UUID sessionId, UUID membershipId, Command command);

    record Command(UUID commandId, int expectedVersion) { }

    record ActiveMembership(UUID membershipId, Instant admittedAt, int version) { }

    record EndedMembership(UUID membershipId, int version, LiveMembershipEnd state, Instant endedAt) { }
}
