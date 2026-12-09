package uk.gegc.quizmaker.features.live.application.impl;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.live.application.LiveRoundScoringService;
import uk.gegc.quizmaker.features.live.application.LiveScoringWork;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundScoringException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundScoringException.Reason;
import uk.gegc.quizmaker.features.live.domain.repository.LiveScoringWorkRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveScoringWorkRepository.Work;

@Service
@ConditionalOnProperty(name = "quizmaker.live.scoring.enabled", havingValue = "true")
public class LiveScoringWorkImpl implements LiveScoringWork {
    private static final int BATCH_SIZE = 16;
    private static final int RETRY_SECONDS = 30;

    private final LiveScoringWorkRepository work;
    private final LiveRoundScoringService scoring;
    private final TransactionTemplate transaction;

    public LiveScoringWorkImpl(LiveScoringWorkRepository work, LiveRoundScoringService scoring,
                               PlatformTransactionManager manager) {
        this.work = work;
        this.scoring = scoring;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public void poll() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new LiveRoundScoringException(Reason.UNSUPPORTED_TRANSACTION);
        }
        try {
            for (int processed = 0; processed < BATCH_SIZE; processed++) {
                if (!scoreNext()) {
                    break;
                }
            }
            transaction.executeWithoutResult(status -> backfill());
        } catch (DataAccessException | TransactionException failure) {
            throw new LiveRoundScoringException(Reason.UNAVAILABLE);
        }
    }

    private boolean scoreNext() {
        // Retain the selected work outside the transaction for rollback and uncertain commit.
        var selected = new AtomicReference<Work>();
        try {
            return Boolean.TRUE.equals(transaction.execute(status -> {
                var candidate = work.lockReady().orElse(null);
                if (candidate == null) {
                    return false;
                }
                selected.set(candidate);
                if (scoring.score(candidate.responseId()).isEmpty()) {
                    throw new LiveRoundScoringException(Reason.INVALID_EVIDENCE);
                }
                work.complete(candidate.responseId());
                return true;
            }));
        } catch (LiveRoundScoringException | DataAccessException | TransactionException failure) {
            var candidate = selected.get();
            if (candidate == null) {
                throw failure;
            }
            // A committed score has removed the work. A rolled-back score leaves the same work due.
            transaction.executeWithoutResult(status -> work.retryIfCurrent(candidate, RETRY_SECONDS));
            return true;
        }
    }

    private void backfill() {
        var cursor = work.lockBackfill().orElse(null);
        if (cursor == null) {
            return;
        }
        var page = work.backfillPage(cursor, BATCH_SIZE);
        UUID after = cursor.afterResponseId();
        boolean revisit = cursor.rescanRequired();
        for (var candidate : page) {
            if (candidate.needsWork() && !work.enqueueHistorical(candidate.responseId())) {
                revisit = true;
            }
            after = candidate.responseId();
        }
        boolean atEnd = page.size() < BATCH_SIZE;
        if (atEnd && revisit) {
            work.advanceBackfill(null, false, false);
        } else {
            work.advanceBackfill(after, revisit, atEnd);
        }
    }
}
