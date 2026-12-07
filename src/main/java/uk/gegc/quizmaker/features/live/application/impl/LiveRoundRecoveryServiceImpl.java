package uk.gegc.quizmaker.features.live.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.live.application.LiveRoundExpiry;
import uk.gegc.quizmaker.features.live.application.LiveRoundRecovery;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress.Phase;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession;
import uk.gegc.quizmaker.features.live.domain.model.LiveSessionException;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository.Due;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository.DuePosition;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository.Transition;
import uk.gegc.quizmaker.features.live.domain.repository.LiveSessionRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;

import static uk.gegc.quizmaker.features.live.domain.model.LiveRoundException.Reason.INVALID;
import static uk.gegc.quizmaker.features.live.domain.model.LiveRoundException.Reason.UNAVAILABLE;
import static uk.gegc.quizmaker.features.live.domain.model.LiveRoundException.Reason.UNSUPPORTED_TRANSACTION;

@Service
public class LiveRoundRecoveryServiceImpl implements LiveRoundRecovery {
    private final LiveRoundRepository rounds;
    private final LiveSessionRepository sessions;
    private final LiveRoundExpiry expiry;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public LiveRoundRecoveryServiceImpl(LiveRoundRepository rounds, LiveSessionRepository sessions,
                                        LiveRoundExpiry expiry, Clock clock, MeterRegistry metrics,
                                        PlatformTransactionManager transactions) {
        this.rounds = rounds;
        this.sessions = sessions;
        this.expiry = expiry;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public Batch runBatch(int limit, Cursor after) {
        if (limit < 1 || limit > MAX_BATCH_SIZE || (after != null && !valid(after))) {
            throw new LiveRoundException(INVALID);
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new LiveRoundException(UNSUPPORTED_TRANSACTION);
        }

        var indexScan = after != null && after.index() != null
                ? after.index() : scan(rounds::lastSession).map(end -> new IndexScan(null, end)).orElse(null);
        var page = indexScan == null ? List.<LiveRoundRepository.IndexEntry>of()
                : scan(() -> rounds.recoveryIndexPage(indexScan.after(), indexScan.through(), limit));
        int indexed = 0;
        int closed = 0;
        int deferred = 0;
        int failed = 0;
        for (var entry : page) {
            if (!entry.needsRepair()) continue;
            var outcome = process("index", null, () -> recover(entry.sessionId(), null));
            if (outcome == Outcome.INDEXED) indexed++;
            else if (outcome == Outcome.DEFERRED) deferred++;
            else failed++;
        }

        // Fence each sweep at its last eligible key so newly due work cannot keep extending it.
        var dueScan = after != null && after.due() != null
                ? after.due() : scan(rounds::lastDue).map(end -> new DueScan(null, end)).orElse(null);
        var due = dueScan == null ? List.<Due>of()
                : scan(() -> rounds.due(dueScan.after(), dueScan.through(), limit));
        for (Due work : due) {
            var position = work.position();
            var outcome = process("due", position.deadline(), () -> recover(position.sessionId(), work));
            if (outcome == Outcome.CLOSED) closed++;
            else if (outcome == Outcome.INDEXED) indexed++;
            else if (outcome == Outcome.DEFERRED) deferred++;
            else failed++;
        }
        IndexScan nextIndex = null;
        if (page.size() == limit) {
            UUID last = page.get(page.size() - 1).sessionId();
            if (!last.equals(indexScan.through())) nextIndex = new IndexScan(last, indexScan.through());
        }
        DueScan nextDue = null;
        if (due.size() == limit) {
            var last = due.get(due.size() - 1).position();
            if (!last.equals(dueScan.through())) nextDue = new DueScan(last, dueScan.through());
        }
        var next = new Cursor(nextIndex, nextDue);
        return new Batch(next, indexed, closed, deferred, failed);
    }

    private static boolean valid(Cursor cursor) {
        return (cursor.index() == null || cursor.index().through() != null)
                && (cursor.due() == null || (valid(cursor.due().through())
                    && (cursor.due().after() == null || valid(cursor.due().after()))));
    }

    private static boolean valid(DuePosition position) {
        return position != null && position.deadline() != null && position.sessionId() != null;
    }

    private Outcome recover(UUID sessionId, Due work) {
        var session = sessions.tryLockForRoundRecovery(sessionId).orElse(null);
        if (session == null) return Outcome.DEFERRED;
        if (session.state() != LiveSession.State.STARTED) throw new LiveRoundException(UNAVAILABLE);

        var progress = rounds.latest(sessionId).map(Transition::progress).orElse(null);
        Instant deadline = openDeadline(progress);
        if (work != null && deadline != null && progress.version() == work.version()
                && deadline.equals(work.position().deadline())) {
            // The same transaction owns the claim and the established transition command.
            expiry.closeDue(sessionId, work.commandId(), work.version());
            return Outcome.CLOSED;
        }
        rounds.indexRecovery(sessionId, progress == null ? session.version() : progress.version(), deadline);
        return Outcome.INDEXED;
    }

    private static Instant openDeadline(LiveRoundProgress progress) {
        return progress != null && progress.phase() == Phase.OPEN ? progress.round().deadline() : null;
    }

    private <T> T scan(Supplier<T> work) {
        try {
            return work.get();
        } catch (DataAccessException failure) {
            record("scan", "unavailable", null);
            throw new LiveRoundException(UNAVAILABLE);
        }
    }

    private Outcome process(String operation, Instant deadline, Supplier<Outcome> work) {
        try {
            var result = transaction.execute(status -> work.get());
            record(operation, result.name().toLowerCase(Locale.ROOT), deadline);
            return result;
        } catch (LiveRoundException failure) {
            record(operation, failure.reason().name().toLowerCase(Locale.ROOT), deadline);
            return switch (failure.reason()) {
                case CONFLICT, NOT_DUE -> Outcome.DEFERRED;
                default -> Outcome.FAILED;
            };
        } catch (DataAccessException | TransactionException | LiveSessionException failure) {
            record(operation, "unavailable", deadline);
            return Outcome.FAILED;
        }
    }

    private void record(String operation, String outcome, Instant deadline) {
        try {
            metrics.counter("quizmaker.live.recovery", "operation", operation, "outcome", outcome, "format", "1")
                    .increment();
            if (deadline != null) {
                var lag = Duration.between(deadline, clock.instant());
                metrics.timer("quizmaker.live.recovery.lag", "outcome", outcome, "format", "1")
                        .record(lag.isNegative() ? Duration.ZERO : lag);
            }
        } catch (RuntimeException ignored) {
            // Metrics cannot change the recovery result.
        }
    }

    private enum Outcome { INDEXED, CLOSED, DEFERRED, FAILED }
}
