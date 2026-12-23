package uk.gegc.quizmaker.features.attempt.application.impl;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Canonical start evidence scoped to the actual transaction, including a participating caller. */
final class UncommittedAttemptStarts implements TransactionSynchronization {
    private static final Object RESOURCE = UncommittedAttemptStarts.class;
    private final Set<UUID> attempts = new HashSet<>();
    private final Map<Object, Set<UUID>> savepoints = new IdentityHashMap<>();

    static void record(UUID attemptId) {
        var evidence = current();
        if (evidence == null) {
            evidence = new UncommittedAttemptStarts();
            TransactionSynchronizationManager.registerSynchronization(evidence);
            TransactionSynchronizationManager.bindResource(RESOURCE, evidence);
        }
        evidence.attempts.add(attemptId);
    }

    static boolean contains(UUID attemptId) {
        var evidence = current();
        return evidence != null && evidence.attempts.contains(attemptId);
    }

    private static UncommittedAttemptStarts current() {
        return (UncommittedAttemptStarts) TransactionSynchronizationManager.getResource(RESOURCE);
    }

    @Override public void suspend() { unbind(); }

    @Override public void resume() {
        TransactionSynchronizationManager.bindResource(RESOURCE, this);
    }

    @Override public void savepoint(Object savepoint) {
        savepoints.put(savepoint, Set.copyOf(attempts));
    }

    @Override public void savepointRollback(Object savepoint) {
        // A savepoint predating this synchronization has no recorded starts.
        attempts.retainAll(savepoints.getOrDefault(savepoint, Set.of()));
    }

    @Override public void beforeCompletion() {
        attempts.clear();
        unbind();
    }

    @Override public void afterCompletion(int status) { unbind(); }

    private void unbind() {
        if (current() == this) TransactionSynchronizationManager.unbindResource(RESOURCE);
    }
}
