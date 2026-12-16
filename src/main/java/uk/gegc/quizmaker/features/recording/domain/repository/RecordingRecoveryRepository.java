package uk.gegc.quizmaker.features.recording.domain.repository;

import uk.gegc.quizmaker.features.recording.application.RecordingInspectionService.State;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Fact;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.Intent;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface RecordingRecoveryRepository {
    record Receipt(long version, int policy, long protection, Instant startedAt, Instant erasedAt, UUID auditId) {
        @Override public String toString() { return "RecordingRemovalReceipt[redacted]"; }
    }
    record Checkpoint(String binding, long position, String next) {
        @Override public String toString() { return "RecordingReplayCheckpoint[redacted]"; }
    }

    Optional<Receipt> receipt(UUID revision);
    void start(UUID revision, Receipt receipt);
    void finish(UUID revision, Instant erased);
    boolean present(UUID recording, UUID revision);
    void restore(Fact fact);
    void restoreAdmission(Intent intent, State inspection);
    Optional<Checkpoint> lockCheckpoint(UUID restore);
    Map<UUID, Checkpoint> checkpoints(List<UUID> restores);
    void advance(UUID restore, Checkpoint prior, Checkpoint next);
}
