package uk.gegc.quizmaker.features.result.application;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.result.domain.model.ResultSelection.*;

/** Internal, server-owned projection. Callers resolve identity and authorize disclosure separately. */
public interface ResultSelectionService {
    record FormalScore(UUID resultId, boolean officiallyReleased) { }

    /** Import a real committed first release by its result id. Replays return the original scope. */
    Location projectReleased(UUID resultId);

    /** Import a captured opt-in score for the authenticated participant's examination flow. */
    Location projectEarlyScore(UUID resultId);

    /** Prepare the authorized formal participant's missing projections using bounded metadata batches. */
    Map<UUID, Location> projectFormalScores(List<FormalScore> scores);

    /** Accept a complete, already-authorized and released correction or a confirmed invalidation. */
    Version projectVersion(Version version);

    /** Record proof supplied by the start owner before a grade exists. Joins a supported caller transaction. */
    RiskConsent recordRiskConsent(RiskConsent consent);

    /** Record authorized cancellation without an assessment result. The id belongs to the source fact. */
    void cancelRiskWithoutResult(UUID attemptId, UUID cancellationId);
    void cancelBoundRiskIfPresent(UUID attemptId, UUID cancellationId);

    /** Look up only the exact comparable scope captured by a projected result. */
    Optional<View> read(Location location);

    /** Rebuild current versions for the exact scope from its retained immutable facts. */
    View rebuild(Location location);
}
