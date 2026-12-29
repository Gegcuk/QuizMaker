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
    boolean enqueue(ResultRelease release);
    List<Cursor> due(Instant now, int limit, Cursor after);
    Optional<Candidate> dueCandidate(UUID releaseId, Instant now);
    ResultActivity resultActivity(UUID resultId);
    boolean exists(UUID assignmentId, UUID participantId);
    void insert(UUID id, Proof proof, Instant issuedAt);
    void defer(UUID releaseId, Instant dueAt);
    void complete(UUID releaseId);

    enum ResultActivity { GRADED, UNGRADED, UNKNOWN }

    record Candidate(Reference publication, AttemptSubject subject, UUID resultId) {
        @Override public String toString() { return "CertificateCandidate[redacted]"; }
    }
}
