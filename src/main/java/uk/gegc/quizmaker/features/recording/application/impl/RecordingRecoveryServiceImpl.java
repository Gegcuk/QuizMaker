package uk.gegc.quizmaker.features.recording.application.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import uk.gegc.quizmaker.features.recording.application.*;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.*;
import uk.gegc.quizmaker.features.recording.application.RecordingRestoreContext.Window;
import uk.gegc.quizmaker.features.recording.application.RecordingRetentionAuthority.Action;
import uk.gegc.quizmaker.features.recording.application.RecordingRetentionAuthority.Grant;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.*;
import uk.gegc.quizmaker.features.recording.domain.RecordingHistory;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingInspectionRepository;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingInspectionRepository.Job;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingRecoveryRepository;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingRecoveryRepository.Checkpoint;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Key;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.*;
import static uk.gegc.quizmaker.features.recording.application.RecordingRecoveryService.State.*;
import static uk.gegc.quizmaker.features.recording.domain.RecordingHistory.require;

@Service
@RequiredArgsConstructor
public class RecordingRecoveryServiceImpl implements RecordingRecoveryService {
    private final Optional<RecordingRestoreContext> context;
    private final Optional<RecordingRemovalJournal> journal;
    private final Optional<RecordingRetentionAuthority> authority;
    private final Optional<RecordingStorage> storage;
    private final RecordingRecoveryRepository records;
    private final RecordingSourceRepository sources;
    private final RecordingInspectionRepository inspections;
    private final RecordingTransactions transactions;
    private final RecordingRemovalWriter writer;
    private final RecordingMetrics metrics;
    private final Clock clock;

    private List<Window> windows(UUID owner) {
        var windows = List.copyOf(context.orElseThrow().lockWindows(owner));
        for (Window window : windows) RecordingHistory.binding(window, owner);
        require(windows.stream().map(Window::scope).distinct().count() == windows.size());
        require(windows.stream().map(Window::restoreId).distinct().count() == windows.size());
        return windows;
    }

    private State readiness(UUID owner, Scope scope) {
        var affected = windows(owner).stream().filter(w -> scope == null || scope.equals(w.scope())).toList();
        if (affected.isEmpty()) return NOT_APPLICABLE;
        var checkpoints = records.checkpoints(affected.stream().map(Window::restoreId).toList());
        return affected.stream().allMatch(w -> RecordingHistory.complete(w, checkpoints.get(w.restoreId())))
                ? COMPLETE : PENDING;
    }

    @Override public void requireReady(UUID owner, Scope scope) {
        if (RecordingTransactions.safe(() -> readiness(owner, scope)) == PENDING) throw new Rejected(UNAVAILABLE);
    }

    @Override public void requireCurrent(Snapshot snapshot) {
        Source source = snapshot.source();
        State state = RecordingTransactions.safe(() -> readiness(source.ownerId(), source.scope()));
        if (state == PENDING) throw new Rejected(UNAVAILABLE);
        // A workflow projection restored from an older snapshot cannot offer an erased original.
        if (state == COMPLETE) {
            var row = sources.lock(source.ownerId(), source.recordingId()).orElseThrow(() -> new Rejected(DENIED));
            require(row.receipt() != null && source.equals(row.receipt().source()));
            if (row.gone() || row.deleting()) {
                require(row.fact().version() == snapshot.stageVersion() && switch (row.fact().outcome()) {
                    case DELIVERED -> snapshot.stage() instanceof Published published
                            && row.fact().transcriptId().equals(published.transcriptId());
                    case CANCELLED -> snapshot.stage() == Step.CANCELLED;
                    case INVALID -> snapshot.stage() == Step.INVALID_SOURCE;
                    case FAILED, PENDING -> snapshot.stage() == Step.EXPIRED;
                    default -> false;
                });
            }
        }
    }

    @Override public Progress progress(Key key) {
        if (key == null) throw new Rejected(INVALID_INPUT);
        return transactions.run(() -> {
            writer.grant(key, Action.REPORT);
            State replay = readiness(key.owner(), key.scope());
            var row = transactions.lock(key);
            var receipt = records.receipt(key.revision()).orElse(null);
            var erased = receipt == null ? null : receipt.erasedAt();
            if (receipt != null) {
                require(receipt.version() == row.fact().version() && (erased == null ? row.deleting() : row.gone()));
                RecordingHistory.validate(new Intent(row.fact(), receipt.policy(), receipt.protection(), receipt.startedAt()));
            }
            return new Progress(row.gone() && erased != null ? COMPLETE : PENDING, replay,
                    PENDING, erased, erased == null ? null : erased.plus(Duration.ofDays(30)));
        });
    }

    private record Position(Window window, String binding, Checkpoint prior) {
        long index() { return prior == null ? window.after() : prior.position(); }
        String next() { return prior == null ? window.root() : prior.next(); }
        boolean complete() { return RecordingHistory.complete(window, prior); }
    }

