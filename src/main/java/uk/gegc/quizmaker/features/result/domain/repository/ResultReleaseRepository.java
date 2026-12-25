package uk.gegc.quizmaker.features.result.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.result.domain.model.ResultRelease;
import uk.gegc.quizmaker.features.result.domain.model.disclosure.ResultDisclosure.Binding;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration;

/** Requires the caller transaction; reads use current committed, locked evidence. */
public interface ResultReleaseRepository {
    /** Serializes first release with grading and other release commands under the intent/lifecycle locks. */
    Source lockSource(UUID submissionId);
    /** Read the exact immutable release reference of a classified formal start, if any. */
    Optional<FormalConfiguration> formalConfiguration(Source source);
    Optional<UUID> submission(UUID attemptId);
    /** Retained assignment-start evidence is independent of readiness and release rows. */
    boolean assignmentBound(UUID attemptId);
    Optional<ResultRelease> find(UUID resultId);
    Map<UUID, ResultRelease> findAll(List<UUID> resultIds);
    /** Captured scheduled work excludes the immediate release adapter. */
    boolean scheduled(UUID resultId);
    /** Bounded immutable captured rule; absence means no scheduled binding, never a mutable head. */
    Optional<ReleaseConfiguration> scheduledRule(UUID resultId);
    Map<UUID, ReleaseConfiguration> scheduledRules(List<UUID> resultIds);
    Optional<ReleaseConfiguration> manualRule(UUID resultId);
    Map<UUID, ReleaseConfiguration> manualRules(List<UUID> resultIds);
    void insert(ResultRelease release);

    record FormalConfiguration(UUID id, long version, Instant closesAt, Instant releaseFloor) { }

    record Source(UUID submissionId, UUID resultId, Binding binding, UUID quizId, UUID ownerId,
                  UUID subjectId, Instant createdAt) {
        @Override public String toString() { return "FinalizedReleaseSource"; }
    }
}
