package uk.gegc.quizmaker.features.live.application.impl;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
    private static final Logger log = LoggerFactory.getLogger(LiveScoringWorkImpl.class);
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
        var failedThisPoll = new ArrayList<UUID>();
        try {
            for (int processed = 0; processed < BATCH_SIZE; processed++) {
                if (!scoreNext(failedThisPoll)) {
                    break;
                }
            }
            execute(() -> {
                backfill();
                return null;
            });
        } catch (DataAccessException | TransactionException | WorkFailure failure) {
            throw new LiveRoundScoringException(Reason.UNAVAILABLE);
        }
    }

    private boolean scoreNext(List<UUID> failedThisPoll) {
        var attempt = new Attempt();
        try {
            return Boolean.TRUE.equals(execute(() -> {
                var candidate = work.lockReady(failedThisPoll).orElse(null);
                if (candidate == null) {
                    return false;
                }
                attempt.item = candidate;
                if (scoring.score(candidate.responseId()).isEmpty()) {
                    throw new LiveRoundScoringException(Reason.INVALID_EVIDENCE);
                }
                attempt.stage = Stage.REMOVE;
                work.complete(candidate.responseId());
                attempt.stage = Stage.COMMIT;
                return true;
            }));
        } catch (RuntimeException failure) {
            var candidate = attempt.item;
            if (candidate == null) {
                throw failure;
            }
            failedThisPoll.add(candidate.responseId());
            if (attempt.stage != Stage.SCORE || !(failure instanceof LiveRoundScoringException classified)
                    || classified.reason() == Reason.UNAVAILABLE) {
                log.warn("Live scoring work failed at stage={}", attempt.stage);
            }
            try {
                // A committed score has removed the work. A rolled-back score leaves the same work due.
                execute(() -> {
                    work.retryIfCurrent(candidate, RETRY_SECONDS);
                    return null;
                });
            } catch (RuntimeException retryFailure) {
                // Even if deferral fails, the next selection in this poll must advance past this item.
                log.warn("Live scoring work failed at stage=RETRY");
            }
            return true;
        }
    }

    private <T> T execute(Supplier<T> operation) {
        return transaction.execute(status -> {
            try {
                return operation.get();
            } catch (LiveRoundScoringException failure) {
                throw new LiveRoundScoringException(failure.reason());
            } catch (RuntimeException failure) {
                // TransactionTemplate logs the callback failure before returning control to the worker.
                throw new WorkFailure();
            }
        });
    }

    private static final class WorkFailure extends RuntimeException {
        private WorkFailure() {
            super("Live scoring work failed", null, false, false);
        }
    }

    private enum Stage { SCORE, REMOVE, COMMIT }

    private static final class Attempt {
        private Work item;
        private Stage stage = Stage.SCORE;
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
