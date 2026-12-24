package uk.gegc.quizmaker.features.learning.application.impl;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.learning.application.LearningRestoreControl;
import uk.gegc.quizmaker.features.learning.application.LearningRestoreControl.Receipt;
import uk.gegc.quizmaker.features.learning.application.LearningRestoreControl.Window;
import uk.gegc.quizmaker.features.learning.application.LearningRetentionAuthority;
import uk.gegc.quizmaker.features.learning.domain.model.LearningRetentionException;
import uk.gegc.quizmaker.features.learning.infra.repository.JdbcLearningRetention;

import static uk.gegc.quizmaker.features.learning.application.LearningRestoreControl.Evidence.*;
import static uk.gegc.quizmaker.features.learning.domain.model.LearningRetentionException.Reason.UNAVAILABLE;
import static uk.gegc.quizmaker.features.learning.domain.model.LearningRetentionException.require;

@Component
public class LearningRecoveryGate {
    private final JdbcLearningRetention store;
    private final Optional<LearningRestoreControl> control;
    private final boolean managed;

    public LearningRecoveryGate(JdbcLearningRetention store, Optional<LearningRestoreControl> control,
                                Optional<LearningRetentionAuthority> authority,
                                @Value("${quizmaker.learning.retention-managed:false}") boolean required) {
        this.store = store;
        this.control = control;
        this.managed = required || control.isPresent() || authority.isPresent();
    }

    void enter(UUID learner, boolean mutation, boolean accountLocked) {
        if (!managed) return;
        require(TransactionSynchronizationManager.isActualTransactionActive()
                && (!mutation || !TransactionSynchronizationManager.isCurrentTransactionReadOnly())
                && Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                        .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()), UNAVAILABLE);
        // An existing account row pins access even before the first Learning mutation creates a fence.
        // Retention takes the exclusive account lock before the learner fence, in the same order.
        require(accountLocked || store.lockActiveLearner(learner), UNAVAILABLE);
        var window = window(learner);
        var fence = store.lock(learner, mutation, mutation);
        require(fence.workId() == null, UNAVAILABLE);
        if (window.isPresent()) {
            var restored = window.orElseThrow();
            require(complete(restored), UNAVAILABLE);
        }
    }

    void changed(UUID learner) {
        if (managed) store.mark(learner, UUID.randomUUID(), null);
    }

    Optional<Window> window(UUID learner) {
        var found = control.orElseThrow(() -> new LearningRetentionException(UNAVAILABLE)).lockWindow(learner);
        require(found != null, UNAVAILABLE);
        found.ifPresent(window -> {
            require(window.restoreId() != null && window.snapshotId() != null && window.lineageId() != null
                    && window.evidenceId() != null && window.scope() != null
                    && window.scope().installationId() != null && learner.equals(window.scope().learnerId())
                    && window.evidence() != null && (window.evidence() == VERIFIED_ERASURE) == (window.erasure() != null),
                    UNAVAILABLE);
            var proof = window.erasure();
            if (proof != null) {
                require(proof.requestId() != null && proof.actorId() != null && proof.previewVersion() != null
                        && proof.steps() > 0 && proof.removedRows() > 0 && proof.startedAt() != null
                        && proof.firstErasedAt() != null && !proof.firstErasedAt().isBefore(proof.startedAt())
                        && proof.completedAt() != null && !proof.completedAt().isBefore(proof.firstErasedAt()), UNAVAILABLE);
            }
        });
        return found;
    }

    boolean complete(Window window) {
        return window.evidence() != PENDING
                && store.checkpoint(window.scope().learnerId(), window.restoreId())
                        .filter(value -> value.complete() && value.binding().equals(binding(window))
                                && (window.erasure() == null || value.receiptPosition() == window.erasure().steps()))
                        .isPresent();
    }

    List<Receipt> receipts(Window window, long position, int limit) {
        return control.orElseThrow(() -> new LearningRetentionException(UNAVAILABLE)).receipts(window, position, limit);
    }

    static String binding(Window window) {
        var proof = window.erasure();
        var original = originalBinding(window);
        if (proof == null) return original;
        return String.join("/", original, proof.actorId().toString(), proof.startedAt().toString(),
                Long.toString(proof.steps()), Long.toString(proof.removedRows()));
    }

    /** The V217 checkpoint had no evidence for the operation ledger. */
    static String originalBinding(Window window) {
        var scope = window.scope();
        var proof = window.erasure();
        return String.join("/", window.snapshotId().toString(), window.lineageId().toString(),
                window.evidenceId().toString(), scope.installationId().toString(), scope.learnerId().toString(),
                window.evidence().name(), proof == null ? "" : String.join("/", proof.requestId().toString(),
                        proof.previewVersion().toString(), proof.firstErasedAt().toString(), proof.completedAt().toString()));
    }
}
