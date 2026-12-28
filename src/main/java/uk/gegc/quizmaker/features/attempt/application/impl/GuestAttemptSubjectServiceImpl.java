package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.GuestAttemptSubjectService;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityService;
import uk.gegc.quizmaker.features.attempt.application.GuestCredentialTransport;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Target;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.GuestAttemptSubject;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptSubjectRepository;

import java.util.Locale;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectException.Reason.*;

@Service
public class GuestAttemptSubjectServiceImpl implements GuestAttemptSubjectService {
    private final GuestCapabilityService capabilities;
    private final AttemptSubjectRepository subjects;
    private final TransactionTemplate transaction;
    private final MeterRegistry metrics;

    public GuestAttemptSubjectServiceImpl(GuestCapabilityService capabilities, AttemptSubjectRepository subjects,
                                          PlatformTransactionManager manager, MeterRegistry metrics) {
        this.capabilities = capabilities;
        this.subjects = subjects;
        this.metrics = metrics;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
    }

    @Override
    public GuestAttemptSubject bindOrReplay(UUID attemptId, Resource resource, GuestCredentialTransport transport) {
        String outcome = "persistence_unavailable";
        try {
            var binding = transaction.execute(status -> {
                if (attemptId == null || resource == null || transport == null) {
                    throw new AttemptSubjectException(INVALID_SUBJECT);
                }
                return capabilities.withAccess(Target.start(resource), transport, grant ->
                        subjects.bindOrReplay(new GuestAttemptSubject(attemptId, 1, grant.subject(),
                                grant.entryId(), grant.target().resource(), grant.expiresAt())));
            });
            outcome = "bound_or_replayed";
            return binding;
        } catch (GuestAccessException failure) {
            var reason = switch (failure.reason()) {
                case DENIED -> SUBJECT_UNAVAILABLE;
                case CONFLICT -> SUBJECT_CONFLICT;
                case UNAVAILABLE -> PERSISTENCE_UNAVAILABLE;
            };
            outcome = reason.name().toLowerCase(Locale.ROOT);
            throw new AttemptSubjectException(reason);
        } catch (AttemptSubjectException failure) {
            outcome = failure.reason().name().toLowerCase(Locale.ROOT);
            throw failure;
        } catch (TransactionException failure) {
            throw new AttemptSubjectException(PERSISTENCE_UNAVAILABLE);
        } finally {
            try {
                metrics.counter("quizmaker.attempt.guest.subject.bindings", "outcome", outcome).increment();
            } catch (RuntimeException ignored) { /* Metrics cannot change the transaction outcome. */ }
        }
    }
}
