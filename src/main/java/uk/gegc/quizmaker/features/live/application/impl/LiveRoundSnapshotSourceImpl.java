package uk.gegc.quizmaker.features.live.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.live.application.LiveMembershipAuthority;
import uk.gegc.quizmaker.features.live.application.LiveRoundSnapshotSource;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress.Phase;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession;
import uk.gegc.quizmaker.features.live.domain.repository.LiveResponseRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository.Transition;

import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.INVALID;
import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.NOT_FOUND;
import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.UNAVAILABLE;
import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.UNSUPPORTED_TRANSACTION;

import java.util.Locale;
import java.util.UUID;

@Service
public class LiveRoundSnapshotSourceImpl implements LiveRoundSnapshotSource {
    private static final int FORMAT = 1;
    private final LiveMembershipAuthority memberships;
    private final LiveRoundRepository rounds;
    private final LiveResponseRepository responses;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public LiveRoundSnapshotSourceImpl(LiveMembershipAuthority memberships, LiveRoundRepository rounds,
                                       LiveResponseRepository responses, MeterRegistry metrics,
                                       PlatformTransactionManager transactions) {
        this.memberships = memberships;
        this.rounds = rounds;
        this.responses = responses;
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
        var member = memberships.lockForSnapshot(sessionId, credential);
        if (member.sessionState() == LiveSession.State.CREATED) {
            return new Snapshot(FORMAT, LiveSession.CREATED_VERSION, Phase.LOBBY, null);
        }
        // The shared session lock keeps the phase stable. The indexed existence read sees committed own responses.
        var progress = rounds.latest(sessionId).map(Transition::progress).orElse(null);
        if (progress == null) return new Snapshot(FORMAT, LiveSession.STARTED_VERSION, Phase.READY, null);
        if (progress.phase() == Phase.FINISHED) throw new LiveAdmissionException(NOT_FOUND);

        var round = progress.round();
        if (!round.openedAtOrAfter(member.admittedAt())) {
            return new Snapshot(FORMAT, progress.version(), progress.phase(), null);
        }
        boolean answered = responses.hasResponse(sessionId, member.id(), round.number());
        var visible = new VisibleRound(round.number(), progress.phase() == Phase.OPEN ? round.itemId() : null,
                round.openedAt(), round.deadline(), round.closedAt(), answered);
        return new Snapshot(FORMAT, progress.version(), progress.phase(), visible);
    }

    private void record(String outcome) {
        try {
            metrics.counter("quizmaker.live.snapshot.read", "outcome", outcome, "format", Integer.toString(FORMAT))
                    .increment();
        } catch (RuntimeException ignored) {
            // Metrics cannot replace a bounded projection failure.
        }
    }
}
