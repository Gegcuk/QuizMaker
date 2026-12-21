package uk.gegc.quizmaker.features.assignment.application;

import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Context;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Decision;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubject;

import java.util.UUID;

/** Assignment-owned inputs and evidence for canonical authenticated start, in its transaction. */
public interface AssignmentStartContextService {
    Context lockAuthorizedPublication(Reference reference, AttemptSubject subject);
    Context lockPreviewPublication(Reference reference, AttemptSubject subject);

    void requireParticipantReadAccess(Context context);

    Decision evaluateFreshStart(Context context);

    void lockCapacityForStart(Context context);

    CapacityAdmission checkCapacity(Context context);

    void bindAttempt(Reference reference, Context context, UUID attemptId, CapacityAdmission admission);

    boolean replayCapacityWarning(Context context, UUID attemptId);

    enum CapacityAdmission { UNLIMITED, EXISTING, ADMITTED, OVER_CAPACITY, EXHAUSTED }
}
