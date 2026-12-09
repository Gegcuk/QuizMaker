package uk.gegc.quizmaker.features.live.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.live.domain.model.LiveMembershipEnd;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundEligibility;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.Mode;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.State;

public interface LiveAdmissionRepository {
    Optional<Lobby> lockLobby(UUID sessionId, LobbyLock lock);

    boolean insertGrantIfUnexpired(UUID id, UUID sessionId, UUID participantId, byte[] digest, Instant expiresAt);

    boolean revokeGrant(UUID sessionId, UUID grantId);

    Optional<Grant> grant(UUID sessionId, UUID participantId, byte[] digest);

    Optional<Receipt> receipt(UUID sessionId, UUID participantId);

    Optional<Receipt> lockReceipt(UUID sessionId, UUID participantId);

    Optional<Receipt> receiptByMembership(UUID sessionId, UUID membershipId);

    boolean endMembership(UUID sessionId, UUID membershipId, Termination termination, long roundVersion);

    int occupiedSeats(UUID sessionId);

    void insertMembership(UUID sessionId, UUID participantId, Receipt receipt);

    enum LobbyLock { SHARED, EXCLUSIVE }

    record Lobby(State state, int capacity, Instant createdAt, Optional<Mode> mode, int configVersion, Integer teamCount) { }

    record Grant(UUID id, Instant expiresAt, Instant revokedAt, Instant checkedAt) { }

    record Receipt(UUID id, UUID grantId, UUID commandId, LiveRoundEligibility eligibility, int version, Termination termination) {
        public static final int ADMITTED_VERSION = 0;
        public static final int ENDED_VERSION = 1;

        public Instant admittedAt() {
            return eligibility.admittedAt();
        }
    }

    record Termination(UUID commandId, UUID actorId, LiveMembershipEnd reason, Instant endedAt) { }
}
