package uk.gegc.quizmaker.features.assignment.application;

import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRestoreControl.Window;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionService.Scope;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;

/** Called in the transaction that authorizes access, before consulting grants or replaying an acknowledgement. */
public interface AccommodationRecoveryGuard {
    void requireAccess(Head head);
    void requireAccess(UUID assignmentId);
    void requireReady(Head head, Scope scope);
    Optional<Window> window(Head head, Scope scope);
}
