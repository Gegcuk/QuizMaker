package uk.gegc.quizmaker.features.assignment.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionService.Change;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionService.Target;

public interface AccommodationRetentionRepository {
    record Chain(UUID grantId, long version, UUID revisionId, UUID organizationId, UUID learnerId,
                 boolean supported, long links, String linkDigest) {
        @Override public String toString() { return "AccommodationChain[redacted]"; }
    }
    record Checkpoint(String binding, long position, boolean verified) {
        @Override public String toString() { return "AccommodationCheckpoint[redacted]"; }
    }

    List<Chain> chains(UUID assignment, UUID publication, UUID after, UUID exact, int limit);
    boolean absent(UUID assignment, UUID grant);
    void retire(UUID assignment, Target target);
    Optional<Change> receipt(UUID id);
    void record(Change change);
    Optional<Checkpoint> checkpoint(UUID restore, UUID assignment);
    void save(UUID restore, UUID assignment, Checkpoint checkpoint);
}
