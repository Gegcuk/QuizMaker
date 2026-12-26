package uk.gegc.quizmaker.features.assignment.application;

import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.Operation;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.ReasonCode;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.State;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.Terms;

public interface AssignmentAccommodationService {
    Result change(Command command);

    /** The expected version refers to the assignment for GRANT and the grant for other operations. */
    record Command(UUID assignmentId, UUID grantId, UUID learnerId, UUID commandId, long expectedVersion,
                   Operation operation, Terms terms, ReasonCode reason) {
        @Override public String toString() { return "AccommodationCommand[redacted]"; }
    }

    record Result(UUID grantId, long version, State state) {
        @Override public String toString() { return "AccommodationResult[redacted]"; }
    }
}
