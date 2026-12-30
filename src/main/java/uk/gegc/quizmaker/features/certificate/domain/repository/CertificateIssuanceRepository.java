package uk.gegc.quizmaker.features.certificate.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.Proof;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubject;
import uk.gegc.quizmaker.features.certificate.application.CertificateIssuanceService.Cursor;
import uk.gegc.quizmaker.features.result.domain.model.ResultRelease;

public interface CertificateIssuanceRepository {
    void insertReplacement(UUID id, Proof proof, Instant issuedAt, UUID predecessorId, Instant expiresAt);
    boolean enqueue(ResultRelease release);
    void enqueueUpdatedResult(UUID resultId);
    List<WorkItem> due(Instant now, int limit, Cursor after);
    Optional<Candidate> dueCandidate(UUID releaseId, Instant now);
    Optional<ClassifiedAttempt> resultActivity(UUID resultId);
    boolean exists(UUID assignmentId, UUID participantId);
    void insert(UUID id, Proof proof, Instant issuedAt);
    boolean waitForActivity(UUID releaseId, UUID attemptId);
    void defer(UUID releaseId, Instant dueAt);
    void complete(UUID releaseId);

    enum ResultActivity { GRADED, UNGRADED, UNKNOWN }

    record WorkItem(Cursor cursor, boolean runnable) { }

    record ClassifiedAttempt(UUID attemptId, ResultActivity activity) {
        @Override public String toString() { return "CertificateAttemptActivity[redacted]"; }
    }

    record Candidate(Reference publication, AttemptSubject subject, UUID resultId) {
        @Override public String toString() { return "CertificateCandidate[redacted]"; }
    }
}
