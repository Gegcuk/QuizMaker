package uk.gegc.quizmaker.features.assignment.application.impl;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Identifies formal starts created by the current transaction, including a participating caller. */
final class UncommittedAssignmentStarts implements TransactionSynchronization {
    private static final Object RESOURCE = UncommittedAssignmentStarts.class;
    private final Set<UUID> attempts = new HashSet<>();

    private UncommittedAssignmentStarts() { }

    static void record(UUID attempt) {
        var starts = current();
        if (starts == null) {
            starts = new UncommittedAssignmentStarts();
            TransactionSynchronizationManager.registerSynchronization(starts);
            TransactionSynchronizationManager.bindResource(RESOURCE, starts);
        }
        starts.attempts.add(attempt);
    }

    static boolean contains(UUID attempt) {
        var starts = current();
        return starts != null && starts.attempts.contains(attempt);
    }

    private static UncommittedAssignmentStarts current() {
        // Receipt handling can wrap synchronization callbacks. Look up the resource itself.
        return (UncommittedAssignmentStarts) TransactionSynchronizationManager.getResource(RESOURCE);
    }

    @Override public void suspend() { unbind(); }

    @Override public void resume() {
        TransactionSynchronizationManager.bindResource(RESOURCE, this);
    }

    @Override public void afterCompletion(int status) { unbind(); }

    private void unbind() {
        if (current() == this) TransactionSynchronizationManager.unbindResource(RESOURCE);
    }
}
