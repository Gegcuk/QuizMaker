package uk.gegc.quizmaker.features.result.application.impl;

import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;

import java.util.List;
import java.util.stream.Collectors;

final class ScoredResultItems {
    private ScoredResultItems() { }

    static List<FixedForm.Item> from(FixedForm form, QuizRevision revision) {
        if (revision.scenarioGraph() == null) return form.items();
        var choices = revision.items().stream().filter(item -> item.question().routingChoice())
                .map(QuizRevision.Item::id).collect(Collectors.toSet());
        return form.items().stream().filter(item -> !choices.contains(item.sourceItemId())).toList();
    }
}
