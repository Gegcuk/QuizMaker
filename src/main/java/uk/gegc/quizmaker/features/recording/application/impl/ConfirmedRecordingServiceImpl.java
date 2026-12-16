package uk.gegc.quizmaker.features.recording.application.impl;

import lombok.RequiredArgsConstructor;
import org.apache.commons.io.input.ProxyInputStream;
import org.springframework.stereotype.Service;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote;
import uk.gegc.quizmaker.features.conversion.application.RecordingConversionService;
import uk.gegc.quizmaker.features.conversion.application.RecordingConverter.*;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;
import uk.gegc.quizmaker.features.conversion.config.RecordingMimeProperties;
import uk.gegc.quizmaker.features.recording.application.*;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.features.recording.application.RecordingRoutingAuthority.Execution;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Source;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingInspectionRepository;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository;
import uk.gegc.quizmaker.features.user.application.TranscriptionAccess;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.util.Optional;

import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.*;
import static uk.gegc.quizmaker.features.recording.application.RecordingInspectionService.State.READY;
import static uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Outcome.RUNNING;

@Service
@RequiredArgsConstructor
public class ConfirmedRecordingServiceImpl implements ConfirmedRecordingService {
    private final RecordingTransactions transactions;
    private final RecordingRecoveryService recovery;
    private final TranscriptionAccess access;
    private final Optional<RecordingScopeAuthority> scopes;
    private final RecordingSourceRepository sources;
    private final RecordingInspectionRepository inspections;
    private final Optional<RecordingRoutingAuthority> authority;
    private final Optional<RecordingStorage> storage;
    private final RecordingConversionService conversion;
    private final RecordingMimeProperties types;
    private final RecordingLimitsProperties limits;
    private final Clock clock;
    private final RecordingMetrics metrics;

    private record Route(Execution execution, Stage stage, long bytes) {
        @Override public String toString() { return "RecordingRoute[redacted]"; }
    }

    @Override public Conversion convert(Claim claim) {
        long start = System.nanoTime();
        try {
            if (claim == null || claim.stageId() == null || claim.claimId() == null) throw new Rejected(INVALID_INPUT);
            Route route = transactions.run(() -> {
                Source source = authority.orElseThrow().locate(claim).orElseThrow(() -> new Rejected(DENIED));
                return lock(claim, source);
            });
            Conversion result = convert(route);
            metrics.routed(result.status().name(), System.nanoTime() - start);
            return result;
        } catch (Rejected rejected) {
            metrics.routed(rejected.reason().name(), System.nanoTime() - start);
            throw new Rejected(rejected.reason());
        }
    }

    private Route lock(Claim claim, Source source) {
        access.requireWorkerGrant(source.ownerId());
        var scope = scopes.orElseThrow().lockCurrent(source.ownerId()).orElseThrow(() -> new Rejected(DENIED));
        if (!scope.equals(source.scope())) throw new Rejected(DENIED);
        recovery.requireReady(source.ownerId(), scope);
        var row = sources.lock(source.ownerId(), source.recordingId()).orElseThrow(() -> new Rejected(DENIED));
        if (row.receipt() == null || !source.equals(row.receipt().source()) || row.deleting() || row.gone()) {
            throw new Rejected(DENIED);
        }
        if (row.fact().outcome() != RUNNING || row.fact().recoveryRequired()) throw new Rejected(CONFLICT);
        var job = inspections.lock(source.revisionId()).orElseThrow(() -> new Rejected(INVALID_EVIDENCE));
        if (job.state() != READY || job.version() >= row.fact().version()) throw new Rejected(CONFLICT);
        if (!types.allows(job.media().format(), job.media().mime())) throw new Rejected(UNAVAILABLE);

        Execution execution = authority.orElseThrow().lock(claim).orElseThrow(() -> new Rejected(DENIED));
        var selected = new TranscriptionQuote.Source(source.ownerId(), source.recordingId(), source.revisionId(),
                job.stream(), job.duration(), source.uploadedAt(), row.receipt().expiresAt());
        if (!claim.equals(execution.claim()) || !row.fact().equals(execution.lifecycle())
                || job.version() != execution.inspectionVersion() || !execution.fundedFor(selected)) {
            throw new Rejected(INVALID_EVIDENCE);
        }
        // Only confirmation must precede upload expiry. Execution retains its original budget.
        var deadline = execution.firstStartedAt().plus(limits.stageBudget());
        var now = clock.instant();
        if (now.isBefore(execution.firstStartedAt())) throw new Rejected(INVALID_EVIDENCE);
        if (!now.isBefore(deadline)) throw new Rejected(EXPIRED);
        Stage stage = new Stage(source.recordingId(), source.revisionId(), job.media().format(), job.media().mime(),
                job.stream(), claim.stageId(), execution.configuration(), deadline);
        return new Route(execution, stage, row.receipt().bytes());
    }

    private void recheck(Route expected) {
        var execution = expected.execution();
        if (!expected.equals(lock(execution.claim(), execution.lifecycle().source()))) throw new Rejected(CONFLICT);
    }

    private Conversion convert(Route route) {
        Conversion result = null;
        try (var guard = storage.orElseThrow().tryAcquire(route.stage().sourceRevisionId())
                .orElseThrow(() -> new Rejected(BUSY));
             var original = guard.open()) {
            transactions.run(() -> {
                recheck(route);
                return null;
            });
            var input = new RecordingInput(original, route.bytes());
            result = conversion.convertRecording(route.stage(), input, segment -> resolve(route, input, segment));
            if (result == null) throw new Rejected(UNAVAILABLE);
            return result;
        } catch (IOException | RuntimeException failure) {
            // Closing a private reader can fail after dispatch. Never discard known parts or uncertain acceptance.
            if (result != null) return result;
            throw new Rejected(failure instanceof Rejected rejected ? rejected.reason() : UNAVAILABLE);
        }
    }

    private Decision resolve(Route route, RecordingInput input, Segment segment) {
        if (!route.stage().equals(segment.stage())) throw new Rejected(INVALID_EVIDENCE);
        // The converter stages through EOF before resolving any segment.
        if (!input.complete) throw new Rejected(UNAVAILABLE);
        try {
            return transactions.run(() -> {
                recheck(route);
                // The converter checks its budget before sending a new dispatch and after retaining a saved part.
                return authority.orElseThrow().resolve(route.execution(), segment);
            });
        } catch (Rejected rejected) {
            // Translate expiry only after rollback. Earlier parts still belong to the converter.
            if (rejected.reason() == EXPIRED) return Stop.DEADLINE;
            throw rejected;
        }
    }

    /** A partial or oversized storage read is an I/O failure, even when the prefix is decodable. */
    private static final class RecordingInput extends ProxyInputStream {
        private long remaining;
        private boolean complete;

        RecordingInput(InputStream original, long bytes) {
            super(original);
            remaining = bytes;
        }

        @Override protected void afterRead(int count) throws IOException {
            if (count < 0) {
                if (remaining != 0) throw new IOException("Incomplete recording read");
                complete = true;
            } else {
                remaining -= count;
                if (remaining < 0) throw new IOException("Oversized recording read");
            }
        }
    }
}
