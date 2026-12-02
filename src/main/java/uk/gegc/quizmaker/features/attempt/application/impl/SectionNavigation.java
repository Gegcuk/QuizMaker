package uk.gegc.quizmaker.features.attempt.application.impl;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService.Access;
import uk.gegc.quizmaker.features.attempt.application.ExecutionTraceService;
import uk.gegc.quizmaker.features.attempt.application.NavigationService.Command;
import uk.gegc.quizmaker.features.attempt.application.ParticipantFormProjector;
import uk.gegc.quizmaker.features.attempt.application.SectionProgressService;
import uk.gegc.quizmaker.features.attempt.application.SectionProgressService.NavigationState;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout.Membership;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.FlatNavigation;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.FlatNavigation.Cursor;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.NavigationException;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.FormOptionOrder;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.OptionOrderException;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.DeliveryMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.NavigationMode;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace;
import uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.FormOptionOrderRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.NavigationRepository;
import uk.gegc.quizmaker.features.question.application.QuestionContractRegistry;
import uk.gegc.quizmaker.features.quiz.application.QuizCaseContentReader;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.ReadScope;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionIntegrityException;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;

import static uk.gegc.quizmaker.features.attempt.domain.model.navigation.NavigationException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.navigation.NavigationException.require;

/** Structured navigation runs inside the authorized canonical command transaction. */
final class SectionNavigation {
    private final SectionProgressService sections;
    private final AcceptedResponseRepository answers;
    private final NavigationRepository navigation;
    private final ExecutionTraceService trace;
    private final QuizCaseContentReader caseContent;
    private final QuizRevisionRepository revisions;
    private final FormOptionOrderRepository orders;
    private final QuestionContractRegistry contracts;

    SectionNavigation(SectionProgressService sections, AcceptedResponseRepository answers,
                      NavigationRepository navigation, ExecutionTraceService trace, QuizCaseContentReader caseContent,
                      QuizRevisionRepository revisions, FormOptionOrderRepository orders, QuestionContractRegistry contracts) {
        this.sections = sections;
        this.answers = answers;
        this.navigation = navigation;
        this.trace = trace;
        this.caseContent = caseContent;
        this.revisions = revisions;
        this.orders = orders;
        this.contracts = contracts;
    }

    CommandReceipt.Acknowledgement deliverFirst(Command command, UUID commandId, long expectedSectionVersion,
                                                Access granted) {
        var delivery = sections.deliveryState(granted);
        var state = delivery.navigation();
        require(delivery.sectionVersion() == expectedSectionVersion
                && granted.stateVersion() == command.expectedStateVersion(), STALE);
        require(state.activeSectionOpen(), INACTIVE);

        var attempt = granted.attemptId();
        var form = state.layout().formId();
        var scope = new ExecutionTrace.Scope(attempt, granted.policySnapshotId(), form);
        var marker = SectionDeliveryEvidence.forSection(state, attempt, state.activeSectionId());
        boolean wholeSection = state.delivery() == DeliveryMode.ALL_AT_ONCE;
        if (wholeSection) require(!marker.saved(navigation), STALE);
        var cursor = navigation.read(attempt).orElse(null);
        long version = cursor == null ? 0 : cursor.version();
        require(command.expectedNavigationVersion() != null && version == command.expectedNavigationVersion(), STALE);
        if (cursor != null) {
            var previous = state.layout().members().stream()
                    .filter(item -> item.formItemId().equals(cursor.currentFormItemId()))
                    .findFirst().orElseThrow(() -> new NavigationException(CORRUPT));
            require(cursor.formId().equals(form) && SectionDeliveryEvidence.wasDelivered(navigation, state, attempt, previous), CORRUPT);
            require(state.layout().sections().stream().limit(state.closedCount())
                    .anyMatch(section -> section.sourceId().equals(previous.sectionId())), TRANSITION_DENIED);
        }

        var first = marker.firstItemId();
        requireDeliverable(granted, state, state.layout().members().stream().filter(member ->
                wholeSection ? state.activeSectionId().equals(member.sectionId()) : first.equals(member.formItemId())).toList());
        Cursor next = null;
        if (state.policy().mode() == NavigationMode.SEQUENTIAL) {
            require(version < Long.MAX_VALUE, STALE);
            next = new Cursor(form, first, version + 1);
            if (cursor == null) navigation.initialize(attempt, next);
            else require(navigation.move(attempt, version, first), STALE);
        } else require(cursor == null && wholeSection, CORRUPT);
        trace.append(scope, new ExecutionTrace.Event(1, wholeSection ? marker.eventId() : UUID.randomUUID(),
                ExecutionTrace.Type.QUESTION_DELIVERED, ExecutionTrace.Actor.PARTICIPANT,
                new ExecutionTrace.Data(commandId, first, null, null, ExecutionTrace.ReasonCode.DELIVERED)));
        return record(commandId, granted, scope, first, next,
                next == null ? ExecutionTrace.ReasonCode.DELIVERED : ExecutionTrace.ReasonCode.NAVIGATED);
    }

