package uk.gegc.quizmaker.features.attempt.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.retake.RetakeEligibility.Scope;

/** All writes use the existing formal assignment allowance guard. */
public interface FormalExamOpportunityRepository {
    enum Closure { LEARNER, SUCCESS, EXHAUSTED, WINDOW_CLOSED }

    record State(UUID publicationId, UUID firstFormId, Instant firstStartedAt,
                 Instant finalizedAt, Closure closure, UUID finalizeKey) { }

    record GradedAttempt(UUID attemptId, UUID resultId, UUID projectedScope, Instant gradedAt,
                         boolean officiallyReleased) { }
    record Outcomes(boolean passingGrade, boolean awaitingGrade, boolean unresolvedResult, boolean unresolvedRisk) { }
    record Offer(UUID id, UUID resultId, long resultVersion, Instant deadline) { }

    Optional<State> find(Scope scope);
    List<GradedAttempt> grades(Scope scope, UUID publicationId);
    Outcomes outcomes(Scope scope, UUID publicationId, int passingScore);
    Optional<Offer> offer(Scope scope);
    void saveOffer(Scope scope, Offer offer);
    void clearOffer(Scope scope);
    void open(Scope scope, UUID publicationId, UUID attemptId, Instant startedAt);
    void close(Scope scope, Instant finalizedAt, Closure reason, UUID key);
}
