package uk.gegc.quizmaker.features.recording.application.impl;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Key;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Row;
import uk.gegc.quizmaker.shared.exception.ForbiddenException;
import uk.gegc.quizmaker.shared.exception.UnauthorizedException;

import java.util.function.Supplier;

import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.*;

@Component
final class RecordingTransactions {
    private final TransactionTemplate transaction;
    private final RecordingSourceRepository rows;

    RecordingTransactions(PlatformTransactionManager manager, RecordingSourceRepository rows) {
        this.rows = rows;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    <T> T run(Supplier<T> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new Rejected(CALLER_TRANSACTION);
        try {
            return transaction.execute(status -> safe(work));
        } catch (Rejected failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new Rejected(UNAVAILABLE);
        }
    }

    Row lock(Key key) {
        rows.lockOwner(key.owner());
        return rows.lock(key.owner(), key.recording()).filter(row -> row.key().equals(key))
                .orElseThrow(() -> new Rejected(INVALID_EVIDENCE));
    }

    static <T> T safe(Supplier<T> work) {
        try {
            return work.get();
        } catch (Rejected failure) {
            throw failure;
        } catch (UnauthorizedException | ForbiddenException denied) {
            throw new Rejected(DENIED);
        } catch (RuntimeException failure) {
            throw new Rejected(UNAVAILABLE);
        }
    }
}
