package uk.gegc.quizmaker.shared.transaction;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

public final class TransactionCallbacks {
    private TransactionCallbacks() { }

    /** Run after commit if the work survives any Spring-managed savepoint rollbacks. */
    public static void afterCommit(Runnable action) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            private Set<Object> laterSavepoints;
            private boolean discarded;

            @Override public void savepoint(Object savepoint) {
                if (discarded) return;
                if (laterSavepoints == null) laterSavepoints = Collections.newSetFromMap(new IdentityHashMap<>());
                laterSavepoints.add(savepoint);
            }

            @Override public void savepointRollback(Object savepoint) {
                // Rolling back to a savepoint that predates registration discards this action.
                if (laterSavepoints == null || !laterSavepoints.contains(savepoint)) {
                    discarded = true;
                    laterSavepoints = null;
                }
            }

            @Override public void afterCommit() {
                if (!discarded) action.run();
            }
        });
    }
}
