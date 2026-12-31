package uk.gegc.quizmaker.features.quiz.domain.repository;

import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveStrategyConfig;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.INVALID_RETAINED_REVISION;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.require;

/** Insert-only storage under the quiz publication lock. */
public interface AdaptiveConfigurationRepository {
    record Saved(UUID id, UUID quizId, UUID revisionId, String fingerprint, AdaptiveStrategyConfig configuration) {
        public Saved {
            require(id != null && quizId != null && revisionId != null && configuration != null
                    && configuration.fingerprint(revisionId).equals(fingerprint), INVALID_RETAINED_REVISION);
        }
        @Override public String toString() { return "SavedAdaptiveConfiguration[redacted]"; }
    }
    record Receipt(Saved saved, long publicationVersion) { }

    Optional<Saved> find(UUID quizId, UUID revisionId, String fingerprint);
    Optional<Saved> read(UUID quizId, UUID id);
    Optional<Receipt> receipt(UUID quizId, UUID actor, UUID command);
    void insert(Saved saved, UUID actor, Instant at);
    void record(Receipt receipt, UUID actor, UUID command);
}
