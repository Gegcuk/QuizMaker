package uk.gegc.quizmaker.features.recording.application.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.recording.application.*;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Fact;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Source;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingInspectionRepository;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Key;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Row;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.*;
import static uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Outcome.*;

@Service
@RequiredArgsConstructor
public class RecordingCleanupServiceImpl implements RecordingCleanupService {
    private static final int PAGE_SIZE = 100;
    private final RecordingTransactions transactions;
    private final RecordingSourceRepository rows;
    private final RecordingInspectionRepository inspections;
    private final Optional<RecordingLifecycleAuthority> lifecycle;
    private final Optional<RecordingStorage> storage;
    private final Clock clock;
    private final RecordingMetrics metrics;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void synchronize(Source source) {
        if (source == null) throw new Rejected(INVALID_INPUT);
        RecordingTransactions.safe(() -> {
            Row row = transactions.lock(new Key(source.ownerId(), source.scope(), source.recordingId(), source.revisionId()));
            if (row.receipt() == null || !source.equals(row.receipt().source())) throw new Rejected(INVALID_EVIDENCE);
            return refresh(row);
        });
    }

    private boolean refresh(Row row) {
        Fact last = row.fact();
        Fact next = lifecycle.orElseThrow().lock(last.source());
        if (next == null || next.schema() != 1 || !last.source().equals(next.source()) || next.outcome() == null
                || (next.outcome() == DELIVERED) != (next.transcriptId() != null)) throw new Rejected(INVALID_EVIDENCE);
        if (next.version() < last.version() || (next.version() == last.version() && !last.equals(next))) {
            throw new Rejected(CONFLICT);
        }
        Instant now = clock.instant();
        if (now.isBefore(last.source().uploadedAt())) throw new Rejected(INVALID_EVIDENCE);
        boolean expired = !now.isBefore(row.receipt().expiresAt());
        if ((last.outcome() == PENDING || last.outcome() == FAILED) && next.outcome() == RUNNING) {
            if (expired) throw new Rejected(EXPIRED);
            if (last.recoveryRequired()) throw new Rejected(BUSY);
        }
        if (row.deleting() || row.gone()) {
            if (!last.equals(next)) throw new Rejected(CONFLICT);
            return row.deleting();
        }
        if (!last.equals(next)) {
            boolean allowed = switch (last.outcome()) {
                case PENDING -> next.outcome() == PENDING || next.outcome() == INVALID
                        || next.outcome() == CANCELLED || next.outcome() == RUNNING;
                case FAILED -> next.outcome() == FAILED || next.outcome() == RUNNING;
                case RUNNING, UNKNOWN -> next.outcome() != PENDING;
                case INVALID, CANCELLED, DELIVERED -> last.outcome() == next.outcome()
                        && Objects.equals(last.transcriptId(), next.transcriptId());
            };
            if (!allowed) throw new Rejected(CONFLICT);
        }
        boolean delete = !next.recoveryRequired() && switch (next.outcome()) {
            case PENDING, FAILED -> expired;
            case RUNNING, UNKNOWN -> false;
            case CANCELLED, INVALID, DELIVERED -> true;
        };
        if (delete || !last.equals(next)) rows.apply(row.key(), next, delete);
        return delete;
    }

    @Override public Batch sweep(Cursor after, int limit) {
        if (limit < 1 || (after != null &&
                (after.dueAt() == null || after.sequence() < 1))) throw new Rejected(INVALID_INPUT);
        int page = Math.min(limit, PAGE_SIZE);
        var candidates = transactions.run(() -> rows.due(after, clock.instant(), page + 1));
        int count = Math.min(candidates.size(), page);
        metrics.backlog(candidates.size());
        int deleted = 0;
        for (int i = 0; i < count; i++) {
            var key = candidates.get(i).key();
            String outcome;
            try (var guard = storage.orElseThrow().tryAcquire(key.revision()).orElse(null)) {
                if (guard == null) outcome = "BUSY";
                else if (transactions.run(() -> prepare(key))) {
                    // DELETE is irreversible and durable before I/O. Retry the exact generation after an outage.
                    guard.delete();
                    transactions.run(() -> { rows.deleted(key); return null; });
                    deleted++;
                    outcome = "DELETED";
                } else outcome = "STALE";
            } catch (Rejected failure) {
                outcome = failure.reason().name();
            } catch (IOException | RuntimeException failure) {
                outcome = "UNAVAILABLE";
            }
            metrics.cleanup(outcome);
        }
        Cursor next = candidates.size() > page ? candidates.get(count - 1).cursor() : null;
        return new Batch(next, count, deleted, count - deleted);
    }

    private boolean prepare(Key key) {
        Row row = transactions.lock(key);
        if (row.gone()) return false;
        if (row.deleting()) return true;
        if (row.writing()) {
            // We own the storage guard. No active writer can still publish this claim.
            rows.abort(key);
            return true;
        }
        // Before confirmation, the inspection and its source version commit together.
        // Older receipts and subsequent lifecycle writers still require their own evidence.
        if (row.fact().outcome() == PENDING && !row.fact().recoveryRequired()
                && !clock.instant().isBefore(row.receipt().expiresAt())) {
            var inspection = inspections.lock(key.revision());
            if (inspection.isPresent() && inspection.get().version() == row.fact().version()) {
                var job = inspection.get();
                if (job.state() == RecordingInspectionService.State.INVALID_SOURCE) throw new Rejected(INVALID_EVIDENCE);
                inspections.save(key.revision(), job.finish(RecordingInspectionService.State.EXPIRED,
                        java.util.List.of(), null, null));
                rows.apply(key, new Fact(1, row.receipt().source(), job.version() + 1,
                        PENDING, false, null), true);
                return true;
            }
        }
        return refresh(row);
    }
}
