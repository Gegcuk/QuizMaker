package uk.gegc.quizmaker.features.live.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.live.application.LiveEventTransport;
import uk.gegc.quizmaker.features.live.application.LiveResumeService;
import uk.gegc.quizmaker.features.live.application.impl.LiveResumeCursor.Role;
import uk.gegc.quizmaker.features.live.application.impl.LiveResumeCursor.Scope;
import uk.gegc.quizmaker.features.live.application.impl.LiveSnapshotProjection.AuthorizedSnapshot;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundException;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession;
import uk.gegc.quizmaker.features.live.domain.model.LiveSessionException;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundOutboxRepository;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.INVALID;
import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.UNAVAILABLE;
import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.UNSUPPORTED_TRANSACTION;
import static uk.gegc.quizmaker.features.live.domain.model.LiveRoundException.Reason.UNSUPPORTED_EVENT_VERSION;

@Service
@ConditionalOnProperty(name = LiveResumeService.HTTP_ENABLED, havingValue = "true")
public class LiveResumeServiceImpl implements LiveResumeService {
    private final LiveSnapshotProjection projection;
    private final LiveRoundOutboxRepository outbox;
    private final LiveResumeCursor cursors;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    LiveResumeServiceImpl(LiveSnapshotProjection projection, LiveRoundOutboxRepository outbox,
                          LiveResumeCursor cursors, Clock clock, MeterRegistry metrics,
                          PlatformTransactionManager manager) {
        this.projection = projection;
        this.outbox = outbox;
        this.cursors = cursors;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public Result participant(UUID sessionId, String grant, String cursor) {
        return read(sessionId, Role.PARTICIPANT, cursor, () -> projection.participant(sessionId, grant));
    }

    @Override
    public Result host(UUID quizId, UUID sessionId, String cursor) {
        if (quizId == null) throw new LiveAdmissionException(INVALID);
        return read(sessionId, Role.HOST, cursor, () -> projection.host(quizId, sessionId));
    }

    private Result read(UUID sessionId, Role role, String token, Supplier<AuthorizedSnapshot> project) {
        if (sessionId == null) throw new LiveAdmissionException(INVALID);
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new LiveAdmissionException(UNSUPPORTED_TRANSACTION);
        }
        try {
            var outcome = transaction.execute(status -> {
                var authorized = project.get();
                return resume(new Scope(sessionId, authorized.subject(), role), token, authorized.snapshot());
            });
            record(outcome.metric(), outcome.lagSeconds());
            return outcome.result();
        } catch (LiveAdmissionException failure) {
            String outcome = switch (failure.reason()) {
                case NOT_FOUND -> "denied";
                case UNAVAILABLE -> "unavailable";
                default -> "failed";
            };
            record(outcome, null);
            throw failure;
        } catch (LiveRoundException | LiveSessionException | DataAccessException | TransactionException failure) {
            boolean unsupportedTransition = failure instanceof LiveRoundException roundFailure
                    && roundFailure.reason() == UNSUPPORTED_EVENT_VERSION;
            record(unsupportedTransition ? "unsupported_transition_version" : "unavailable", null);
            throw new LiveAdmissionException(UNAVAILABLE);
        }
    }

    private Outcome resume(Scope scope, String token, Snapshot snapshot) {
        Instant now = clock.instant();
        long through = snapshot.roundVersion();
        Cursor next = cursors.issue(scope, through, now);
        if (token == null) return fallback(snapshot, next, "snapshot");

        var decoded = cursors.position(scope, token, now);
        if (decoded.isEmpty() || decoded.getAsLong() > through) return fallback(snapshot, next, "cursor_reset");

        // Lobby creation and session start have versions 0 and 1. Only round transitions have events.
        long after = Math.min(through, Math.max(LiveSession.STARTED_VERSION, decoded.getAsLong()));
        long count = through - after;
        if (count > MAX_EVENTS) return fallback(snapshot, next, "window_exceeded");
        if (count == 0) return new Outcome(new Result(Mode.REPLAY, snapshot, next, List.of()), "replay", null);

        var stored = outbox.replay(scope.session(), after, through, MAX_EVENTS);
        if (stored.size() != count) return fallback(snapshot, next, "gap");
        long expected = after + 1;
        for (var event : stored) {
            if (event.sequence() != expected++) return fallback(snapshot, next, "gap");
            if (event.formatVersion() != LiveRoundOutboxRepository.FORMAT_VERSION) {
                return fallback(snapshot, next, "unsupported_version");
            }
        }
        var events = stored.stream().map(event -> new LiveEventTransport.Event(event.eventId(), event.sequence(),
                event.formatVersion(), LiveEventTransport.Type.ROUND_STATE_CHANGED)).toList();
        double lagSeconds = stored.get(0).ageMicros() / 1_000_000.0;
        return new Outcome(new Result(Mode.REPLAY, snapshot, next, events), "replay", lagSeconds);
    }

    private static Outcome fallback(Snapshot snapshot, Cursor next, String metric) {
        return new Outcome(new Result(Mode.SNAPSHOT, snapshot, next, List.of()), metric, null);
    }

    private void record(String outcome, Double lagSeconds) {
        try {
            metrics.counter("quizmaker.live.resume.read", "outcome", outcome, "format", "1").increment();
            if (lagSeconds != null) metrics.summary("quizmaker.live.resume.oldest.event.lag.seconds", "format", "1")
                    .record(lagSeconds);
        } catch (RuntimeException ignored) {
            // Metrics must not change the outcome of an authorized read.
        }
    }

    private record Outcome(Result result, String metric, Double lagSeconds) { }
}
