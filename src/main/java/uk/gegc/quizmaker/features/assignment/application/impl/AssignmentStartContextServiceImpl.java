package uk.gegc.quizmaker.features.assignment.application.impl;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.assignment.application.AssignmentEligibilityService;
import uk.gegc.quizmaker.features.assignment.application.AssignmentParticipantAuthority;
import uk.gegc.quizmaker.features.assignment.application.AssignmentStartContextService;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Status;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubject;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;

import java.util.UUID;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.CORRUPT;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.PERSISTENCE_UNAVAILABLE;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.UNAVAILABLE;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class AssignmentStartContextServiceImpl implements AssignmentStartContextService {
    private final AssignmentPublicationRepository publications;
    private final AssignmentEligibilityService eligibility;
    private final ObjectProvider<AssignmentParticipantAuthority> authorities;

    public AssignmentStartContextServiceImpl(AssignmentPublicationRepository publications,
            AssignmentEligibilityService eligibility, ObjectProvider<AssignmentParticipantAuthority> authorities) {
        this.publications = publications;
        this.eligibility = eligibility;
        this.authorities = authorities;
    }

    @Override
    public Context lockAuthorizedPublication(Reference reference, AttemptSubject subject) {
        var head = publications.headForStart(reference.assignmentId())
                .orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
        require(head.publicationId() != null, UNAVAILABLE);
        var captured = publications.snapshot(reference.assignmentId(), reference.snapshotId(), Status.PUBLISHED)
                .orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
        var snapshot = captured.snapshot();
        require(snapshot.version() == reference.assignmentVersion()
                && snapshot.scope().equals(head.scope()) && publications.matchesCapturedOwner(head, snapshot.ownerId()), UNAVAILABLE);

        var binding = Binding.of(snapshot, subject);
        var access = lockParticipantAccess(binding, snapshot.definition().quizRevisionId());
        require(access != null, UNAVAILABLE);
        var publication = head.revoked() ? Publication.REVOKED
                : snapshot.id().equals(head.publicationId()) ? Publication.CURRENT : Publication.SUPERSEDED;
        var facts = new Facts(AssignmentEligibility.VERSION, binding, publication,
                access.resourceAccess(), access.visibility(), access.organizationMembership());
        var context = new Context(AssignmentEligibility.VERSION, snapshot, subject, facts);
        require(AssignmentEligibility.mayAccessPublication(context), UNAVAILABLE);
        return context;
    }

    private AssignmentParticipantAuthority.Access lockParticipantAccess(Binding binding, UUID quizRevisionId) {
        try {
            // A primary bean cannot override ambiguous authority providers.
            var providers = authorities.stream().limit(2).toList();
            require(providers.size() == 1, UNAVAILABLE);
            return providers.get(0).lockAccess(binding, quizRevisionId);
        } catch (AssignmentPublicationException bounded) {
            throw new AssignmentPublicationException(bounded.reason());
        } catch (RuntimeException failure) {
            // Classify and discard provider diagnostics before this service's transaction interceptor.
            var conflict = DatabaseConflictException.from(failure);
            if (conflict.isPresent()) throw conflict.get();
            throw new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE);
        }
    }

    @Override
    public Decision evaluateFreshStart(Context context) {
        return eligibility.evaluateForStart(context);
    }

    @Override
    public void bindAttempt(Reference reference, UUID attemptId) {
        require(publications.bindAttempt(reference, attemptId), CORRUPT);
    }
}
