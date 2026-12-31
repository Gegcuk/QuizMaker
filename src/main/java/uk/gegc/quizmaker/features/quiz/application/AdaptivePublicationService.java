package uk.gegc.quizmaker.features.quiz.application;

import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveCoverage;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveStrategyConfig;

import java.time.Instant;
import java.util.UUID;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.INVALID_INPUT;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.require;

public interface AdaptivePublicationService {
    record Draft(UUID quizId, UUID revisionId, long publicationVersion, AdaptiveStrategyConfig configuration) {
        public Draft {
            require(quizId != null && revisionId != null && publicationVersion > 0 && configuration != null, INVALID_INPUT);
        }
        public String fingerprint() { return configuration.fingerprint(revisionId); }
        @Override public String toString() { return "AdaptiveDraft[redacted]"; }
    }

    record Preview(String fingerprint, Instant asOf, boolean stale, AdaptiveCoverage coverage) { }
    record Published(UUID configurationId, String fingerprint, boolean replayed) {
        @Override public String toString() { return "PublishedAdaptiveConfiguration[redacted]"; }
    }

    Preview preview(Draft draft, String previousFingerprint);
    Published publish(Draft draft, UUID commandId, String expectedFingerprint);
}
