package uk.gegc.quizmaker.features.live.application;

import uk.gegc.quizmaker.features.live.domain.model.LiveRoundScore;

import java.util.Optional;
import java.util.UUID;

/** Internal Live processing boundary. Callers must supply a server-owned accepted response identity. */
public interface LiveRoundScoringService {
    /** Stores the first provisional score, or returns the saved evidence on replay. */
    Optional<LiveRoundScore> score(UUID acceptedResponseId);
}