    CommandReceipt.Acknowledgement move(Command command, UUID commandId, boolean next,
                                        Instant receivedAt, Access granted) {
        var state = sections.navigationState(granted, receivedAt);
        var attemptId = granted.attemptId();
        var formId = state.layout().formId();
        var target = command.formItemId();
        boolean oneAtATime = state.delivery() == DeliveryMode.ONE_AT_A_TIME;
        require(!next || oneAtATime, UNSUPPORTED);
        boolean closedReadback = !next && authorizeTarget(state, attemptId, target);
        require(state.attemptOpen() && (closedReadback || state.activeSectionOpen()), INACTIVE);
        require(granted.stateVersion() == command.expectedStateVersion(), STALE);

        boolean sequential = state.policy().mode() == NavigationMode.SEQUENTIAL;
        var expected = command.expectedNavigationVersion();
        require(sequential == (expected != null), INVALID_INPUT);
        var cursor = sequential ? navigation.read(attemptId)
                .orElseThrow(() -> new NavigationException(TRANSITION_DENIED)) : null;
        if (cursor != null) {
            require(cursor.formId().equals(formId), CORRUPT);
            require(cursor.version() == expected, STALE);
        }
        var scope = new ExecutionTrace.Scope(attemptId, granted.policySnapshotId(), formId);
        if (closedReadback) {
            // Record the permitted read without moving or disclosing the working position.
            return record(commandId, granted, scope, target, null, ExecutionTrace.ReasonCode.LOCKED);
        }

        var activeItems = state.layout().members().stream()
                .filter(item -> item.sectionId().equals(state.activeSectionId()))
                .map(StructuredFormLayout.Membership::formItemId).toList();
        require(!activeItems.isEmpty(), CORRUPT);
        if (cursor != null) {
            // Opening the next section does not deliver its first item. Delivery anchors the cursor.
            var currentId = cursor.currentFormItemId();
            require(activeItems.contains(currentId), TRANSITION_DENIED);
            var current = state.layout().members().stream().filter(item -> item.formItemId().equals(currentId))
                    .findFirst().orElseThrow(() -> new NavigationException(CORRUPT));
            require(SectionDeliveryEvidence.wasDelivered(navigation, state, attemptId, current), CORRUPT);
        }
        var accepted = cursor == null ? Set.<UUID>of() : navigation.acceptedInSection(attemptId, formId,
                state.layout().revisionId(), state.activeSectionId());
        var context = new FlatNavigation.Context(state.policy(), formId, activeItems, accepted, cursor);
        var selected = next ? context.next() : target;
        if (oneAtATime && !next) {
            require(activeItems.indexOf(selected) <= activeItems.indexOf(cursor.currentFormItemId()), NOT_FOUND);
        }
        context.check(selected, expected);
        if (cursor != null && !cursor.currentFormItemId().equals(selected)) {
            if (oneAtATime) requireDeliverable(granted, state, state.layout().members().stream()
                    .filter(member -> selected.equals(member.formItemId())).toList());
            require(cursor.version() < Long.MAX_VALUE && navigation.move(attemptId, cursor.version(), selected), STALE);
            cursor = new Cursor(formId, selected, cursor.version() + 1);
            if (next) {
                append(scope, commandId, selected, ExecutionTrace.Type.QUESTION_DELIVERED,
                        ExecutionTrace.ReasonCode.DELIVERED);
            }
        }
        return record(commandId, granted, scope, selected, cursor, ExecutionTrace.ReasonCode.NAVIGATED);
    }

