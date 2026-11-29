package uk.gegc.quizmaker.features.question.application;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.Key;
import uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.Status;
import uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.Version;

/** Internal catalog. The caller must first authorize its exact immutable publication or attempt. */
public interface PublishedTranslationReader {
    record Head(UUID questionRevisionId, String language, UUID versionId, Status status, List<Key> missingFields) {
        public Head { missingFields = List.copyOf(missingFields); }
    }

    record Captured(UUID questionRevisionId, Version version) {
        @Override public String toString() { return "CapturedTranslation[redacted]"; }
    }

    List<Head> latest(Set<UUID> questionRevisionIds, Set<String> languages);

    List<Captured> captured(Set<UUID> versionIds);
}
