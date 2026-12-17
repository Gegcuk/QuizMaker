package uk.gegc.quizmaker.features.assignment.application.impl;

import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Definition;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.PolicyReference;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Scope;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.ScopeKind;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy.ReleaseBinding;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy.Source;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;
import uk.gegc.quizmaker.features.result.application.ReleaseConfigurationReader;
import uk.gegc.quizmaker.features.result.application.ReleaseConfigurationService.Publication;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfigurationException;

import java.time.ZoneId;
import java.util.UUID;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.FormalFinding.*;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.*;

/** Resolves exact, already-authorized inputs inside the assignment publication transaction. */
final class FormalAssignmentPublication {
    private final AssignmentPublicationRepository assignments;
    private final ReleaseConfigurationReader releases;

    FormalAssignmentPublication(AssignmentPublicationRepository assignments, ReleaseConfigurationReader releases) {
        this.assignments = assignments;
        this.releases = releases;
    }

    Definition bind(Definition draft, Scope scope) {
        var policy = draft.policy();
        var exam = policy.formalExam();
        if (exam == null) return draft;

        var source = assignments.formalSource(draft.quizRevisionId())
                .orElseThrow(() -> new AssignmentPublicationException(INVALID_EXAM_BANK));
        if (source.questionCount() < FormalExamPolicy.RULES.questionCount()
                || source.questionCount() != source.supportedQuestionCount()) {
            throw new AssignmentPublicationException(INVALID_EXAM_BANK);
        }

        UUID fromPolicy = exam.policyReleaseConfigurationId();
        UUID fromAssignment = exam.assignmentReleaseConfigurationId();
        if (fromPolicy == null && fromAssignment == null) throw new AssignmentPublicationException(RELEASE_RULE_REQUIRED);
        if (fromPolicy != null && fromAssignment != null && !fromPolicy.equals(fromAssignment)) {
            throw new AssignmentPublicationException(CONFLICTING_RELEASE_RULES);
        }
        UUID configuration = fromPolicy == null ? fromAssignment : fromPolicy;
        var publication = readRelease(source, draft.quizRevisionId(), configuration);
        if (!ReleaseBinding.supports(publication.rule())) throw new AssignmentPublicationException(INVALID_RELEASE_RULE);
        requireReleaseScope(scope, publication.rule());
        var schedule = publication.rule().schedule();
        var close = draft.availability().closesAt();
        if (schedule != null && schedule.instant().isBefore(close)) {
            throw new AssignmentPublicationException(close.atZone(ZoneId.of(exam.examTimeZone())).toOffsetDateTime(),
                    exam.examTimeZone());
        }
        var binding = new ReleaseBinding(publication.id(), publication.publicationVersion(),
                fromPolicy == null ? Source.ASSIGNMENT : Source.POLICY, publication.rule());
        return draft.withPolicy(new PolicyReference(policy.schemaVersion(), policy.preset(), exam.bind(binding)));
    }

    static void requireReleaseScope(Scope scope, ReleaseConfiguration rule) {
        if (scope.kind() == ScopeKind.PERSONAL && rule.triggers().contains(ReleaseConfiguration.Trigger.MANUAL)) {
            throw new AssignmentPublicationException(MANUAL_RELEASE_REQUIRES_ORGANIZATION);
        }
    }

    void verifyAttemptTerms(UUID assignmentId, FormalExamPolicy previous, FormalExamPolicy next) {
        boolean changed = previous == null ? next != null : !previous.hasSameAttemptTerms(next);
        if (changed && assignments.attemptPolicyFixed(assignmentId)) {
            throw new AssignmentPublicationException(ATTEMPT_POLICY_FIXED);
        }
    }

    private Publication readRelease(AssignmentPublicationRepository.FormalSource source, UUID revision, UUID id) {
        try {
            return releases.readBound(source.contentOwnerId(), source.quizId(), revision, id);
        } catch (ReleaseConfigurationException failure) {
            throw switch (failure.reason()) {
                case NOT_FOUND, INVALID_INPUT, INVALID_SCHEDULE, UNSUPPORTED_VERSION ->
                        new AssignmentPublicationException(INVALID_RELEASE_RULE);
                case CORRUPT -> new AssignmentPublicationException(CORRUPT);
                default -> new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE);
            };
        }
    }
}
