package uk.gegc.quizmaker.features.attempt.domain.repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface PracticeLanguageRepository {
    /** An absent key is never equivalent to an explicitly captured original question. */
    record Question(UUID revisionId, UUID translationVersionId) { }

    record Option(String language, boolean mixed, List<Question> questions) {
        public Option { questions = List.copyOf(questions); }
    }

    record Selection(String language, long version) { }

    record State(boolean switchingEnabled, Selection current, Map<String, Boolean> options) {
        public State { options = Map.copyOf(options); }
    }

    void capture(UUID attemptId, boolean switchingEnabled, List<Option> options, String initialLanguage);

    Optional<State> state(UUID attemptId);

    List<Question> questions(UUID attemptId, String language, Set<UUID> visibleRevisions);

    Optional<Selection> replay(UUID attemptId, UUID commandId);

    void select(UUID attemptId, String language, long version, UUID commandId);
}
