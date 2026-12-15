package uk.gegc.quizmaker.features.recording.application.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.features.recording.application.RecordingInspectionService;
import uk.gegc.quizmaker.features.recording.application.impl.RecordingInspectionLocks.Locked;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingInspectionRepository.Job;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.*;
import static uk.gegc.quizmaker.features.recording.application.RecordingInspectionService.State.*;

@Service
@RequiredArgsConstructor
public class RecordingInspectionServiceImpl implements RecordingInspectionService {
    private final RecordingTransactions transactions;
    private final RecordingInspectionLocks locks;

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Progress read(UUID recordingId) {
        return RecordingTransactions.safe(() -> {
            Locked locked = locks.reader(recordingId);
            return progress(locked, locked.job());
        });
    }

    private Progress progress(Locked locked, Job job) {
        var receipt = locked.row().receipt();
        if (locked.expired() && job.state() != INVALID_SOURCE) {
            return new Progress(receipt, job.version(), State.EXPIRED, List.of(), null);
        }
        return new Progress(receipt, job.version(), job.state(), job.tracks(), job.stream());
    }

    @Override public Progress select(UUID recordingId, UUID revision, long version, int stream) {
        if (stream < 0) throw new Rejected(INVALID_INPUT);
        return request(recordingId, revision, version, stream);
    }

    @Override public Progress retry(UUID recordingId, UUID revision, long version) {
        return request(recordingId, revision, version, null);
    }

    private Progress request(UUID id, UUID revision, long version, Integer choice) {
        if (revision == null || version < 0) throw new Rejected(INVALID_INPUT);
        return transactions.run(() -> {
            Locked locked = locks.owner(id);
            Job job = locked.current(revision);
            if (Objects.equals(job.commandVersion(), version) && Objects.equals(job.commandStream(), choice)) {
                return progress(locked, job);
            }
            if (job.version() != version || job.state() == INVALID_SOURCE) throw new Rejected(CONFLICT);
            if (choice == null) {
                if (job.state() != PROCESSING_UNAVAILABLE) throw new Rejected(CONFLICT);
            } else {
                if (job.tracks().stream().noneMatch(t -> choice == t.stream())) throw new Rejected(INVALID_INPUT);
                if (choice.equals(job.stream())) return progress(locked, job);
            }
            Job next = job.request(choice);
            locks.publish(locked, next);
            return progress(locked, next);
        });
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Evidence forQuote(UUID recordingId, UUID revision, long version) {
        return RecordingTransactions.safe(() -> {
            Locked locked = locks.owner(recordingId);
            Job job = locked.current(revision);
            if (job.version() != version || job.state() != READY) throw new Rejected(CONFLICT);
            var receipt = locked.row().receipt();
            return new Evidence(version, job.media(), new TranscriptionQuote.Source(receipt.source().ownerId(),
                    recordingId, revision, job.stream(), job.duration(), receipt.source().uploadedAt(), receipt.expiresAt()));
        });
    }
}