    private Position position(UUID owner, UUID restoreId) {
        var window = windows(owner).stream().filter(w -> restoreId.equals(w.restoreId()))
                .findFirst().orElseThrow(() -> new Rejected(DENIED));
        if (!authority.orElseThrow().lockReplay(window)) throw new Rejected(DENIED);
        String binding = RecordingHistory.binding(window, owner);
        var prior = records.lockCheckpoint(restoreId).orElse(null);
        if (prior != null && !binding.equals(prior.binding())) throw new Rejected(CONFLICT);
        var position = new Position(window, binding, prior);
        require(position.index() >= window.after() && position.index() <= window.through()
                && (position.index() == window.through()) == RecordingHistory.END.equals(position.next()));
        return position;
    }

    @Override public boolean replay(UUID owner, UUID restoreId, int limit) {
        if (owner == null || restoreId == null || limit < 1) throw new Rejected(INVALID_INPUT);
        try {
            for (int i = 0; i < Math.min(limit, 100); i++) {
                Position cursor = transactions.run(() -> {
                    var current = position(owner, restoreId);
                    if (!current.complete() && current.index() == current.window().through()) {
                        // Only the trusted control plane can certify an empty interval.
                        records.advance(restoreId, null, new Checkpoint(current.binding(), current.index(), current.next()));
                        return position(owner, restoreId);
                    }
                    return current;
                });
                if (cursor.complete()) return true;
                if (apply(cursor)) {
                    metrics.recovery("COMPLETE", null, clock.instant());
                    return true;
                }
            }
            return false;
        } catch (Rejected failure) {
            metrics.recovery(failure.reason().name(), null, clock.instant());
            throw new Rejected(failure.reason());
        } catch (RuntimeException | IOException failure) {
            metrics.recovery("UNAVAILABLE", null, clock.instant());
            throw new Rejected(UNAVAILABLE);
        }
    }

    private boolean apply(Position cursor) throws IOException {
        long position = cursor.index() + 1;
        var window = cursor.window();
        Entry entry = journal.orElseThrow().read(window, position);
        Key key = RecordingHistory.verify(window, position, cursor.next(), entry);
        require(!entry.removal().erasedAt().isAfter(clock.instant()));
        // The independent restore fence stays closed across I/O, including process loss.
        try (var guard = storage.orElseThrow().tryAcquire(key.revision()).orElseThrow(() -> new Rejected(BUSY))) {
            var decision = transactions.run(() -> validate(cursor, key, entry));
            if (entry.copy() == Copy.INCLUDED) guard.delete();
            else require(guard.absent());
            transactions.run(() -> {
                if (!decision.equals(validate(cursor, key, entry))) throw new Rejected(CONFLICT);
                Grant grant = decision.grant();
                if (entry.snapshotSource() != null) {
                    var terminal = entry.removal().intent().terminal();
                    if (decision.expired() != null) inspections.save(key.revision(), decision.expired());
                    records.restore(terminal);
                    writer.finish(grant, entry.removal(), true);
                } else writer.acknowledgeAbsence(grant, window.restoreId());
                records.advance(window.restoreId(), cursor.prior(),
                        new Checkpoint(cursor.binding(), position, entry.nextDigest()));
                return null;
            });
        }
        return position == window.through();
    }

    private record Decision(Grant grant, Job expired) {}

    private Decision validate(Position cursor, Key key, Entry entry) {
        if (!cursor.equals(position(key.owner(), cursor.window().restoreId()))) throw new Rejected(CONFLICT);
        var grant = writer.grant(key, Action.REPLAY);
        if (entry.snapshotSource() == null) {
            require(!records.present(key.recording(), key.revision()));
            return new Decision(grant, null);
        }
        var row = transactions.lock(key);
        require(!row.gone() && entry.snapshotSource().equals(row.fact()));
        var intent = entry.removal().intent();
        var receipt = records.receipt(key.revision());
        if (row.deleting()) require(row.fact().equals(intent.terminal()));
        if (receipt.isPresent()) {
            require(row.deleting());
            writer.verifyReceipt(receipt.get(), intent);
        }
        Job job = inspections.lock(key.revision()).orElse(null);
        require(job == null ? entry.inspectionVersion() == null :
                entry.inspectionVersion() != null && job.version() == entry.inspectionVersion());
        if (job != null && intent.terminal().outcome() == RecordingLifecycleAuthority.Outcome.PENDING) {
            long version = intent.terminal().version();
            require(job.version() == row.fact().version() && job.state() != RecordingInspectionService.State.INVALID_SOURCE);
            if (job.state() == RecordingInspectionService.State.EXPIRED) require(job.version() == version);
            else {
                // The older snapshot may predate more than one inspection transition.
                require(job.version() < version);
                return new Decision(grant, new Job(job.media(), version, RecordingInspectionService.State.EXPIRED,
                        List.of(), null, null, job.commandVersion(), job.commandStream(), null, null));
            }
        }
        return new Decision(grant, null);
    }
}
