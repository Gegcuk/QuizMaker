package uk.gegc.quizmaker.features.assignment.application;

import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentStop.Command;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentStop.Outcome;

public interface AssignmentStopService {
    /**
     * Revoke and single cancellation own or join writable READ_COMMITTED. Bulk commands own
     * independent bounded transactions and reject transactional callers. Repeat the original
     * command to resume committed bulk progress or reconcile an unknown commit.
     */
    Outcome execute(Command command);
}
