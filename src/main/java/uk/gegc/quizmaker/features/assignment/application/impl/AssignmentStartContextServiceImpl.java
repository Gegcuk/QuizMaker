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

import java.util.UUID;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.CORRUPT;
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
                && snapshot.ownerId().equals(head.ownerId()) && snapshot.scope().equals(head.scope()), UNAVAILABLE);

        // A primary bean cannot override ambiguous authority providers.
        var providers = authorities.stream().limit(2).toList();
        require(providers.size() == 1, UNAVAILABLE);
        var binding = Binding.of(snapshot, subject);
        var access = providers.get(0).lockAccess(binding, snapshot.definition().quizRevisionId());
        require(access != null, UNAVAILABLE);
        var publication = snapshot.id().equals(head.publicationId()) ? Publication.CURRENT : Publication.SUPERSEDED;
        var facts = new Facts(AssignmentEligibility.VERSION, binding, publication,
                access.resourceAccess(), access.visibility(), access.organizationMembership());
        var context = new Context(AssignmentEligibility.VERSION, snapshot, subject, facts);
        require(AssignmentEligibility.mayAccessPublication(context), UNAVAILABLE);
        return context;
    }

    @Override
    public Decision evaluateFreshStart(Context context) {
        return eligibility.evaluate(context);
    }

    @Override
    public void bindAttempt(Reference reference, UUID attemptId) {
        require(publications.bindAttempt(reference, attemptId), CORRUPT);
    }
}
