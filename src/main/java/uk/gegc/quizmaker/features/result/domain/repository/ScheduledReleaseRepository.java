package uk.gegc.quizmaker.features.result.domain.repository;

import java.time.Instant;
import java.util.*;
import uk.gegc.quizmaker.features.result.application.FormalExamResultWork;
import uk.gegc.quizmaker.features.result.application.ScheduledResultReleaseService.Cursor;
import uk.gegc.quizmaker.features.result.domain.model.release.ScheduledRelease;

/** Caller-owned RC transactions. Source locking precedes work locking everywhere. */
public interface ScheduledReleaseRepository {
    Optional<ScheduledRelease> find(UUID submissionId, boolean lock);
    void insert(ScheduledRelease work);
    void update(ScheduledRelease previous, ScheduledRelease next);
    List<Cursor> due(Instant now, int limit, Cursor after);
    List<Cursor> dueFormalExams(Instant now, int limit, Cursor after);
    List<FormalExamResultWork.Cursor> pendingFormalExams(int limit, FormalExamResultWork.Cursor after);
    Backlog backlog(Instant now);
    record Backlog(long count, Instant oldest) { }
}
