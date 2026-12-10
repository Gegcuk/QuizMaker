package uk.gegc.quizmaker.features.live.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.auth.application.AuthSessionService;
import uk.gegc.quizmaker.features.live.application.LiveEventSubscription;
import uk.gegc.quizmaker.features.live.application.LiveEventTransport;
import uk.gegc.quizmaker.features.live.application.LiveResumeService;
import uk.gegc.quizmaker.features.live.config.LiveJoinProperties;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundOutboxRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundOutboxRepository.TransportAcceptance;

import java.util.ArrayDeque;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.NOT_FOUND;
import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.UNAUTHENTICATED;
import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.UNAVAILABLE;

@Service
@ConditionalOnProperty(name = {LiveEventSubscription.ENABLED, LiveJoinProperties.ENABLED,
        LiveResumeService.HTTP_ENABLED, "quizmaker.live.outbox.enabled"}, havingValue = "true")
public class LiveSseTransport implements LiveEventTransport, LiveEventSubscription {
    private final LiveRoundOutboxRepository outbox;
    private final LiveSnapshotProjection projection;
    private final AuthSessionService auth;
    private final TransactionTemplate transaction;
    private final Executor writers;
    private final MeterRegistry metrics;
    private final ConcurrentMap<UUID, Room> rooms = new ConcurrentHashMap<>();

    public LiveSseTransport(LiveRoundOutboxRepository outbox, LiveSnapshotProjection projection,
                            AuthSessionService auth, PlatformTransactionManager manager,
                            @Qualifier("liveSseWriters") Executor writers, MeterRegistry metrics) {
        this.outbox = outbox;
        this.projection = projection;
        this.auth = auth;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.writers = writers;
        this.metrics = metrics;
    }

    @Override
    public Runnable participant(UUID sessionId, String accessToken, String grant, Sink sink) {
        return subscribe(sessionId, () -> authorize(accessToken, () -> projection.participant(sessionId, grant)), sink);
    }

    @Override
    public Runnable host(UUID quizId, UUID sessionId, String accessToken, Sink sink) {
        return subscribe(sessionId, () -> authorize(accessToken, () -> projection.host(quizId, sessionId)), sink);
    }

    private Runnable subscribe(UUID sessionId, Runnable checkAccess, Sink sink) {
        var connection = new Connection(sessionId, checkAccess, sink);
        try {
            checkAccess.run();
        } catch (LiveAdmissionException denied) {
            record(denied.reason() == UNAVAILABLE ? "unavailable" : "denied");
            throw denied;
        }
        rooms.compute(sessionId, (id, existing) -> {
            var room = existing == null ? new Room() : existing;
            room.connections.add(connection);
            return room;
        });
        connection.startWriter();
        record("subscribed");
        return connection::detach;
    }

    private void authorize(String accessToken, Runnable checkScope) {
        if (accessToken == null) throw new LiveAdmissionException(UNAUTHENTICATED);
        var previous = SecurityContextHolder.getContext();
        try {
            var current = auth.authenticateAccessToken(accessToken);
            if (current == null) throw new LiveAdmissionException(UNAUTHENTICATED);
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(current);
            SecurityContextHolder.setContext(context);
            transaction.executeWithoutResult(status -> checkScope.run());
        } catch (LiveAdmissionException known) {
            if (known.reason() == NOT_FOUND || known.reason() == UNAUTHENTICATED) throw known;
            throw new LiveAdmissionException(UNAVAILABLE);
        } catch (RuntimeException unavailable) {
            throw new LiveAdmissionException(UNAVAILABLE);
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    @Override
    public Result publish(UUID sessionId, Event event) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Live transport requires transaction ownership");
        }
        var room = rooms.get(sessionId);
        if (room == null) return accept(sessionId, event) == TransportAcceptance.MISSING
                ? Result.PERMANENT_FAILURE : Result.ACCEPTED;
        // Serialize handoff for this room without waiting on any HTTP writer.
        synchronized (room) {
            TransportAcceptance accepted;
            try {
                accepted = accept(sessionId, event);
            } catch (RuntimeException uncertain) {
                // Acceptance may already have committed. Reconnect recovers from the HTTP snapshot.
                room.connections.forEach(Connection::stop);
                throw new IllegalStateException("Live transport acceptance is uncertain");
            }
            if (accepted == TransportAcceptance.FIRST) {
                room.connections.forEach(connection -> connection.offer(() -> connection.sink.event(event)));
            }
            return accepted == TransportAcceptance.MISSING ? Result.PERMANENT_FAILURE : Result.ACCEPTED;
        }
    }

