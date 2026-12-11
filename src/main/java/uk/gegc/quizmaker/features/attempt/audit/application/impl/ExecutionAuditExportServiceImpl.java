package uk.gegc.quizmaker.features.attempt.audit.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditExportAuthority;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditExportService;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditSink;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.*;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditException;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditRepository;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditRepository.Delivery;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditRepository.Incident;
import static uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.DeliveryState.*;
import static uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditException.Reason.*;

@Service
public class ExecutionAuditExportServiceImpl implements ExecutionAuditExportService {
    private static final int BATCH_SIZE = 16;
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final Duration ALERT_LAG = Duration.ofMinutes(15);
    private static final Duration RETRY_WINDOW = Duration.ofDays(7);
    private static final List<Integer> WAIT_MINUTES = List.of(1, 5, 15, 60);
    private static final String METRIC = "attempt.audit.export";

    private final ExecutionAuditRepository repository;
    private final ExecutionAuditTransactions transactions;
    private final Clock clock;
    private final List<ExecutionAuditSink> sinks;
    private final List<ExecutionAuditExportAuthority> authorities;
    private final MeterRegistry metrics;
    private final AtomicInteger lagging = new AtomicInteger();

    public ExecutionAuditExportServiceImpl(ExecutionAuditRepository repository, PlatformTransactionManager manager,
                                           Clock clock, List<ExecutionAuditSink> sinks,
                                           List<ExecutionAuditExportAuthority> authorities, MeterRegistry metrics) {
        this.repository = repository;
        this.transactions = new ExecutionAuditTransactions(manager);
        this.clock = clock;
        this.sinks = List.copyOf(sinks);
        this.authorities = List.copyOf(authorities);
        this.metrics = metrics;
        metrics.gauge(METRIC + ".lagging", lagging);
    }

    @Override
    public void poll() {
        transactions.requireActive(false);
        if (sinks.size() != 1) return;
        var sink = sinks.get(0);
        UUID destination = Objects.requireNonNull(sink.installationId());
        refreshLag(destination);
        for (int index = 0; index < BATCH_SIZE; index++) {
            var claim = transactions.write(() -> claim(destination));
            if (claim == null) return;
            if (claim.terminal() != null) {
                increment(claim.terminal().name().toLowerCase(Locale.ROOT));
                continue;
            }
            var started = System.nanoTime();
            ExportResult result = now().isBefore(claim.latestStart()) ? deliver(sink, claim.evidence()) : null;
            var completion = transactions.write(() -> complete(claim, result));
            if (completion != null) {
                if (completion.openedIncident()) increment("lag_incident");
                String outcome = completion.state().name().toLowerCase(Locale.ROOT);
                increment(outcome);
                try {
                    metrics.timer(METRIC + ".duration", "outcome", outcome)
                            .record(Duration.ofNanos(System.nanoTime() - started));
                } catch (RuntimeException ignored) {
                    // Diagnostics do not change delivery outcomes.
                }
            }
        }
    }

    @Override
    public void monitorLag() {
        transactions.requireActive(false);
        if (sinks.size() != 1) return;
        refreshLag(Objects.requireNonNull(sinks.get(0).installationId()));
    }

    private synchronized void refreshLag(UUID destination) {
        var incident = transactions.write(() -> observeLag(destination, now()));
        lagging.set(incident.open() ? 1 : 0);
        if (incident.opened()) increment("lag_incident");
    }

    private Incident observeLag(UUID destination, Instant at) {
        return repository.refreshIncident(destination, at, at.minus(ALERT_LAG));
    }

    @Override
    public ExportStatus status(UUID factId, Scope scope) {
        transactions.requireActive(false);
        if (factId == null || scope == null) throw new ExecutionAuditException(DENIED);
        return transactions.write(() -> {
            authorize(scope);
            Instant retainedUntil = scopedRetention(factId, scope);
            var delivery = repository.lockDelivery(factId).orElseThrow(() -> new ExecutionAuditException(DENIED));
            if (!now().isBefore(retainedUntil)) throw new ExecutionAuditException(DENIED);
            return new ExportStatus(delivery.state(), delivery.availableAt());
        });
    }

    @Override
    public ManualReceipt requestManualExport(ManualExport request) {
        transactions.requireActive(false);
        if (request == null) throw new ExecutionAuditException(DENIED);
        return transactions.write(() -> manual(request));
    }

    private ManualReceipt manual(ManualExport request) {
        UUID operator = authorize(request.scope());
        Instant retainedUntil = scopedRetention(request.factId(), request.scope());
        var delivery = repository.lockDelivery(request.factId())
                .orElseThrow(() -> new ExecutionAuditException(DENIED));
        Instant at = now();
        if (!at.isBefore(retainedUntil)) throw new ExecutionAuditException(DENIED);
        var existing = repository.manualReceipt(request.commandId(), request.scope());
        if (existing.isPresent()) {
            var receipt = existing.get();
            if (!receipt.request().equals(request) || !receipt.operatorId().equals(operator)) {
                throw new ExecutionAuditException(CONFLICT);
            }
            return receipt;
        }
        if (delivery.state() != EXHAUSTED) throw new ExecutionAuditException(DENIED);
        return repository.enqueueManual(new ManualReceipt(request, operator, at));
    }

