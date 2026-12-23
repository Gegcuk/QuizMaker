package uk.gegc.quizmaker.features.result.domain.repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetention.Change;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetention.Command;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetention.Target;

public interface ResultNoticeRetentionRepository {
    record Candidate(UUID deliveryId, Target target) {}
    record Checkpoint(String binding, long position) {
        @Override public String toString() { return "ResultNoticeCheckpoint[redacted]"; }
    }

    void lockScope(UUID recipient);
    boolean hasAccount(UUID recipient);
    List<Candidate> scan(UUID recipient, UUID after, int limit);
    boolean matches(Command command);
    boolean absent(Command command);
    boolean replayDeliveryIsClosed(Command command);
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
    void advance(UUID restoreId, Checkpoint checkpoint);
}
