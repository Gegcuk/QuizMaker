package uk.gegc.quizmaker.features.live.application;

import uk.gegc.quizmaker.features.live.domain.model.LiveTeamRoster;

import java.util.Map;
import java.util.UUID;

/** Host-only team preparation. Participant and opponent views have a separate release boundary. */
public interface LiveTeamService {
    String INTERNAL_ENABLED = "quizmaker.live.teams.internal-enabled";

    View read(UUID quizId, UUID sessionId);

    Receipt assign(Command command, UUID membershipId, int teamNumber);

    Receipt allocateRandomly(Command command);

    Receipt lock(Command command);

    record Command(UUID quizId, UUID sessionId, UUID commandId, long expectedVersion) { }

    record View(int teamCount, LiveTeamRoster roster) { }

    /** Only an allocation returns the original full distribution. Other commands acknowledge the saved version. */
    record Receipt(long version, boolean locked, Map<UUID, Integer> allocation) {
        public Receipt {
            allocation = Map.copyOf(allocation);
        }
    }
}
