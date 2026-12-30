package uk.gegc.quizmaker.features.attempt.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.GuestRestoreControl.Security;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionService.*;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.GuestAttemptSubject;

public interface GuestRetentionRepository {
    record Row(Source source, boolean protectedReference) { }
    record Checkpoint(String binding, long position, boolean verified) {
        @Override public String toString() { return "GuestCheckpoint[redacted]"; }
    }
    boolean current(GuestAttemptSubject guest);
    List<Row> page(Resource resource, Kind kind, UUID after, int limit, Instant now);
    Optional<Row> lock(Resource resource, Kind kind, UUID id, Instant now);
    /** Lock a capability and verify both versions, including any already replayed transitions. */
    boolean lockTransition(Resource resource, Source before, Source expected, Map<Event, Instant> transitions);
    void retire(Resource resource, Source source);
    void reconcile(Security security);
    Optional<Change> receipt(UUID commandId);
    void record(Change change);
    Optional<Checkpoint> checkpoint(Resource resource, UUID restoreId);
    void save(Resource resource, UUID restoreId, Checkpoint checkpoint);
}
