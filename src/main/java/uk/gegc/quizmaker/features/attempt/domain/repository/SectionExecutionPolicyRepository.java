package uk.gegc.quizmaker.features.attempt.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Transaction-scoped persistence for the internal policy publication service. */
public interface SectionExecutionPolicyRepository {
    Optional<RevisionLayout> revision(UUID quizId, UUID revisionId, UUID revisionOwnerId);

    List<UUID> orderedSectionIds(UUID revisionId);

    Optional<Receipt> receipt(UUID revisionId, UUID actorId, UUID commandId);

    Optional<Stored> find(UUID revisionId, UUID policyId);

    Optional<Stored> findByHash(UUID revisionId, String hash);

    void insert(UUID revisionId, Stored policy);

    void record(UUID revisionId, UUID actorId, UUID commandId, Receipt receipt, Instant recordedAt);

    record RevisionLayout(int format, int sectionCount) {}

    record Receipt(String requestHash, UUID policyId) {}

    record Stored(UUID id, int version, String canonical, String hash, Instant publishedAt) {
        @Override public String toString() { return "StoredSectionExecutionPolicy[version=" + version + "]"; }
    }
}
