package uk.gegc.quizmaker.features.assignment.domain.repository;

import java.time.Instant;
import java.util.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAdministration.Participation;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.*;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy;

/** Scalar JDBC persistence, joining the application transaction. */
public interface AssignmentPublicationRepository {
    void create(UUID id, UUID ownerId, Scope scope, Instant now);
    Optional<Head> head(UUID id, boolean lock);
    Optional<Head> headForStart(UUID id);
    /** Effective close for the exact formal publication while holding the assignment head. */
    Instant formalClose(UUID assignment, UUID publication, Instant original);
    boolean matchesCapturedOwner(Head head, UUID capturedOwner);
    Participation publishedParticipation(Head head);
    Optional<Receipt> receipt(UUID assignmentId, UUID actorId, UUID commandId);
    Optional<Captured> snapshot(UUID assignmentId, UUID id, Status status);
    Optional<RetainedFormalPublication> retainedFormalPublication(UUID assignmentId, UUID publicationId);
    boolean revisionExists(UUID id, int schemaVersion);
    Optional<FormalSource> formalSource(UUID revisionId);
    /** Called after locking the assignment head, shared with start and adjustment writers. */
    boolean attemptPolicyFixed(UUID assignmentId);
    record FormalSource(UUID contentOwnerId, UUID quizId, long questionCount, long supportedQuestionCount) { }
    record RetainedFormalPublication(UUID id, int version, Scope scope, UUID quizRevisionId,
                                     FormalExamPolicy policy, Instant closesAt) {
        @Override public String toString() { return "RetainedFormalPublication[redacted]"; }
    }
    void insert(Captured captured);
    void point(Head before, Head after);
    void record(UUID assignmentId, UUID actorId, UUID commandId, Receipt receipt, Instant now);
    boolean bindAttempt(Reference reference, UUID attemptId, boolean scenario);
}
