package uk.gegc.quizmaker.features.attempt.domain.repository;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface AdaptiveFormRepository {
    void create(UUID formId, UUID revisionId, UUID configurationId, Set<UUID> excludedAtStart);
    Optional<UUID> configuration(UUID quizId, UUID formId, UUID revisionId);
}
