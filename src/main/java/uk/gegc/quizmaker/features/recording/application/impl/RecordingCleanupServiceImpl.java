package uk.gegc.quizmaker.features.recording.application.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.recording.application.*;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Fact;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.Intent;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.Removal;
import uk.gegc.quizmaker.features.recording.application.RecordingRetentionAuthority.Action;
import uk.gegc.quizmaker.features.recording.application.RecordingRetentionAuthority.Grant;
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
    private final RecordingRecoveryService recovery;
    private final Optional<RecordingRemovalJournal> journal;
    private final RecordingRemovalWriter writer;
    private final RecordingMetrics metrics;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void synchronize(Source source) {
        if (source == null) throw new Rejected(INVALID_INPUT);
        RecordingTransactions.safe(() -> {
            recovery.requireReady(source.ownerId(), source.scope());
            Row row = transactions.lock(new Key(source.ownerId(), source.scope(), source.recordingId(), source.revisionId()));
            if (row.receipt() == null || !source.equals(row.receipt().source())) throw new Rejected(INVALID_EVIDENCE);
            return refresh(row, false);
        });
    }

    private boolean refresh(Row row, boolean preview) {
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
        if (!preview && (delete || !last.equals(next))) rows.apply(row.key(), next, delete);
        return delete;
    }

    @Override public Preview preview(Cursor after, int limit) {
        var batch = scan(after, limit, true);
        return new Preview(batch.next(), batch.examined(), batch.deleted(), batch.deferred());
    }

    @Override public Batch sweep(Cursor after, int limit) {
        return scan(after, limit, false);
    }

    private Batch scan(Cursor after, int limit, boolean preview) {
        if (limit < 1 || (after != null &&
                (after.dueAt() == null || after.sequence() < 1))) throw new Rejected(INVALID_INPUT);
        int page = Math.min(limit, PAGE_SIZE);
        var candidates = transactions.run(() -> {
            writer.requireInventory(preview);
            return rows.due(after, clock.instant(), page + 1);
        });
        int count = Math.min(candidates.size(), page);
        metrics.backlog(candidates.size());
        int deleted = 0;
        for (int i = 0; i < count; i++) {
            var key = candidates.get(i).key();
            String outcome;
            try (var guard = storage.orElseThrow().tryAcquire(key.revision()).orElse(null)) {
                if (guard == null) outcome = "BUSY";
                else {
                    Plan plan = transactions.run(() -> plan(key, preview));
                    if (plan == null) outcome = "STALE";
                    else {
                        if (!preview) remove(key, guard, plan);
                        deleted++;
                        outcome = preview ? "ELIGIBLE" : "DELETED";
                    }
                }
            } catch (Rejected failure) {
                outcome = failure.reason().name();
            } catch (IOException | RuntimeException failure) {
                outcome = "UNAVAILABLE";
            }
            if (preview) metrics.recovery("PREVIEW_" + outcome, null, clock.instant());
            else metrics.cleanup(outcome);
        }
        Cursor next = candidates.size() > page ? candidates.get(count - 1).cursor() : null;
        return new Batch(next, count, deleted, count - deleted);
    }

    private record Plan(Intent intent, Grant grant) {}

    private Plan plan(Key key, boolean preview) {
        recovery.requireReady(key.owner(), key.scope());
        Row row = preview ? rows.lock(key.owner(), key.recording()).filter(r -> key.equals(r.key()))
                .orElseThrow(() -> new Rejected(INVALID_EVIDENCE)) : transactions.lock(key);
        var grant = writer.grant(key, preview ? Action.PREVIEW : Action.REMOVE);
        // Interrupted, unpublished staging writes are excluded from restorable copies.
        if (row.receipt() == null) return prepare(row, preview) ? new Plan(null, grant) : null;
        if (journal.isEmpty()) throw new Rejected(UNAVAILABLE);
        if (!prepare(row, preview)) return null;
        if (preview && !row.deleting()) return new Plan(null, grant);
        return new Plan(writer.prepare(preview ? row : transactions.lock(key), grant, preview), grant);
    }

    private void remove(Key key, RecordingStorage.Guard guard, Plan plan) throws IOException {
        if (plan.intent() == null) {
            guard.delete();
            transactions.run(() -> { rows.deleted(key); return null; });
            return;
        }
        Intent intent = plan.intent();
        var history = journal.orElseThrow();
        history.begin(intent);
        transactions.run(() -> {
            recovery.requireReady(key.owner(), key.scope());
            Row current = transactions.lock(key);
            var grant = writer.grant(key, Action.REMOVE);
            writer.recheck(current, grant, intent, plan.grant());
            return null;
        });
        // The durable DELETE fence now owns the exact generation. I/O never holds a MySQL lock.
        Instant erased = guard.erase();
        if (erased == null || erased.isBefore(intent.startedAt()) || erased.isAfter(clock.instant())) {
            throw new Rejected(INVALID_EVIDENCE);
        }
        Removal removal = new Removal(intent, erased);
        history.complete(removal);
        transactions.run(() -> {
            recovery.requireReady(key.owner(), key.scope());
            Row current = transactions.lock(key);
            var grant = writer.grant(key, Action.REMOVE);
            var terminal = writer.recheck(current, grant, intent, plan.grant());
            if (terminal != null) inspections.save(key.revision(), terminal);
            rows.deleted(key);
            writer.finish(grant, removal, false);
            return null;
        });
    }

    private boolean prepare(Row row, boolean preview) {
        Key key = row.key();
        if (row.gone()) return false;
        if (row.deleting()) return true;
        if (row.writing()) {
            // We own the storage guard. No active writer can still publish this claim.
            if (!preview) rows.abort(key);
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
                if (preview) return true;
                inspections.save(key.revision(), job.finish(RecordingInspectionService.State.EXPIRED,
                        java.util.List.of(), null, null));
                rows.apply(key, new Fact(1, row.receipt().source(), job.version() + 1,
                        PENDING, false, null), true);
                return true;
            }
        }
        return refresh(row, preview);
    }
}
