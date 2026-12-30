package uk.gegc.quizmaker.features.attempt.application;

import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.form.ParticipantForm;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection.CandidatePool;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection.Constraints;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection.SelectedItems;

import java.util.Optional;
import java.util.UUID;

/** Internal sectioned counterpart to FixedFormMaterializer. The caller supplies trusted owner scope. */
public interface StructuredFormMaterializer {
    /** The server supplies the complete candidate pool and its explicit exclusions for the same revision. */
    record Command(FixedForm form, UUID policyId, CandidatePool candidates, SelectedItems selection,
                   Constraints constraints, QuestionSelection.Evidence evidence) {
        public Command(FixedForm form, UUID policyId, CandidatePool candidates, SelectedItems selection,
                       Constraints constraints) {
            this(form, policyId, candidates, selection, constraints, null);
        }
    }

    record Materialized(StructuredFormLayout layout, ParticipantForm content) {}

    /**
     * Validate and capture the form in writable RC. Reuse the form ID, form items and captured policy
     * for replay. An outer RC caller must declare its complete #598 scope and owns commit.
     * This operation grants no attempt access and performs no delivery.
     */
    Materialized materialize(UUID ownerId, Command command);

    /** Read immutable references using the same trusted owner scope. Absence includes existing flat forms. */
    Optional<StructuredFormLayout> find(UUID ownerId, UUID formId);
}
