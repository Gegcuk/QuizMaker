package uk.gegc.quizmaker.features.quiz.domain.repository;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraph;

/** Already-authorized revision metadata. Only the current and next occurrence need question content. */
public interface ScenarioExecutionSource {
    record Source(ScenarioGraph graph, Map<UUID, UUID> questions, Map<UUID, Integer> optionCounts) {
        public Source {
            questions = Map.copyOf(questions);
            optionCounts = Map.copyOf(optionCounts);
        }
        @Override public String toString() { return "ScenarioExecutionSource"; }
    }

    Source readGraph(UUID owner, UUID quiz, UUID revision);
    List<UUID> sourceQuestionIds(UUID quiz, UUID revision);
    QuestionRevision readQuestion(UUID owner, UUID revision, UUID sourceItem);
    Map<UUID, QuestionRevision> readQuestions(UUID owner, UUID revision, Set<UUID> sourceItems);
}