    private void requireDeliverable(Access granted, NavigationState state, List<Membership> members) {
        require(!members.isEmpty(), CORRUPT);
        requireCaseText(granted, members);
        var sourceIds = members.stream().map(Membership::sourceItemId).collect(Collectors.toUnmodifiableSet());
        try {
            var savedOrders = orders.findByIds(granted.contentOwnerId(), List.of(granted.formId()));
            require(savedOrders.size() == 1 && savedOrders.get(0).policy().equals(state.answerOrdering()), CORRUPT);
            var ordersByItem = savedOrders.get(0).items().stream()
                    .collect(Collectors.toMap(FormOptionOrder.Item::formItemId, Function.identity()));
            var questions = revisions.findSectionQuestions(granted.contentOwnerId(), granted.quizRevisionId(), sourceIds);
            require(questions.keySet().equals(sourceIds), CORRUPT);
            for (var member : members) {
                var question = questions.get(member.sourceItemId());
                var order = ordersByItem.get(member.formItemId());
                require(order != null && order.sourceItemId().equals(member.sourceItemId())
                        && order.binding().equals(question.binding()), CORRUPT);
                ParticipantFormProjector.requireTextDelivery(question.question(), contracts.resolve(question.binding()),
                        order.optionIds());
            }
        } catch (OptionOrderException failure) {
            throw new NavigationException(failure.reason() == OptionOrderException.Reason.PERSISTENCE_UNAVAILABLE
                    ? UNAVAILABLE : CORRUPT);
        } catch (RevisionIntegrityException failure) {
            throw new NavigationException(failure.reason() == RevisionIntegrityException.Reason.PERSISTENCE_UNAVAILABLE
                    ? UNAVAILABLE : CORRUPT);
        }
    }

    private void requireCaseText(Access granted, List<Membership> members) {
        var cases = members.stream().map(Membership::caseId).filter(Objects::nonNull)
                .collect(Collectors.toUnmodifiableSet());
        if (cases.isEmpty()) return;
        try {
            caseContent.requireAvailable(new ReadScope(granted.quizId(), granted.quizRevisionId(), granted.contentOwnerId()), cases);
        } catch (CaseContentException failure) {
            throw new NavigationException(switch (failure.reason()) {
                case PERSISTENCE_UNAVAILABLE, UNKNOWN_OUTCOME -> UNAVAILABLE;
                default -> CORRUPT;
            });
        }
    }

    private boolean authorizeTarget(NavigationState state, UUID attemptId, UUID target) {
        var layout = state.layout();
        var member = layout.members().stream().filter(item -> target.equals(item.formItemId()))
                .findFirst().orElseThrow(() -> new NavigationException(NOT_FOUND));
        boolean closed = layout.sections().stream().limit(state.closedCount())
                .anyMatch(section -> section.sourceId().equals(member.sectionId()));
        if (closed) {
            require(state.policy().rules() != null && state.policy().acceptedRevisit()
                    && answers.exists(attemptId, target), NOT_FOUND);
        } else {
            require(member.sectionId().equals(state.activeSectionId()), NOT_FOUND);
            require(state.policy().acceptedRevisit() || !answers.exists(attemptId, target), NOT_FOUND);
        }
        require(SectionDeliveryEvidence.wasDelivered(navigation, state, attemptId, member), NOT_FOUND);
        return closed;
    }

    private CommandReceipt.Acknowledgement record(UUID commandId, Access granted,
            ExecutionTrace.Scope scope, UUID target, Cursor cursor, ExecutionTrace.ReasonCode reason) {
        navigation.record(new NavigationRepository.Result(commandId, granted.attemptId(), target, cursor));
        // Use the command ID as the immutable trace event ID so acknowledgements can retrieve
        // the original view kind by index, without consulting the section's later state.
        trace.append(scope, new ExecutionTrace.Event(1, commandId, ExecutionTrace.Type.ITEM_NAVIGATED,
                ExecutionTrace.Actor.PARTICIPANT, new ExecutionTrace.Data(commandId, target, null, null, reason)));
        return new CommandReceipt.Acknowledgement(1, granted.attemptId(), commandId, granted.stateVersion());
    }

    private void append(ExecutionTrace.Scope scope, UUID commandId, UUID target,
                        ExecutionTrace.Type type, ExecutionTrace.ReasonCode reason) {
        trace.append(scope, new ExecutionTrace.Event(1, UUID.randomUUID(), type, ExecutionTrace.Actor.PARTICIPANT,
                new ExecutionTrace.Data(commandId, target, null, null, reason)));
    }
}
