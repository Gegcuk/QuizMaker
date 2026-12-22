package uk.gegc.quizmaker.features.assignment.application.impl;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.assignment.application.AssignmentEligibilityService;
import uk.gegc.quizmaker.features.assignment.application.AssignmentParticipantAuthority;
import uk.gegc.quizmaker.features.assignment.application.AssignmentStartContextService;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.CapacityEnforcement;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Snapshot;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Status;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentCapacityRepository;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubject;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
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
    private final AssignmentCapacityRepository capacity;
    private final AssignmentEligibilityService eligibility;
    private final ObjectProvider<AssignmentParticipantAuthority> authorities;

    public AssignmentStartContextServiceImpl(AssignmentPublicationRepository publications,
            AssignmentEligibilityService eligibility, ObjectProvider<AssignmentParticipantAuthority> authorities,
            AssignmentCapacityRepository capacity) {
        this.publications = publications;
        this.capacity = capacity;
        this.eligibility = eligibility;
        this.authorities = authorities;
    }

    @Override
    public Context lockAuthorizedPublication(Reference reference, AttemptSubject subject) {
        return lockPublication(reference, subject, false);
    }

    @Override
    public Context lockPreviewPublication(Reference reference, AttemptSubject subject) {
        return lockPublication(reference, subject, true);
    }

    @Override
    public void requireParticipantReadAccess(Context context) {
        requireAccess(context.assignment(), context.subject(), context.facts().binding(),
                context.facts().publication(), true);
    }

    private Context lockPublication(Reference reference, AttemptSubject subject, boolean readAccess) {
        var head = publications.headForStart(reference.assignmentId())
                .orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
        require(head.publicationId() != null, UNAVAILABLE);
        var captured = publications.snapshot(reference.assignmentId(), reference.snapshotId(), Status.PUBLISHED)
                .orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
        var snapshot = captured.snapshot();
        require(snapshot.version() == reference.assignmentVersion()
                && snapshot.scope().equals(head.scope()) && publications.matchesCapturedOwner(head, snapshot.ownerId()), UNAVAILABLE);

        var binding = Binding.of(snapshot, subject);
        var publication = head.revoked() ? Publication.REVOKED
                : snapshot.id().equals(head.publicationId()) ? Publication.CURRENT : Publication.SUPERSEDED;
        return requireAccess(snapshot, subject, binding, publication, readAccess);
    }

    private Context requireAccess(Snapshot snapshot,
            AttemptSubject subject, Binding binding, Publication publication, boolean readAccess) {
        var access = lockParticipantAccess(binding, snapshot.definition().quizRevisionId(), readAccess);
        require(access != null, UNAVAILABLE);
        var facts = new Facts(AssignmentEligibility.VERSION, binding, publication,
                access.resourceAccess(), access.visibility(), access.organizationMembership());
        var close = snapshot.definition().availability().closesAt();
        if (snapshot.definition().policy().formalExam() != null) {
            close = publications.formalClose(snapshot.assignmentId(), snapshot.id(), close);
        }
        var context = new Context(AssignmentEligibility.VERSION, snapshot, subject, facts, close);
        require(AssignmentEligibility.mayAccessPublication(context), UNAVAILABLE);
        return context;
    }

    private AssignmentParticipantAuthority.Access lockParticipantAccess(Binding binding, UUID quizRevisionId, boolean readAccess) {
        try {
            // A primary bean cannot override ambiguous authority providers.
            var providers = authorities.stream().limit(2).toList();
            require(providers.size() == 1, UNAVAILABLE);
            var authority = providers.get(0);
            if (!readAccess) return authority.lockAccess(binding, quizRevisionId);
            var grant = authority.lockAttemptAccess(binding, quizRevisionId, PermissionName.ATTEMPT_READ);
            return grant == null ? null : grant.access();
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
    public void lockCapacityForStart(Context context) {
        if (context.facts().publication() == Publication.CURRENT && context.assignment().definition().capacity().limit() != null
                && !capacity.hasSeat(context.assignment().assignmentId(), context.subject().userId())) {
            capacity.lock(context.assignment().assignmentId());
        }
    }

    @Override
    public CapacityAdmission checkCapacity(Context context) {
        var configured = context.assignment().definition().capacity();
        if (configured.limit() == null) return CapacityAdmission.UNLIMITED;
        var assignmentId = context.assignment().assignmentId();
        if (capacity.hasSeat(assignmentId, context.subject().userId())) return CapacityAdmission.EXISTING;
        if (capacity.occupied(assignmentId) < configured.limit()) return CapacityAdmission.ADMITTED;
        return configured.enforcement() == CapacityEnforcement.HARD
                ? CapacityAdmission.EXHAUSTED : CapacityAdmission.OVER_CAPACITY;
    }

    @Override
    public void bindAttempt(Reference reference, Context context, UUID attemptId, CapacityAdmission admission) {
        var policy = context.assignment().definition().policy();
        require(publications.bindAttempt(reference, attemptId, policy.scenario() != null), CORRUPT);
        if (policy.formalExam() != null) UncommittedAssignmentStarts.record(attemptId);
        if (admission == CapacityAdmission.ADMITTED || admission == CapacityAdmission.OVER_CAPACITY) {
            capacity.admit(reference.assignmentId(), context.subject().userId(),
                    admission == CapacityAdmission.OVER_CAPACITY ? attemptId : null);
        }
    }

    @Override
    public boolean replayCapacityWarning(Context context, UUID attemptId) {
        return context.assignment().definition().capacity().enforcement() == CapacityEnforcement.SOFT
                && capacity.wasOverage(context.assignment().assignmentId(), context.subject().userId(), attemptId);
    }
}
