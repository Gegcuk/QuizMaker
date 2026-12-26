package uk.gegc.quizmaker.features.attempt.application;

import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.State;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleRead;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleReference;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleState;

import java.time.Instant;
import java.util.UUID;

/**
 * Dark target persistence for trusted server callers. An attempt ID grants no access: consuming
 * commands must resolve engine binding, authorization and all #527 guards before writing.
 * No command is executed and no response, grade, result or receipt is persisted here.
 */
public interface AttemptLifecycleService {
    /** Creates only CREATED/NOT_STARTED at row version zero; duplicate IDs conflict. */
    LifecycleState initialize(UUID attemptId);

    /** Canonical timed start using the server timestamp already captured for its policy window. */
    LifecycleState initializeAt(UUID attemptId, Instant startedAt);

    /** Creates an ungraded state inside the caller's transaction that also binds its activity policy. */
    LifecycleState initializeUngraded(UUID attemptId);

    /** True only for a canonical start performed in the live caller transaction. */
    boolean startedInCurrentTransaction(UUID attemptId);

    /** Ordinary snapshot read; missing target state is an error, never implicit legacy. */
    LifecycleRead read(LifecycleReference reference);

    /** Requires an existing caller transaction; its root lock lasts until that transaction ends. */
    LifecycleState lock(UUID attemptId);

    /**
     * Joins the caller transaction and atomically increments its expected storage version.
     * Successful return does not commit an outer transaction. Persistence failure can mean an
     * unknown commit outcome: reconcile by a fresh read; #599 owns command replay identity.
     */
    LifecycleState save(UUID attemptId, long expectedVersion, State next);

    /** Moves a newly initialized attempt to IN_PROGRESS at the same captured start instant. */
    LifecycleState startAt(UUID attemptId, State next, Instant startedAt);

    /** Joins the terminal transaction whose caller uses the same instant to finalize responses. */
    LifecycleState submitAt(UUID attemptId, long expectedVersion, State next, Instant submittedAt);

    /** Joins an existing system-expiry transaction; deadline must come from verified timing. */
    LifecycleState expire(UUID attemptId, long expectedVersion, State next, java.time.Instant deadline);
}
