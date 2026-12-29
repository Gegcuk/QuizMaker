package uk.gegc.quizmaker.features.attempt.application;

import java.util.UUID;
import java.util.function.Function;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Scope;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleState;

/** Current self-attempt authority for authenticated participants and explicitly bound guests. */
public interface AttemptAccessService {
    enum Operation { VIEW, ANSWER, RESULT }

    enum GuestOperation {
        VIEW(Scope.EXECUTE), ANSWER(Scope.EXECUTE), RESULT(Scope.RESULT), REVIEW(Scope.REVIEW);

        private final Scope scope;
        GuestOperation(Scope scope) { this.scope = scope; }
        public Scope scope() { return scope; }
    }

    /**
     * Authorizes one online guest operation and runs its local work in the same writable
     * READ COMMITTED transaction. Invoke before locking the attempt lifecycle row. The caller
     * owns command/replay rules and must enforce current release and disclosure separately.
     * Any returned evidence is invocation-local and grants no offline or later access.
     */
    <T> T withGuestAccess(UUID attemptId, GuestOperation operation, GuestCredentialTransport transport,
                         Function<GuestAccess, T> work);

    record GuestAccess(GuestOperation operation, ParticipantSubjectResolver.Guest guest, UUID attemptId,
                       UUID quizId, UUID quizRevisionId, UUID formId, UUID policySnapshotId,
                       UUID contentOwnerId, LifecycleState lifecycle) {
        @Override public String toString() { return "GuestAttemptAccess[operation=" + operation + "]"; }
    }

    /**
     * Checks current identity, immutable target binding, resource authority and the exact operation.
     * Joins the caller transaction; its authorization locks last until that transaction finishes.
     * Consumers must check inside their own read/write transaction, after acquiring any command
     * serialization lock, and enforce lifecycle, delivery, version and release rules separately.
     * Outside a caller transaction this is only a current access check, not a reusable capability.
     */
    Access requireAccess(UUID attemptId, Operation operation);

    Access requireBranchAccess(UUID attemptId, Operation operation);
    Access requireSectionAccess(UUID attemptId, Operation operation);
    NavigationAccess requireNavigationAccess(UUID attemptId);

    /** Internal command authority for an explicitly bound ungraded activity. */
    Access requireUngradedAnswerAccess(UUID attemptId);

    Access requireUngradedViewAccess(UUID attemptId);

    record NavigationAccess(Access attempt, boolean sectioned) {}

    /** Internal references for this invocation and operation only. Never accept this value from a client. */
    record Access(UUID attemptId, Operation operation, UUID quizId, UUID quizRevisionId,
                  UUID formId, UUID policySnapshotId, long stateVersion,
                  UUID contentOwnerId, LifecycleState lifecycle, boolean canCreateAttempt) {
        @Override public String toString() { return "AttemptAccess[operation=" + operation + "]"; }
    }
}
