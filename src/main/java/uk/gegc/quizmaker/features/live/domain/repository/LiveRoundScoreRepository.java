package uk.gegc.quizmaker.features.live.domain.repository;

import uk.gegc.quizmaker.features.live.domain.model.LiveRoundScore;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface LiveRoundScoreRepository {
    boolean lockAcceptedResponse(UUID responseId);

    Optional<LiveRoundScore> find(UUID responseId);

    Optional<AcceptedEvidence> acceptedEvidence(UUID responseId);

    void append(LiveRoundScore score);

    record AcceptedEvidence(UUID revisionId, UUID itemId, UUID questionRevisionId, String bindingHash,
                            int configurationVersion, int roundSeconds, Instant openedAt, Instant deadline,
                            Instant receivedAt, String normalizedResponse) { }
}
