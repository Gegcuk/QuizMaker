package uk.gegc.quizmaker.features.attempt.domain.repository;

import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.FormOptionOrder;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveHistory;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveHistory.*;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;

import java.util.List;
import java.util.UUID;

public interface AdaptiveDecisionRepository {
    /** Acquire after subject, lifecycle and current authority, before reading the prefix. */
    AdaptiveHistory lock(Scope scope);
    List<Answer> answers(Scope scope);
    void append(FixedForm prefix, FormOptionOrder order, FixedForm.Item item, FormOptionOrder.Item options);
    void record(Scope scope, AdaptiveHistory before, Step step);

    record Answer(ResponseRef reference, UUID item, UUID question, ContractVersion contract, String normalized) {
        @Override public String toString() { return "AdaptiveAnswer[redacted]"; }
    }
}
