package uk.gegc.quizmaker.features.assignment.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAttemptAdjustmentService.Command;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAttemptAdjustmentService.Result;

/** Scalar persistence joining the adjustment transaction. */
public interface AssignmentAttemptAdjustmentRepository {
    Optional<Saved> receipt(UUID assignment, UUID actor, UUID commandId);
    /** Binding visible to the caller transaction. The caller must rule out a provisional start. */
    Optional<UUID> boundStartPublication(UUID assignment, UUID learner, UUID attempt);
    void record(Saved saved, UUID actor, UUID publication, UUID restoredPublication, Instant recordedAt);
    void freezeTerms(UUID assignment, UUID publication);

    record Saved(Command command, Result result) { }
}
