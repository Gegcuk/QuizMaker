package uk.gegc.quizmaker.features.attempt.audit.application.impl;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.*;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditException;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditRepository;
import static uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditException.Reason.DENIED;

@Service
public class ExecutionAuditServiceImpl implements ExecutionAuditService {
    private final ExecutionAuditRepository repository;
    private final ExecutionAuditTransactions transactions;
    private final Clock clock;

    public ExecutionAuditServiceImpl(ExecutionAuditRepository repository, PlatformTransactionManager manager,
                                     Clock clock) {
        this.repository = repository;
        this.transactions = new ExecutionAuditTransactions(manager);
        this.clock = clock;
    }

    @Override
    public Evidence record(Fact fact) {
        transactions.requireActive(true);
        return transactions.write(() -> append(Objects.requireNonNull(fact)));
    }

    @Override
    public <T> T read(Operation operation, Supplier<T> authorizedRead, Supplier<Fact> resolvedEvidence) {
        if (operation == null || !operation.isRead()) throw new ExecutionAuditException(DENIED);
        if (!operation.requiresEvidence()) return authorizedRead.get();
        return read(operation, () -> new AuditedRead<>(authorizedRead.get(), resolvedEvidence.get()));
    }

    @Override
    public <T> T read(Operation operation, Supplier<AuditedRead<T>> authorizedRead) {
        if (operation == null || !operation.isRead() || !operation.requiresEvidence())
            throw new ExecutionAuditException(DENIED);
        return transactions.write(() -> {
            var result = authorizedRead.get();
            Fact fact = result.evidence();
            if (fact == null || fact.operation() != operation || fact.outcome() != Outcome.ACCESSED)
                throw new ExecutionAuditException(DENIED);
            append(fact);
            return result.projection();
        });
    }

    private Evidence append(Fact fact) {
        return repository.append(fact, clock.instant().truncatedTo(ChronoUnit.MICROS));
    }
}
