package uk.gegc.quizmaker.features.live.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.live.application.LiveRoundSnapshotSource;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundException;

import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.INVALID;
import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.UNAVAILABLE;
import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.UNSUPPORTED_TRANSACTION;

import java.util.Locale;
import java.util.UUID;

@Service
public class LiveRoundSnapshotSourceImpl implements LiveRoundSnapshotSource {
    private final LiveSnapshotProjection projection;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    LiveRoundSnapshotSourceImpl(LiveSnapshotProjection projection, MeterRegistry metrics,
                                PlatformTransactionManager transactions) {
        this.projection = projection;
        this.metrics = metrics;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public Snapshot read(UUID sessionId, String credential) {
        if (sessionId == null) throw new LiveAdmissionException(INVALID);
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new LiveAdmissionException(UNSUPPORTED_TRANSACTION);
        }
        try {
            return transaction.execute(status -> project(sessionId, credential));
        } catch (LiveRoundException failure) {
            record(failure.reason().name().toLowerCase(Locale.ROOT));
            throw new LiveAdmissionException(UNAVAILABLE);
        } catch (DataAccessException | TransactionException failure) {
            record("unavailable");
            throw new LiveAdmissionException(UNAVAILABLE);
        }
    }

    private Snapshot project(UUID sessionId, String credential) {
        var snapshot = projection.participant(sessionId, credential).snapshot();
        var round = snapshot.round();
        var visible = round == null ? null : new VisibleRound(round.number(), round.openItemId(), round.openedAt(),
                round.deadline(), round.closedAt(), round.answered());
        return new Snapshot(snapshot.formatVersion(), snapshot.roundVersion(), snapshot.phase(), visible);
    }

    private void record(String outcome) {
        try {
            metrics.counter("quizmaker.live.snapshot.read", "outcome", outcome,
                            "format", Integer.toString(LiveSnapshotProjection.FORMAT))
                    .increment();
        } catch (RuntimeException ignored) {
            // Metrics cannot replace a bounded projection failure.
        }
    }
}
