package uk.gegc.quizmaker.features.recording.application.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.conversion.config.RecordingMimeProperties;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Fact;
import uk.gegc.quizmaker.features.recording.application.RecordingInspectionService;
import uk.gegc.quizmaker.features.recording.application.RecordingRecoveryService;
import uk.gegc.quizmaker.features.recording.application.RecordingScopeAuthority;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Scope;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingInspectionRepository;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingInspectionRepository.Job;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Key;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Row;
import uk.gegc.quizmaker.features.user.application.TranscriptionAccess;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.*;
import static uk.gegc.quizmaker.features.recording.application.RecordingInspectionService.State.INVALID_SOURCE;
import static uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Outcome.*;

@Component
@RequiredArgsConstructor
final class RecordingInspectionLocks {
    private final TranscriptionAccess access;
    private final Optional<RecordingScopeAuthority> scopes;
    private final RecordingSourceRepository sources;
    private final RecordingInspectionRepository inspections;
    private final RecordingMimeProperties types;
    private final Clock clock;
    private final RecordingRecoveryService recovery;

    record Locked(Row row, Job job, boolean expired) {
        Job current(UUID revision) {
            if (expired) throw new Rejected(EXPIRED);
            if (!row.key().revision().equals(revision)) throw new Rejected(CONFLICT);
            return job;
        }
    }

    Locked owner(UUID recording) {
        if (recording == null) throw new Rejected(INVALID_INPUT);
        return lock(access.requireCreator(), recording, true);
    }

    Locked reader(UUID recording) {
        if (recording == null) throw new Rejected(INVALID_INPUT);
        return lock(access.requireCreator(), recording, false);
    }

    Locked worker(Key key) {
        access.requireWorkerGrant(key.owner());
        Locked locked = lock(key.owner(), key.recording(), true);
        if (!locked.row.key().equals(key)) throw new Rejected(CONFLICT);
        locked.current(key.revision());
        return locked;
    }

    private Locked lock(UUID owner, UUID recording, boolean writing) {
        Scope scope = scopes.orElseThrow().lockCurrent(owner).orElseThrow(() -> new Rejected(DENIED));
        recovery.requireReady(owner, scope);
        if (writing) sources.lockOwner(owner);
        Row row = sources.lock(owner, recording).orElseThrow(() -> new Rejected(DENIED));
        if (!scope.equals(row.key().scope()) || row.receipt() == null) throw new Rejected(DENIED);
        Job job = inspections.lock(row.key().revision()).orElseThrow(() -> new Rejected(DENIED));
        var now = clock.instant();
        if (now.isBefore(row.receipt().source().uploadedAt())) throw new Rejected(INVALID_EVIDENCE);
        boolean expired = !now.isBefore(row.receipt().expiresAt());
        if (job.state() == RecordingInspectionService.State.CLOSED || row.fact().version() != job.version()
                || row.fact().recoveryRequired()
                || row.fact().outcome() != (job.state() == INVALID_SOURCE ? INVALID : PENDING)
                || (!expired && job.state() != INVALID_SOURCE && (row.deleting() || row.gone()))) {
            throw new Rejected(CONFLICT);
        }
        if (!types.allows(job.media().format(), job.media().mime())) throw new Rejected(UNAVAILABLE);
        return new Locked(row, job, expired);
    }

    void publish(Locked locked, Job next) {
        Row row = locked.row;
        boolean invalid = next.state() == INVALID_SOURCE;
        inspections.save(row.key().revision(), next);
        sources.apply(row.key(), new Fact(1, row.receipt().source(), next.version(),
                invalid ? INVALID : PENDING, false, null), invalid);
        if (!clock.instant().isBefore(row.receipt().expiresAt())) throw new Rejected(EXPIRED);
    }
}
