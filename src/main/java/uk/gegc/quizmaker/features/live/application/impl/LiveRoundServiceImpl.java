package uk.gegc.quizmaker.features.live.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.live.application.LiveRoundExpiry;
import uk.gegc.quizmaker.features.live.application.LiveRoundService;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress.Phase;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress.Round;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundOutboxRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository.Operation;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository.Transition;
import uk.gegc.quizmaker.features.live.domain.repository.LiveSessionRepository;
import uk.gegc.quizmaker.features.quiz.application.QuizLiveSourceService;
import uk.gegc.quizmaker.shared.transaction.EnlistedJdbcConnection;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import static uk.gegc.quizmaker.features.live.domain.model.LiveRoundException.Reason.*;

@Service
public class LiveRoundServiceImpl implements LiveRoundService, LiveRoundExpiry {
    private static final int MAX_REASON_LENGTH = 500;

    private final QuizLiveSourceService source;
    private final LiveSessionRepository sessions;
    private final LiveRoundRepository rounds;
    private final LiveRoundOutboxRepository outbox;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final MeterRegistry metrics;

    public LiveRoundServiceImpl(QuizLiveSourceService source, LiveSessionRepository sessions,
                                LiveRoundRepository rounds, LiveRoundOutboxRepository outbox, PlatformTransactionManager manager,
                                Clock clock, MeterRegistry metrics) {
        this.source = source;
        this.sessions = sessions;
        this.rounds = rounds;
        this.outbox = outbox;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.clock = clock;
        this.metrics = metrics;
    }

    @Override
    public LiveRoundProgress read(UUID quizId, UUID sessionId) {
        if (quizId == null || sessionId == null) throw new LiveRoundException(INVALID);
        return execute("read", false, () -> {
            UUID host = host(quizId);
            // Keep the history and its retirement receipt stable through the latest transition read.
            var session = sessions.lockForHostSnapshot(quizId, sessionId, host)
                    .orElseThrow(() -> new LiveRoundException(NOT_FOUND));
            requireIndividual(session);
            var progress = session.state() == LiveSession.State.CREATED ? initial(session)
                    : rounds.latest(sessionId).map(Transition::progress).orElseGet(() -> initial(session));
            return new Outcome(progress, "read");
        });
    }

    @Override
    public LiveRoundProgress openNext(Command command) {
        return hostCommand(command, Operation.OPEN_NEXT, null);
    }

    @Override
    public LiveRoundProgress closeDue(Command command) {
        return hostCommand(command, Operation.HOST_CLOSE_DUE, null);
    }

    @Override
    public LiveRoundProgress closeEarly(Command command) {
        return hostCommand(command, Operation.HOST_CLOSE_EARLY, null);
    }

    @Override
    public LiveRoundProgress forceClose(Command command, String reason) {
        if (reason == null || reason.length() > MAX_REASON_LENGTH * 2
                || reason.isBlank() || reason.codePointCount(0, reason.length()) > MAX_REASON_LENGTH
                || reason.codePoints().anyMatch(point -> point >= Character.MIN_SURROGATE
                        && point <= Character.MAX_SURROGATE)) {
            throw new LiveRoundException(INVALID);
        }
        return hostCommand(command, Operation.FORCE_CLOSE, reason);
    }

    @Override
    public LiveRoundProgress closeDue(UUID sessionId, UUID commandId, long expectedVersion) {
        validate(sessionId, commandId, expectedVersion);
        return execute("expire", true, () -> {
            var session = sessions.lockForRoundExpiry(sessionId)
                    .orElseThrow(() -> new LiveRoundException(NOT_FOUND));
            return transition(session, commandId, expectedVersion, Operation.EXPIRE, null, null);
        });
    }

    private LiveRoundProgress hostCommand(Command command, Operation operation, String auditReason) {
        if (command == null || command.quizId() == null) throw new LiveRoundException(INVALID);
        validate(command.sessionId(), command.commandId(), command.expectedVersion());
        return execute(operation.name().toLowerCase(Locale.ROOT), true, () -> {
            UUID host = host(command.quizId());
            var session = sessions.lockForStart(command.quizId(), command.sessionId(), host)
                    .orElseThrow(() -> new LiveRoundException(NOT_FOUND)).session();
            return transition(session, command.commandId(), command.expectedVersion(), operation, host, auditReason);
        });
    }

    private Outcome transition(LiveSession session, UUID commandId, long expectedVersion,
                               Operation operation, UUID actor, String auditReason) {
        requireIndividual(session);
        var receipt = rounds.receipt(session.id(), commandId).orElse(null);
        if (receipt != null) {
            if (receipt.operation() != operation || receipt.progress().version() - 1 != expectedVersion
                    || !Objects.equals(receipt.actorId(), actor) || !Objects.equals(receipt.auditReason(), auditReason)) {
                throw new LiveRoundException(CONFLICT);
            }
            return new Outcome(receipt.progress(), "replayed");
        }

        var previous = rounds.latest(session.id()).orElse(null);
        var current = previous == null ? initial(session) : previous.progress();
        if (current.version() != expectedVersion) throw new LiveRoundException(CONFLICT);
        int position = previous == null ? -1 : previous.itemPosition();

        var next = operation == Operation.OPEN_NEXT ? open(session, current, position)
                : close(session, current, position, operation);
        rounds.append(new Transition(session.revisionId(), next.itemPosition(), commandId, operation, actor,
                auditReason, next.progress()));
        outbox.append(session.id(), next.progress().version(), UUID.randomUUID());
        return new Outcome(next.progress(), "committed");
    }

