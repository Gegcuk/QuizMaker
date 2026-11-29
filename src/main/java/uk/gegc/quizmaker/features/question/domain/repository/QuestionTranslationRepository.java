package uk.gegc.quizmaker.features.question.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.Language;
import uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.Version;

public interface QuestionTranslationRepository {
    void lockStream(UUID questionRevisionId);
    Optional<Version> byCommand(UUID questionRevisionId, UUID commandId);
    Optional<Version> find(UUID questionRevisionId, String language, UUID translationVersionId);
    int currentVersion(UUID questionRevisionId, String language);
    List<Language> languages(UUID questionRevisionId);
    void insert(UUID questionRevisionId, UUID commandId, Version version);
}
