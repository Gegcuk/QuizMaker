package uk.gegc.quizmaker.features.quiz.application;

import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import java.util.Optional;
import java.util.UUID;

/** Quiz-owned current access and immutable source for the dark owner/full-editor practice start. */
public interface QuizPracticeSourceService {
    record Access(UUID quizId, UUID ownerId, boolean owner, Boolean timerEnabled,
                  UUID currentRevisionId, long publicationVersion) { }

    record ParticipantAccess(UUID ownerId, boolean canCreateAttempt) {
        @Override public String toString() { return "ParticipantAccess[redacted]"; }
    }

    /** Requires a caller transaction and a server-authenticated actor ID. Locks access through commit. */
    Access lockAccess(UUID trustedActorId, UUID quizId);

    /** Same source lock and current full-content access, with ATTEMPT_CREATE checked through commit. */
    Access lockPublicPracticeAccess(UUID trustedActorId, UUID quizId);

    /**
     * Current owner/full-editor authority plus ATTEMPT_READ or ATTEMPT_CREATE, in the caller transaction.
     * Returns the content owner and current command permission from the same locked grants. Does not require the attempt's revision to remain the publication head.
     * This is resource authority only; the caller must independently verify the attempt's own subject.
     */
    ParticipantAccess lockParticipantAccess(UUID trustedActorId, UUID quizId, PermissionName operationPermission);

    /** Expected denial returns empty so a composing caller may safely continue its transaction. */
    Optional<ParticipantAccess> findParticipantAccess(UUID trustedActorId, UUID quizId, PermissionName operationPermission);

    /** Same transaction as lockAccess; this internal value must never be accepted from transport. */
    QuizRevision readRevision(Access access, UUID revisionId);

    /** Exact author-published structure in the already locked quiz scope. */
    QuizRevision readPublishedStructure(Access access, UUID revisionId);

    /** Current source identity for an already authorized assignment's exact published revision. */
    record PublishedRevision(UUID quizId, UUID ownerId, UUID revisionId, String title) {
        @Override public String toString() { return "PublishedRevision[redacted]"; }
    }

    PublishedRevision lockPublishedRevision(UUID revisionId);
    PublishedRevision lockPublishedScenario(UUID revisionId);

    QuizRevision readRevision(PublishedRevision source);
}
