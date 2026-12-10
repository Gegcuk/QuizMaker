package uk.gegc.quizmaker.features.live.application.impl;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.live.application.LiveEventHoldService;
import uk.gegc.quizmaker.features.live.domain.model.LiveEventHoldException;
import uk.gegc.quizmaker.features.live.domain.model.LiveEventHoldReason;
import uk.gegc.quizmaker.features.live.domain.repository.LiveEventRetentionRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveEventRetentionRepository.Audit;
import uk.gegc.quizmaker.features.live.domain.repository.LiveEventRetentionRepository.Operation;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;

import static uk.gegc.quizmaker.features.live.domain.model.LiveEventHoldException.Reason.*;

@Service
public class LiveEventHoldServiceImpl implements LiveEventHoldService {
    private static final Instant MAX_END = Instant.parse("9999-12-31T23:59:59.499999Z");

    private final LiveEventRetentionRepository repository;
    private final AuthenticatedUserLookup users;
    private final TransactionTemplate transaction;

    public LiveEventHoldServiceImpl(LiveEventRetentionRepository repository, AuthenticatedUserLookup users,
                                   PlatformTransactionManager transactions) {
        this.repository = repository;
        this.users = users;
        transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public void place(UUID sessionId, UUID commandId, LiveEventHoldReason reason, Instant endsAt) {
        if (reason == null) throw new LiveEventHoldException(INVALID);
        execute(sessionId, commandId, new Change(Operation.PLACE, commandId, reason, storageTime(endsAt)));
    }

    @Override
    public void renew(UUID sessionId, UUID commandId, UUID holdId, Instant endsAt) {
        execute(sessionId, commandId, new Change(Operation.RENEW, holdId, null, storageTime(endsAt)));
    }

    @Override
    public void release(UUID sessionId, UUID commandId, UUID holdId) {
        execute(sessionId, commandId, new Change(Operation.RELEASE, holdId, null, null));
    }

    private void execute(UUID sessionId, UUID commandId, Change change) {
        String username = operatorUsername();
        if (sessionId == null || commandId == null || change.holdId() == null) {
            throw new LiveEventHoldException(INVALID);
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Live hold commands require transaction ownership");
        }

        transaction.executeWithoutResult(status -> {
            UUID actor = users.lockActiveUserId(username).orElseThrow(() -> new LiveEventHoldException(FORBIDDEN));
            if (!repository.lockOperatorGrant(actor)) throw new LiveEventHoldException(FORBIDDEN);
            // The cleanup worker takes this same lock before reading current holds.
            if (!repository.lockSession(sessionId, false)) throw new LiveEventHoldException(NOT_FOUND);

            var prior = repository.audit(sessionId, commandId);
            if (prior.isPresent()) {
                if (!change.matches(prior.get(), actor)) throw new LiveEventHoldException(CONFLICT);
                return;
            }
            var now = repository.databaseTime();
            repository.appendAudit(sessionId, commandId, changeHold(sessionId, actor, change, now), now);
        });
    }

    private Audit changeHold(UUID sessionId, UUID actor, Change change, LocalDateTime now) {
        var end = change.endsAt();
        if (end != null && !end.isAfter(now)) throw new LiveEventHoldException(INVALID);
        var holdId = change.holdId();
        if (change.operation() == Operation.PLACE) {
            repository.insertHold(sessionId, holdId, change.reason(), now, end);
            return new Audit(holdId, actor, change.operation(), change.reason(), end);
        }

        var hold = repository.hold(sessionId, holdId).orElseThrow(() -> new LiveEventHoldException(NOT_FOUND));
        if (hold.releasedAt() != null || !hold.endsAt().isAfter(now)) throw new LiveEventHoldException(CONFLICT);

        if (change.operation() == Operation.RENEW) {
            if (!end.isAfter(hold.endsAt())) throw new LiveEventHoldException(INVALID);
            repository.renewHold(sessionId, holdId, end);
        } else {
            repository.releaseHold(sessionId, holdId, now);
        }
        return new Audit(holdId, actor, change.operation(), hold.reason(), end == null ? hold.endsAt() : end);
    }

    private static LocalDateTime storageTime(Instant endsAt) {
        if (endsAt == null || endsAt.isBefore(Instant.EPOCH) || endsAt.isAfter(MAX_END)
                || !endsAt.equals(endsAt.truncatedTo(ChronoUnit.MICROS))) {
            throw new LiveEventHoldException(INVALID);
        }
        return LocalDateTime.ofInstant(endsAt, ZoneOffset.UTC);
    }

    private static String operatorUsername() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserDetails principal)) {
            throw new LiveEventHoldException(UNAUTHENTICATED);
        }
        return principal.getUsername();
    }

    private record Change(Operation operation, UUID holdId, LiveEventHoldReason reason, LocalDateTime endsAt) {
        boolean matches(Audit prior, UUID actor) {
            return actor.equals(prior.actorId()) && holdId.equals(prior.holdId()) && operation == prior.operation()
                    && (reason == null || reason == prior.reason())
                    && (endsAt == null || Objects.equals(endsAt, prior.endsAt()));
        }
    }
}
