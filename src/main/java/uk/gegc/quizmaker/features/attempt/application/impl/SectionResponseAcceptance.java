package uk.gegc.quizmaker.features.attempt.application.impl;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService.Access;
import uk.gegc.quizmaker.features.attempt.application.PolicySnapshotService;
import uk.gegc.quizmaker.features.attempt.application.ResponseAcceptanceService.Command;
import uk.gegc.quizmaker.features.attempt.application.SectionProgressService;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout.Membership;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.FlatNavigation;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AnswerChangeMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.DeliveryMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.NavigationMode;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptViewRouteRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.NavigationRepository;
import uk.gegc.quizmaker.features.question.application.QuestionContractException;
import uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService;
import uk.gegc.quizmaker.features.question.application.contract.ResolvedQuestionContracts;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException.require;

/** Validates the saved section and delivery evidence inside the response receipt transaction. */
@Component
public class SectionResponseAcceptance {
    private final AttemptViewRouteRepository routes;
    private final SectionProgressService sections;
    private final NavigationRepository navigation;
    private final PolicySnapshotService snapshots;
    private final QuizRevisionRepository revisions;
    private final QuestionRevisionContractService contracts;

    public SectionResponseAcceptance(AttemptViewRouteRepository routes, SectionProgressService sections,
            NavigationRepository navigation, PolicySnapshotService snapshots, QuizRevisionRepository revisions,
            QuestionRevisionContractService contracts) {
        this.routes = routes;
        this.sections = sections;
        this.navigation = navigation;
        this.snapshots = snapshots;
        this.revisions = revisions;
        this.contracts = contracts;
    }

    boolean matches(UUID attemptId, UUID userId) {
        return routes.isPreparedSection(attemptId, userId);
    }

    AcceptedResponseWork.Prepared prepare(Command command, ObjectNode stable, Access access, Instant receivedAt) {
        var bound = requireAnswerable(command, access, receivedAt);
        try {
            return AcceptedResponseWork.normalize(command.formItemId(), bound.question(), bound.contracts(), stable);
        } catch (ResponseAcceptanceException | QuestionContractException failure) {
            throw AttemptCommandFailures.translate(failure).forAnswerableField(command.formItemId(), bound.question().type());
        }
    }

    ResponseAcceptanceException associateIfAnswerable(Command command, Access access, Instant receivedAt,
                                                        ResponseAcceptanceException invalid) {
        var bound = requireAnswerable(command, access, receivedAt);
        return invalid.forAnswerableField(command.formItemId(), bound.question().type());
    }

    private AnswerableQuestion requireAnswerable(Command command, Access access, Instant receivedAt) {
        require(command.expectedStateVersion() == access.stateVersion(), STALE);
        var owner = access.contentOwnerId();
        var revisionId = access.quizRevisionId();
        contracts.declareScope(owner, Set.of(revisionId));
        var state = sections.answerNavigation(access, receivedAt);
        var active = state.activeSectionId();
        require(state.activeSectionOpen(), INACTIVE);
        var members = state.layout().members().stream().filter(member -> member.sectionId().equals(active)).toList();
        var item = members.stream().filter(member -> member.formItemId().equals(command.formItemId()))
                .findFirst().orElseThrow(() -> new ResponseAcceptanceException(NOT_FOUND));
        require(SectionDeliveryEvidence.wasDelivered(navigation, state, access.attemptId(), item), NOT_FOUND);
        var accepted = navigation.acceptedInSection(access.attemptId(), access.formId(), revisionId, active);
        var cursor = state.policy().mode() == NavigationMode.SEQUENTIAL ? navigation.read(access.attemptId()).orElse(null) : null;
        if (state.delivery() == DeliveryMode.ONE_AT_A_TIME) {
            require(cursor != null && cursor.currentFormItemId().equals(item.formItemId()), NOT_FOUND);
        }
        var context = new FlatNavigation.Context(state.policy(), access.formId(),
                members.stream().map(Membership::formItemId).toList(), accepted, cursor);
        require(context.answerable(item.formItemId()), CONFLICT);
        var policy = snapshots.readCurrentSection(owner, access.policySnapshotId()).resolution().policy();
        require(policy.answerChange().mode() == AnswerChangeMode.LOCK_ON_ACCEPTANCE, UNSUPPORTED);
        var revision = revisions.findById(owner, revisionId).orElseThrow(() -> new ResponseAcceptanceException(CORRUPT));
        var question = revision.items().stream().filter(source -> source.id().equals(item.sourceItemId()))
                .findFirst().orElseThrow(() -> new ResponseAcceptanceException(CORRUPT)).question();
        require(question.type() == command.type(), INVALID_INPUT);
        var bound = contracts.resolve(owner, revisionId).get(question.id());
        require(bound != null, CORRUPT);
        return new AnswerableQuestion(question, bound);
    }

    private record AnswerableQuestion(QuestionRevision question, ResolvedQuestionContracts contracts) {}
}
