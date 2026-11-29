package uk.gegc.quizmaker.features.question.application;

import java.util.List;
import java.util.UUID;
import uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.*;

/** Online author operations. Never confers participant access or translation eligibility for a quiz. */
public interface QuestionTranslationService {
    List<RequiredField> manifest(UUID questionId, UUID revisionId);
    List<Language> languages(UUID questionId, UUID revisionId);
    Version current(UUID questionId, UUID revisionId, String language);
    Version read(UUID questionId, UUID revisionId, String language, UUID translationVersionId);
    Version save(UUID questionId, UUID revisionId, String language, Save command);
}
