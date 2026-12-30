package uk.gegc.quizmaker.features.attempt.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Context;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy.CompletionMode;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Snapshot;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository.RetainedFormalPublication;
import uk.gegc.quizmaker.features.attempt.domain.repository.FormalExamOpportunityRepository.Closure;
import uk.gegc.quizmaker.features.attempt.domain.repository.FormalExamOpportunityRepository.Offer;
import uk.gegc.quizmaker.features.attempt.domain.model.retake.RetakeEligibility.Scope;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubject;
import uk.gegc.quizmaker.features.result.domain.model.ResultSelection.SelectedVersion;

public interface FormalExamOpportunityService {
    record RiskOffer(UUID id, Instant deadline) { }
    record Progress(CompletionMode completionMode, Long remainingAttempts, Instant closesAt,
                    Instant finalizedAt, Closure closure, Boolean canContinue, Boolean canFinalize,
                    Integer currentScoreBasisPoints, RiskOffer riskOffer) { }
    record Approval(UUID resultId, long resultVersion) { }
    record Proof(UUID assignmentId, UUID publicationId, UUID participantId, Instant finalizedAt,
                 UUID resultId, long resultVersion, UUID releaseId, int releaseVersion) {
        @Override public String toString() { return "CertificateProof[redacted]"; }
    }
    sealed interface IssuanceEligibility {
        record Eligible(Proof proof) implements IssuanceEligibility { }
        record Deferred(Instant dueAt) implements IssuanceEligibility { }
        enum Waiting implements IssuanceEligibility { PENDING, INELIGIBLE, APPROVAL_REQUIRED }
    }
    record ReplacementEvaluation(SelectedVersion selected, IssuanceEligibility eligibility) { }
    record StartPlan(QuestionSelection.Result retainedSelection, Instant deadline, boolean first, Offer risk, Instant acceptedAt) { }

    Progress read(Reference publication);
    Progress offerRisk(Reference publication);
    Progress finalizeOpportunity(Reference publication, UUID key);

    /** The canonical assignment start already holds the entrant guard. */
    StartPlan prepare(Context context, Scope scope, UUID contentOwner, UUID riskOffer);
    void bind(Context context, Scope scope, StartPlan plan, UUID attempt, Instant startedAt);
    boolean permitsAdjustment(Snapshot assignment, Instant closesAt, Scope scope);

    /** Internal issuer boundary. Call in the same READ_COMMITTED transaction as the consuming write. */
    Optional<Proof> proof(Context authorizedParticipant, Approval approval);

    /** The system issuer supplies the subject and publication bound to a committed formal release. */
    IssuanceEligibility evaluateIssuance(Reference publication, AttemptSubject subject, Approval approval);

    /**
     * Reuses issuance rules for an already-issued certificate and its retained publication.
     * The correction consumer has verified scope and holds the entrant and result selection guards.
     * The holder's current login and participant permissions are not correction authority.
     */
    ReplacementEvaluation evaluateReplacement(RetainedFormalPublication publication, Scope scope);
}