    private TransportAcceptance accept(UUID sessionId, Event event) {
        return transaction.execute(status ->
                outbox.acceptForTransport(sessionId, event.sequence(), event.eventId(), event.formatVersion()));
    }

    @Scheduled(fixedDelay = 15_000, scheduler = "liveSseHeartbeatScheduler")
    public void keepAlive() {
        rooms.values().forEach(room -> room.connections.forEach(Connection::keepAlive));
    }

    private void record(String outcome) {
        try {
            metrics.counter("quizmaker.live.sse.connection", "outcome", outcome).increment();
        } catch (RuntimeException ignored) {
            // Metrics cannot affect stream eligibility.
        }
    }

    private final class Room {
        private final Set<Connection> connections = ConcurrentHashMap.newKeySet();
    }

    private final class Connection {
        private final UUID sessionId;
        private final Runnable checkAccess;
        private final Sink sink;
        private final ArrayDeque<Runnable> pending = new ArrayDeque<>();
        private boolean writing;
        private boolean stopped;

        private Connection(UUID sessionId, Runnable checkAccess, Sink sink) {
            this.sessionId = sessionId;
            this.checkAccess = checkAccess;
            this.sink = sink;
            pending.add(sink::ready);
        }

        private void keepAlive() {
            synchronized (this) {
                if (writing || stopped) return;
            }
            offer(sink::keepAlive);
        }

        private void offer(Runnable send) {
            boolean overflow;
            synchronized (this) {
                if (stopped) return;
                overflow = pending.size() == LiveResumeService.MAX_EVENTS;
                if (!overflow) pending.add(send);
            }
            if (overflow) {
                record("overloaded");
                stop();
                return;
            }
            startWriter();
        }

        private void startWriter() {
            synchronized (this) {
                if (writing || stopped) return;
                writing = true;
            }
            try {
                writers.execute(this::drain);
            } catch (RejectedExecutionException rejected) {
                record("overloaded");
                finish();
            }
        }

        private void drain() {
            while (true) {
                Runnable send;
                synchronized (this) {
                    if (stopped) break;
                    send = pending.poll();
                    if (send == null) {
                        writing = false;
                        return;
                    }
                }
                try {
                    checkAccess.run();
                    synchronized (this) {
                        if (stopped) break;
                    }
                    send.run();
                } catch (LiveAdmissionException denied) {
                    record(denied.reason() == UNAVAILABLE ? "unavailable" : "denied");
                    break;
                } catch (RuntimeException disconnected) {
                    record("disconnected");
                    break;
                }
            }
            finish();
        }

        private void stop() {
            boolean closeNow;
            synchronized (this) {
                closeNow = !writing;
                stopped = true;
                pending.clear();
            }
            if (closeNow) finish();
        }

        private void finish() {
            detach();
            try {
                sink.close();
            } catch (RuntimeException ignored) {
                // The servlet container may have already completed the response.
            }
        }

        private void detach() {
            synchronized (this) {
                stopped = true;
                pending.clear();
            }
            rooms.computeIfPresent(sessionId, (id, room) -> {
                room.connections.remove(this);
                return room.connections.isEmpty() ? null : room;
            });
        }
    }
}
