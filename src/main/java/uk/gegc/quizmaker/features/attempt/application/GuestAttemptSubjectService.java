package uk.gegc.quizmaker.features.attempt.application;

import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.GuestAttemptSubject;

import java.util.UUID;

public interface GuestAttemptSubjectService {
    /**
     * Bind the current guest inside the owning start transaction. The trusted caller
     * allocates the target attempt ID and establishes its exact publication and eligibility.
     * Results are provisional until that transaction commits and confer no attempt access.
     */
    GuestAttemptSubject bindOrReplay(UUID attemptId, Resource resource, GuestCredentialTransport transport);
}
