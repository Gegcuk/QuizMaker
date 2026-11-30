package uk.gegc.quizmaker.features.assignment.application;

import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Binding;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Verification;

import java.util.UUID;

/** Trusted server port for current participant access to one exact published assignment. */
public interface AssignmentParticipantAuthority {
    /**
     * Check scoped start permission, source/assignment access, visibility and current membership
     * independently of the captured roster. Verified facts must remain protected through the caller's
     * commit. Implementations join the caller transaction and perform no external I/O.
     */
    Access lockAccess(Binding binding, UUID quizRevisionId);

    record Access(Verification resourceAccess, Verification visibility, Verification organizationMembership) { }
}
