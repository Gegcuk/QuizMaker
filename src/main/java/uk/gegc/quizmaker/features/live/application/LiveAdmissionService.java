package uk.gegc.quizmaker.features.live.application;

import java.time.Instant;
import java.util.UUID;

public interface LiveAdmissionService {
    IssuedGrant issue(UUID quizId, UUID sessionId, String participantUsername, Instant expiresAt);

    void revoke(UUID quizId, UUID sessionId, UUID grantId);

    Membership join(UUID sessionId, UUID commandId, String credential);

    /** Internal admission for a team lobby. Existing HTTP admission uses {@link #join}. */
    Membership joinTeam(UUID sessionId, UUID commandId, String credential);

    record IssuedGrant(UUID id, String credential, Instant expiresAt) {
        @Override
        public String toString() {
            return "IssuedGrant[id=" + id + ", expiresAt=" + expiresAt + "]";
        }
    }

    record Membership(UUID id, Instant admittedAt) { }
}
