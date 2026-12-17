package uk.gegc.quizmaker.features.result.domain.repository;

import java.util.*;
import uk.gegc.quizmaker.features.result.domain.model.ResultRelease;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNotificationEvent;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration.Trigger;

/** Transaction-bound, insert-only outbox for first result availability. */
public interface ResultNotificationEventRepository {
    void insert(ResultNotificationEvent event);
    void insertFormal(ResultRelease release, Trigger trigger);
    Optional<Opening> find(UUID id);
    List<ResultNotificationEvent> scan(UUID after, int limit);
    List<Candidate> scanCandidates(UUID after, int limit);
    List<Pending> pending();

    /** Unverified indexing metadata. Consumption must load and validate the event by ID. */
    record Opening(ResultNotificationEvent event, String mode) { }
    record Candidate(UUID id, String mode) { }
    record Pending(String mode, long count) { }
}
