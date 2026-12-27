package uk.gegc.quizmaker.features.assignment.application;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.State;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Code;

/** Current publication only. These projections contain no command or audit details. */
public interface AssignmentAccommodationQueryService {
    int MAX_LIMIT = 50;
    int DEFAULT_LIMIT = 20;

    Grant get(UUID assignmentId, UUID grantId);
    Page list(UUID assignmentId, UUID learnerId, int limit, String cursor);

    record Grant(UUID grantId, long version, UUID learnerId, State state, Code code,
                 Instant effectiveFrom, Instant expiresAt) {
        @Override public String toString() { return "Grant[redacted]"; }
    }

    record Page(List<Grant> items, String nextCursor) {
        public Page { items = List.copyOf(items); }
        @Override public String toString() { return "GrantPage[redacted]"; }
    }
}
