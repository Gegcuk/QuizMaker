package uk.gegc.quizmaker.features.live.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.State;

public interface LiveAdmissionRepository {
    Optional<Lobby> lockLobby(UUID sessionId);

    boolean insertGrantIfUnexpired(UUID id, UUID sessionId, UUID participantId, byte[] digest, Instant expiresAt);

    boolean revokeGrant(UUID sessionId, UUID grantId);

    Optional<Grant> grant(UUID sessionId, UUID participantId, byte[] digest);

    Optional<Receipt> receipt(UUID sessionId, UUID participantId);

    int occupiedSeats(UUID sessionId);

    void insertMembership(UUID sessionId, UUID participantId, Receipt receipt);

    record Lobby(State state, int capacity, Instant createdAt) { }

    record Grant(UUID id, Instant expiresAt, Instant revokedAt, Instant checkedAt) { }

    record Receipt(UUID id, UUID grantId, UUID commandId, Instant admittedAt) { }
}
