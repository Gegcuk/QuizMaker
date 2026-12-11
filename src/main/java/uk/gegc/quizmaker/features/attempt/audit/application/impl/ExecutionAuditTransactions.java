package uk.gegc.quizmaker.features.attempt.audit.application.impl;

import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditException;
import static uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditException.Reason.*;

final class ExecutionAuditTransactions {
    private final TransactionTemplate transaction;

    ExecutionAuditTransactions(PlatformTransactionManager manager) {
        transaction = AttemptTransactions.readCommitted(manager);
    }

    void requireActive(boolean expected) {
        if (TransactionSynchronizationManager.isActualTransactionActive() != expected) {
            throw new ExecutionAuditException(INCOMPATIBLE_TRANSACTION);
        }
    }

    <T> T write(Supplier<T> operation) {
        try {
            AttemptTransactions.requireCompatible(transaction.getTransactionManager(), true);
            return transaction.execute(status -> {
                try {
                    return operation.get();
                } catch (DataAccessException | TransactionException failure) {
                    throw new ExecutionAuditException(UNAVAILABLE);
                }
            });
        } catch (AttemptTransactionException failure) {
            throw new ExecutionAuditException(INCOMPATIBLE_TRANSACTION);
        } catch (DataAccessException | TransactionException failure) {
            throw new ExecutionAuditException(UNAVAILABLE);
        }
    }
}
