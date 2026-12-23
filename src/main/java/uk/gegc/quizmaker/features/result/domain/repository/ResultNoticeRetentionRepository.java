package uk.gegc.quizmaker.features.result.domain.repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRestoreControl.DiagnosticSuccessor;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetention.Change;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetention.Command;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetention.Target;

public interface ResultNoticeRetentionRepository {
    record Candidate(UUID deliveryId, Target target) {}
    enum ReplayDelivery { CLOSED, NEEDS_MANUAL_RETRY_RECONCILIATION, UNRESOLVED }

    record Checkpoint(String binding, long position, UUID cancellationCommand, UUID afterDelivery) {
        public Checkpoint {
            if ((cancellationCommand == null) != (afterDelivery == null)) {
                throw new IllegalArgumentException("Incomplete notification replay cursor");
            }
        }
        @Override public String toString() { return "ResultNoticeCheckpoint[redacted]"; }
    }

    void lockScope(UUID recipient);
    boolean hasAccount(UUID recipient);
    List<Candidate> scan(UUID recipient, UUID after, int limit);
    boolean matches(Command command);
    boolean absent(Command command);
    ReplayDelivery replayDelivery(Command command);
    boolean closeSuppressedReplayDelivery(Command command);
    boolean eraseHistoricalDiagnostic(Change change, DiagnosticSuccessor successor);
    Optional<UUID> deliveryForNotice(UUID recipient, UUID eventId);
    List<UUID> deliveryPage(UUID recipient, UUID after, int limit);
    int cancelSuppressed(UUID recipient, List<UUID> deliveries);
    void erase(Change change);
    boolean suppressed(UUID recipient, UUID eventId);
    Optional<Change> change(UUID commandId);
    void record(Change change);
    Map<UUID, Checkpoint> checkpoints(List<UUID> restoreIds);
    default Optional<Checkpoint> checkpoint(UUID restoreId) {
        return Optional.ofNullable(checkpoints(List.of(restoreId)).get(restoreId));
    }
    void saveCheckpoint(UUID restoreId, Optional<Checkpoint> previous, Checkpoint checkpoint);
}