    private Instant scopedRetention(UUID factId, Scope scope) {
        return repository.lockRetention(factId, scope).orElseThrow(() -> new ExecutionAuditException(DENIED));
    }

    private UUID authorize(Scope scope) {
        if (authorities.size() != 1) throw new ExecutionAuditException(DENIED);
        return authorities.get(0).authorizeManualExport(scope)
                .orElseThrow(() -> new ExecutionAuditException(DENIED));
    }

    private Claim claim(UUID destination) {
        var locked = repository.lockDue(destination, now());
        if (locked.isEmpty()) return null;
        var delivery = locked.get();
        Evidence evidence;
        try {
            evidence = repository.evidence(delivery.factId())
                    .orElseThrow(() -> new ExecutionAuditException(CORRUPT_EVIDENCE));
        } catch (ExecutionAuditException failure) {
            if (failure.reason() != CORRUPT_EVIDENCE) throw failure;
            return noDelivery(delivery, QUARANTINED);
        }
        Instant at = now();
        if (!evidence.fact().scope().installationId().equals(destination)) return noDelivery(delivery, QUARANTINED);
        if (!retained(evidence, at)) return noDelivery(delivery, SOURCE_EXPIRED);

        Instant latestStart = evidence.fact().retainedUntil();
        if (delivery.state() == PENDING && delivery.firstFailureAt() != null) {
            Instant windowEnd = delivery.firstFailureAt().plus(RETRY_WINDOW);
            if (!at.isBefore(windowEnd)) return noDelivery(delivery, EXHAUSTED);
            latestStart = earlier(latestStart, windowEnd);
        }
        UUID token = UUID.randomUUID();
        repository.lease(delivery.factId(), token, earlier(at.plus(LEASE), latestStart));
        return new Claim(delivery.factId(), token, evidence, latestStart, null);
    }

    private Claim noDelivery(Delivery delivery, DeliveryState state) {
        String outcome = state == QUARANTINED ? ExportResult.UNEXPORTABLE.name() : state.name();
        repository.finish(delivery, state, null, delivery.firstFailureAt(), delivery.failures(), outcome);
        return new Claim(delivery.factId(), null, null, null, state);
    }

    private ExportResult deliver(ExecutionAuditSink sink, Evidence evidence) {
        try {
            return Objects.requireNonNullElse(sink.deliver(evidence), ExportResult.TEMPORARY_FAILURE);
        } catch (RuntimeException failure) {
            // The receiver may have accepted before the connection failed. Retry the same fact ID.
            return ExportResult.TEMPORARY_FAILURE;
        }
    }

    private Completion complete(Claim claim, ExportResult result) {
        var locked = repository.lockDelivery(claim.factId());
        if (locked.isEmpty() || !claim.token().equals(locked.get().token())) return null;
        var delivery = locked.get();
        Instant at = now();
        DeliveryState state;
        Instant firstFailure = delivery.firstFailureAt();
        Instant availableAt = null;
        int failures = delivery.failures();
        if (result == ExportResult.DELIVERED) {
            state = DELIVERED;
        } else if (!retained(claim.evidence(), at)) {
            state = SOURCE_EXPIRED;
        } else if (result == null) {
            state = EXHAUSTED;
        } else if (result == ExportResult.UNEXPORTABLE) {
            state = QUARANTINED;
        } else if (delivery.state() == MANUAL) {
            state = EXHAUSTED;
        } else {
            firstFailure = firstFailure == null ? at : firstFailure;
            failures++;
            Instant windowEnd = firstFailure.plus(RETRY_WINDOW);
            state = expiredWindow(firstFailure, at) ? EXHAUSTED : PENDING;
            if (state == PENDING) {
                var wait = Duration.ofMinutes(WAIT_MINUTES.get(Math.min(failures, WAIT_MINUTES.size()) - 1));
                availableAt = earlier(earlier(at.plus(wait), windowEnd), claim.evidence().fact().retainedUntil());
            }
        }
        // A send can cross the threshold and drain the only overdue item before the next observation.
        // Check while it is still pending. For manual retries the query uses the manual request time.
        var evidence = claim.evidence();
        boolean openedIncident = state != PENDING && retained(evidence, at)
                && !at.isBefore(evidence.recordedAt().plus(ALERT_LAG))
                && observeLag(evidence.fact().scope().installationId(), at).opened();
        repository.finish(delivery, state, availableAt, firstFailure, failures,
                state == SOURCE_EXPIRED || result == null ? state.name() : result.name());
        return new Completion(state, openedIncident);
    }

    private static boolean expiredWindow(Instant firstFailure, Instant at) {
        return firstFailure != null && !at.isBefore(firstFailure.plus(RETRY_WINDOW));
    }

    private static boolean retained(Evidence evidence, Instant at) {
        return at.isBefore(evidence.fact().retainedUntil());
    }

    private static Instant earlier(Instant left, Instant right) {
        return left.isBefore(right) ? left : right;
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private void increment(String outcome) {
        try {
            metrics.counter(METRIC, "outcome", outcome).increment();
        } catch (RuntimeException ignored) {
            // The durable delivery and incident rows remain authoritative.
        }
    }

    private record Claim(UUID factId, UUID token, Evidence evidence, Instant latestStart, DeliveryState terminal) { }
    private record Completion(DeliveryState state, boolean openedIncident) { }
}
