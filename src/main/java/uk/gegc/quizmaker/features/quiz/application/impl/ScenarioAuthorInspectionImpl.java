package uk.gegc.quizmaker.features.quiz.application.impl;

import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import uk.gegc.quizmaker.features.quiz.application.ScenarioAuthorInspection;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuestionSourceScopeRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizScenarioAuthoringRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.ScenarioExecutionSource;

@Service
@ConditionalOnProperty(name = "quizmaker.attempts.scenario-inspection-enabled", havingValue = "true")
class ScenarioAuthorInspectionImpl implements ScenarioAuthorInspection {
    private final QuizPublicationRepository publications;
    private final QuizScenarioAuthoringRepository scenarios;
    private final QuestionSourceScopeRepository questions;
    private final ScenarioExecutionSource revisions;

    ScenarioAuthorInspectionImpl(QuizPublicationRepository publications, QuizScenarioAuthoringRepository scenarios,
                                 QuestionSourceScopeRepository questions, ScenarioExecutionSource revisions) {
        this.publications = publications;
        this.scenarios = scenarios;
        this.questions = questions;
        this.revisions = revisions;
    }

    @Override public boolean allows(UUID actorId, UUID quiz, UUID revision) {
        var actor = publications.actorById(actorId).orElse(null);
        // The elevated authoring shortcut does not grant operator inspection rights.
        if (actor == null || !actor.id().equals(actorId) || !actor.permissions().contains("QUIZ_UPDATE")) return false;
        try {
            if (!publications.lockOwnedQuiz(quiz, actorId) || !scenarios.published(quiz, revision)) return false;
            QuizPublicationAccess.requireQuestionSources(questions, actor, revisions.sourceQuestionIds(quiz, revision));
            return true;
        } catch (PublicationException failure) {
            if (failure.reason() == PublicationException.Reason.UNAVAILABLE) return false;
            throw failure;
        }
    }
}
