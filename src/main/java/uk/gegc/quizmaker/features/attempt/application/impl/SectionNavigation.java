package uk.gegc.quizmaker.features.attempt.application.impl;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService.Access;
import uk.gegc.quizmaker.features.attempt.application.ExecutionTraceService;
import uk.gegc.quizmaker.features.attempt.application.NavigationService.Command;
import uk.gegc.quizmaker.features.attempt.application.SectionProgressService;
import uk.gegc.quizmaker.features.attempt.application.SectionProgressService.NavigationState;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.FlatNavigation;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.FlatNavigation.Cursor;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.NavigationException;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.DeliveryMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.NavigationMode;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace;
import uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.NavigationRepository;

import static uk.gegc.quizmaker.features.attempt.domain.model.navigation.NavigationException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.navigation.NavigationException.require;

/** Structured navigation runs inside the authorized canonical command transaction. */
final class SectionNavigation {
    private final SectionProgressService sections;
    private final AcceptedResponseRepository answers;
    private final NavigationRepository navigation;
    private final ExecutionTraceService trace;

    SectionNavigation(SectionProgressService sections, AcceptedResponseRepository answers,
                      NavigationRepository navigation, ExecutionTraceService trace) {
        this.sections = sections;
        this.answers = answers;
        this.navigation = navigation;
        this.trace = trace;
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
            return record(commandId, granted, scope, target, null, true);
        }

        var activeItems = state.layout().members().stream()
                .filter(item -> item.sectionId().equals(state.activeSectionId()))
                .map(StructuredFormLayout.Membership::formItemId).toList();
        require(!activeItems.isEmpty(), CORRUPT);
        if (cursor != null) {
            // Opening the next section does not deliver its first item. Delivery anchors the cursor.
            require(activeItems.contains(cursor.currentFormItemId()), TRANSITION_DENIED);
            require(navigation.wasDelivered(attemptId, formId, cursor.currentFormItemId()), CORRUPT);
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
            require(cursor.version() < Long.MAX_VALUE && navigation.move(attemptId, cursor.version(), selected), STALE);
            cursor = new Cursor(formId, selected, cursor.version() + 1);
            if (next) {
                append(scope, commandId, selected, ExecutionTrace.Type.QUESTION_DELIVERED,
                        ExecutionTrace.ReasonCode.DELIVERED);
            }
        }
        return record(commandId, granted, scope, selected, cursor, false);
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
        require(navigation.wasDelivered(attemptId, layout.formId(), target), NOT_FOUND);
        return closed;
    }

    private CommandReceipt.Acknowledgement record(UUID commandId, Access granted,
            ExecutionTrace.Scope scope, UUID target, Cursor cursor, boolean closedReadback) {
        navigation.record(new NavigationRepository.Result(commandId, granted.attemptId(), target, cursor));
        // Use the command ID as the immutable trace event ID so acknowledgements can retrieve
        // the original view kind by index, without consulting the section's later state.
        trace.append(scope, new ExecutionTrace.Event(1, commandId, ExecutionTrace.Type.ITEM_NAVIGATED,
                ExecutionTrace.Actor.PARTICIPANT, new ExecutionTrace.Data(commandId, target, null, null,
                closedReadback ? ExecutionTrace.ReasonCode.LOCKED : ExecutionTrace.ReasonCode.NAVIGATED)));
        return new CommandReceipt.Acknowledgement(1, granted.attemptId(), commandId, granted.stateVersion());
    }

    private void append(ExecutionTrace.Scope scope, UUID commandId, UUID target,
                        ExecutionTrace.Type type, ExecutionTrace.ReasonCode reason) {
        trace.append(scope, new ExecutionTrace.Event(1, UUID.randomUUID(), type, ExecutionTrace.Actor.PARTICIPANT,
                new ExecutionTrace.Data(commandId, target, null, null, reason)));
    }
}