    private static void requireIndividual(LiveSession session) {
        if (session.settings().mode() != LiveSession.Mode.INDIVIDUAL) throw new LiveRoundException(NOT_FOUND);
    }

    private Next open(LiveSession session, LiveRoundProgress current, int position) {
        if (current.phase() != Phase.READY && current.phase() != Phase.CLOSED) {
            throw new LiveRoundException(CONFLICT);
        }
        var item = source.nextItem(session.quizId(), session.revisionId(), position)
                .orElseThrow(() -> new LiveRoundException(UNAVAILABLE));
        var last = current.round();
        Instant earliestOpen = last == null ? session.startedAt() : last.closedAt();
        Instant openedAt = later(sessions.currentTime(), earliestOpen);
        var round = new Round(last == null ? 1 : last.number() + 1, item.id(), openedAt,
                openedAt.plusSeconds(session.settings().roundSeconds()), null);
        return new Next(item.position(), new LiveRoundProgress(session.id(), current.version() + 1, Phase.OPEN, round));
    }

    private Next close(LiveSession session, LiveRoundProgress current, int position, Operation operation) {
        if (current.phase() != Phase.OPEN) throw new LiveRoundException(CONFLICT);
        var round = current.round();
        Instant now = sessions.currentTime();
        Instant closedAt = round.deadline();
        boolean beforeDeadline = now.isBefore(round.deadline());
        if (operation == Operation.HOST_CLOSE_EARLY) {
            if (!beforeDeadline) throw new LiveRoundException(ROUND_DUE);
            if (rounds.hasOutstandingAnswers(current)) throw new LiveRoundException(ANSWERS_PENDING);
            closedAt = later(now, round.openedAt());
        } else if (beforeDeadline) {
            if (operation != Operation.FORCE_CLOSE) throw new LiveRoundException(NOT_DUE);
            closedAt = later(now, round.openedAt());
        }
        Phase phase = source.nextItem(session.quizId(), session.revisionId(), position).isPresent()
                ? Phase.CLOSED : Phase.FINISHED;
        var closed = new Round(round.number(), round.itemId(), round.openedAt(), round.deadline(), closedAt);
        return new Next(position, new LiveRoundProgress(session.id(), current.version() + 1, phase, closed));
    }

    private UUID host(UUID quizId) {
        return source.lockHost(quizId).orElseThrow(() -> new LiveRoundException(NOT_FOUND));
    }

    private static LiveRoundProgress initial(LiveSession session) {
        var phase = session.state() == LiveSession.State.CREATED ? Phase.LOBBY : Phase.READY;
        return new LiveRoundProgress(session.id(), session.version(), phase, null);
    }

    private static void validate(UUID sessionId, UUID commandId, long expectedVersion) {
        if (sessionId == null || commandId == null || expectedVersion < 0) throw new LiveRoundException(INVALID);
    }

    private static Instant later(Instant first, Instant second) {
        return first.isBefore(second) ? second : first;
    }

    private LiveRoundProgress execute(String operation, boolean write, Supplier<Outcome> work) {
        try {
            requireCompatibleTransaction(write);
            return transaction.execute(status -> {
                try {
                    var outcome = work.get();
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            record(operation, outcome.metric(), outcome.progress());
                        }
                    });
                    return outcome.progress();
                } catch (DataAccessException failure) {
                    throw new LiveRoundException(UNAVAILABLE);
                }
            });
        } catch (LiveRoundException failure) {
            record(operation, failure.reason().name().toLowerCase(Locale.ROOT), null);
            throw failure;
        } catch (DataAccessException | TransactionException failure) {
            // The transaction manager can translate a commit failure after the callback returns.
            record(operation, "unavailable", null);
            throw new LiveRoundException(UNAVAILABLE);
        }
    }

    private void requireCompatibleTransaction(boolean write) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) return;
        if ((write && TransactionSynchronizationManager.isCurrentTransactionReadOnly()) || !readCommitted()) {
            throw new LiveRoundException(UNSUPPORTED_TRANSACTION);
        }
    }

    private boolean readCommitted() {
        Integer declared = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
        if (declared != null) return declared == TransactionDefinition.ISOLATION_READ_COMMITTED;
        try {
            var connection = EnlistedJdbcConnection.find(transaction.getTransactionManager()).orElse(null);
            return connection != null && connection.getConnection().getTransactionIsolation()
                    == TransactionDefinition.ISOLATION_READ_COMMITTED;
        } catch (SQLException | RuntimeException unavailable) {
            return false;
        }
    }

    private void record(String operation, String outcome, LiveRoundProgress progress) {
        try {
            metrics.counter("quizmaker.live.round", "operation", operation, "outcome", outcome, "format", "1")
                    .increment();
            if (progress == null || progress.round() == null || outcome.equals("replayed")) return;
            var round = progress.round();
            Instant enteredAt = progress.phase() == Phase.OPEN ? round.openedAt() : round.closedAt();
            double ageSeconds = Math.max(0, Duration.between(enteredAt, clock.instant()).toMillis()) / 1_000.0;
            metrics.summary("quizmaker.live.round.phase.age.seconds", "phase",
                    progress.phase().name().toLowerCase(Locale.ROOT), "format", "1").record(ageSeconds);
        } catch (RuntimeException ignored) {
            // Telemetry is independent of the authoritative transition.
        }
    }

    private record Next(int itemPosition, LiveRoundProgress progress) { }

    private record Outcome(LiveRoundProgress progress, String metric) { }
}
