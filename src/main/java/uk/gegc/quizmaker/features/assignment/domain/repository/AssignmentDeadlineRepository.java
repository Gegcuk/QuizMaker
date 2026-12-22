package uk.gegc.quizmaker.features.assignment.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.application.AssignmentDeadlineService.ActiveAttemptOutcomes;
import uk.gegc.quizmaker.features.assignment.application.AssignmentDeadlineService.Command;
import uk.gegc.quizmaker.features.assignment.application.AssignmentDeadlineService.Result;

public interface AssignmentDeadlineRepository {
    void lockForUpdate(UUID assignment);
    Instant releaseFloor(UUID assignment, Instant original);
    Optional<Saved> receipt(UUID assignment, UUID actor, UUID commandId);
    Optional<AttemptLimits> attemptLimits(UUID assignment, UUID publication, UUID attempt);
    ActiveAttemptOutcomes assessActiveAttempts(UUID assignment, UUID publication, Instant at, Instant newClose);
    void record(Saved saved, UUID publication, Instant at, Instant previousLimit);
    void adjustAttempt(Saved saved, AttemptLimits before, Instant personalDeadline, Instant assignmentDeadline);
    void applyActiveAttemptOutcomes(Saved saved, UUID publication, Instant at);

    record Saved(UUID id, UUID actor, Command command, Result result) {
        @Override public String toString() { return "AssignmentDeadlineReceipt[redacted]"; }
    }

    record AttemptLimits(Instant personal, Instant assignment, Instant effective, boolean active) { }
}
