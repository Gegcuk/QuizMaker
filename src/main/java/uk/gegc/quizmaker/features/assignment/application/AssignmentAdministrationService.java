package uk.gegc.quizmaker.features.assignment.application;

import java.util.Set;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAdministration.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;

/** Internal assignment management. Commands resolve their actor from authentication. */
public interface AssignmentAdministrationService {
    Acknowledgement delegate(Command command, UUID recipient, PermissionName permission);
    Acknowledgement revoke(Command command, UUID grantId);
    Acknowledgement transfer(Command command, UUID recipient, Set<PermissionName> retainForFormerOwner);
    AccessPage access(UUID assignmentId, Cursor cursor, int limit);

    /** Internal publication integration. The caller owns the transaction and holds the head lock. */
    boolean allowsManaging(Head assignment, UUID authenticatedActor, PermissionName permission);
}
