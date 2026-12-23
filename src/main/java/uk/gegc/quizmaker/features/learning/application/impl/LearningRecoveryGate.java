package uk.gegc.quizmaker.features.learning.application.impl;

import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.learning.application.LearningRestoreControl;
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

    void enter(UUID learner, boolean mutation) {
        if (!managed) return;
        require(TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                && Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                        .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()), UNAVAILABLE);
        var window = window(learner);
        var fence = store.lock(learner, mutation, true);
        require(fence.workId() == null, UNAVAILABLE);
        if (window.isPresent()) {
            var restored = window.orElseThrow();
            require(restored.evidence() != PENDING && store.checkpoint(learner, restored.restoreId())
                    .filter(checkpoint -> checkpoint.complete() && checkpoint.binding().equals(binding(restored)))
                    .isPresent(), UNAVAILABLE);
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
                require(proof.requestId() != null && proof.previewVersion() != null && proof.firstErasedAt() != null
                        && proof.completedAt() != null && !proof.completedAt().isBefore(proof.firstErasedAt()), UNAVAILABLE);
            }
        });
        return found;
    }

    static String binding(Window window) {
        var scope = window.scope();
        var proof = window.erasure();
        return String.join("/", window.snapshotId().toString(), window.lineageId().toString(),
                window.evidenceId().toString(), scope.installationId().toString(), scope.learnerId().toString(),
                window.evidence().name(), proof == null ? "" : String.join("/", proof.requestId().toString(),
                        proof.previewVersion().toString(), proof.firstErasedAt().toString(), proof.completedAt().toString()));
    }
}
