package uk.gegc.quizmaker.features.attempt.audit.application.impl;

import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionService.InspectionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditException;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.TraceQueryException;
import uk.gegc.quizmaker.shared.exception.ForbiddenException;
import static uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditException.Reason.*;

final class ExecutionAuditTransactions {
    private final TransactionTemplate transaction;
    private final TransactionTemplate participation;

    ExecutionAuditTransactions(PlatformTransactionManager manager) {
        transaction = AttemptTransactions.readCommitted(manager);
        participation = new TransactionTemplate(manager);
        participation.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
        // Join even a read-only caller so the guard can mark its transaction for rollback.
        participation.setReadOnly(true);
    }

    void requireActive(boolean expected) {
        if (TransactionSynchronizationManager.isActualTransactionActive() != expected) {
            throw new ExecutionAuditException(INCOMPATIBLE_TRANSACTION);
        }
    }

    <T> T write(Supplier<T> operation) {
        var boundary = TransactionSynchronizationManager.isActualTransactionActive() ? participation : transaction;
        try {
            return boundary.execute(status -> {
                try {
                    AttemptTransactions.requireCompatible(boundary.getTransactionManager(), true);
                    return operation.get();
                } catch (RuntimeException failure) {
                    status.setRollbackOnly();
                    throw sanitized(failure);
                }
            });
        } catch (DataAccessException | TransactionException failure) {
            throw new ExecutionAuditException(UNAVAILABLE);
        }
    }

    private static RuntimeException sanitized(RuntimeException failure) {
        if (failure instanceof ExecutionAuditException known) return new ExecutionAuditException(known.reason());
        if (failure instanceof TraceQueryException known) return new TraceQueryException(known.reason());
        if (failure instanceof InspectionException known) return new InspectionException(known.failure());
        if (failure instanceof AttemptTransactionException) return new ExecutionAuditException(INCOMPATIBLE_TRANSACTION);
        if (failure instanceof AccessDeniedException || failure instanceof ForbiddenException) {
            return new ExecutionAuditException(DENIED);
        }
        return new ExecutionAuditException(UNAVAILABLE);
    }
}
