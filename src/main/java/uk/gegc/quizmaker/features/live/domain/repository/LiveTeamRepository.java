package uk.gegc.quizmaker.features.live.domain.repository;

import uk.gegc.quizmaker.features.live.domain.model.LiveTeamRoster;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** The caller holds the Live session lock before reading or changing its roster. */
public interface LiveTeamRepository {
    LiveTeamRoster roster(UUID sessionId);

    boolean locked(UUID sessionId);

    List<UUID> activeMembers(UUID sessionId);

    Optional<SavedCommand> receipt(UUID sessionId, UUID commandId);

    void advance(UUID sessionId, long version, boolean locked);

    void assign(UUID sessionId, UUID memberId, int teamNumber);

    void replaceAssignments(UUID sessionId, Map<UUID, Integer> assignments);

    void saveReceipt(UUID sessionId, UUID commandId, SavedCommand receipt);

    enum Operation { ASSIGN, ALLOCATE, LOCK }

    record Intent(UUID actorId, Operation operation, long expectedVersion, UUID membershipId, Integer teamNumber) { }

    record SavedCommand(Intent intent, Map<UUID, Integer> allocation) { }
}
