package uk.gegc.quizmaker.features.assignment.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAdministration.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;

public interface AssignmentAdministrationRepository {
    Optional<Receipt> receipt(UUID assignment, UUID actor, UUID command);
    Optional<Grant> grant(UUID assignment, UUID grant);
    boolean hasGrant(UUID assignment, UUID user, PermissionName permission, Source source);
    List<Grant> grants(UUID assignment, UUID after, int limit);
    void grant(UUID assignment, Grant grant, UUID actor, long version);
    void revoke(UUID assignment, UUID grant, long version);
    void updateOwnerAndVersion(Head before, UUID owner, long version);
    void record(UUID assignment, UUID actor, UUID command, Receipt receipt, FormerOwnerAccess former, UUID audit, Instant now);
}
