package uk.gegc.quizmaker.features.attempt.application.impl;

import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.attempt.api.dto.AttemptFormResponse;
import uk.gegc.quizmaker.features.attempt.api.dto.NavigationPosition;
import uk.gegc.quizmaker.features.attempt.api.dto.ParticipantAnswerSemantics.LabelAvailability;
import uk.gegc.quizmaker.features.attempt.api.dto.ParticipantAttemptSection;
import uk.gegc.quizmaker.features.attempt.api.dto.ParticipantAttemptSection.CasePassage;
import uk.gegc.quizmaker.features.attempt.api.dto.ParticipantAttemptSection.SectionSemantics;
import uk.gegc.quizmaker.features.attempt.api.dto.ParticipantAttemptTiming;
import uk.gegc.quizmaker.features.attempt.api.dto.ParticipantAttemptView;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService.Access;
import uk.gegc.quizmaker.features.attempt.application.ParticipantFormProjector;
import uk.gegc.quizmaker.features.attempt.application.SectionProgressService;
import uk.gegc.quizmaker.features.attempt.application.PolicySnapshotService;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.Execution;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptViewRouteRepository;
import uk.gegc.quizmaker.features.attempt.application.AuthenticatedSubjectResolver;
import uk.gegc.quizmaker.features.result.application.ParticipantResultService;
import uk.gegc.quizmaker.features.attempt.application.SectionProgressService.DeliveryState;
import uk.gegc.quizmaker.features.attempt.application.SectionProgressService.NavigationState;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout.Membership;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.FlatNavigation;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.FlatNavigation.Cursor;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.FormOptionOrder;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AnswerChangeMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.DeliveryMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.NavigationMode;
import uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.FixedFormRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.FormOptionOrderRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.NavigationRepository;
import uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService;
import uk.gegc.quizmaker.features.quiz.application.QuizCaseContentReader;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.Binding;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.ReadScope;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionCaseBlock;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static uk.gegc.quizmaker.features.attempt.application.ParticipantViewDisclosureReader.ContentVisibility.VISIBLE;
import static uk.gegc.quizmaker.features.attempt.application.ParticipantViewDisclosureReader.ContentVisibility.WITHHELD;
import static uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.Reason.CORRUPT;
import static uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.Reason.NOT_FOUND;

/** Section-scoped projection inside the participant view's READ COMMITTED transaction. */
@Component
public class SectionParticipantView {
    private final AttemptAccessService access;
    private final SectionProgressService sections;
    private final NavigationRepository navigation;
    private final AcceptedResponseRepository responses;
    private final FixedFormRepository forms;
    private final FormOptionOrderRepository orders;
    private final QuizRevisionRepository revisions;
    private final QuestionRevisionContractService contracts;
    private final QuizCaseContentReader caseText;
    private final PolicySnapshotService snapshots;
    private final ParticipantResultService results;
    private final AttemptViewRouteRepository routes;
    private final AuthenticatedSubjectResolver subjects;

    public SectionParticipantView(AttemptAccessService access, SectionProgressService sections, NavigationRepository navigation,
            AcceptedResponseRepository responses, FixedFormRepository forms, FormOptionOrderRepository orders,
            QuizRevisionRepository revisions, QuestionRevisionContractService contracts, QuizCaseContentReader caseText,
            PolicySnapshotService snapshots, ParticipantResultService results, AttemptViewRouteRepository routes,
            AuthenticatedSubjectResolver subjects) {
        this.access = access;
        this.sections = sections;
        this.navigation = navigation;
        this.responses = responses;
        this.forms = forms;
        this.orders = orders;
        this.revisions = revisions;
        this.contracts = contracts;
        this.caseText = caseText;
        this.snapshots = snapshots;
        this.results = results;
        this.routes = routes;
        this.subjects = subjects;
    }

    ParticipantAttemptView read(UUID attemptId, UUID readbackItemId) {
        var granted = access.requireSectionAccess(attemptId, AttemptAccessService.Operation.VIEW);
        contracts.declareScope(granted.contentOwnerId(), Set.of(granted.quizRevisionId()));
        var delivery = sections.deliveryState(granted);
        var state = delivery.navigation();
        boolean readback = readbackItemId != null;
        var selection = readback ? closedSelection(granted, state, readbackItemId) : activeSelection(granted, state);
        var content = selection.members().isEmpty() ? null : readContent(granted, delivery, selection.members());
        var lifecycle = granted.lifecycle();
        var overallTiming = ParticipantAttemptTiming.from(delivery.overallTiming(), delivery.observedAt());
        var section = new ParticipantAttemptSection(delivery.sectionVersion(), delivery.phase(), selection.sectionId(), readback,
                selection.firstDeliveryVersion(), readback ? null : ParticipantAttemptSection.SectionClock.from(delivery.timing()),
                content == null ? List.of() : content.passages(), content == null ? null : new SectionSemantics(
                        readback ? SectionSemantics.Instruction.CLOSED_SECTION_READBACK : SectionSemantics.Instruction.SECTION_CONTENT,
                        LabelAvailability.UNAVAILABLE));
        var actions = new ArrayList<Type>();
        actions.add(Type.VIEW_ATTEMPT);
        if (selection.navigationAllowed()) actions.add(Type.NAVIGATE_TO_ITEM);
        boolean prepared = routes.isPreparedSection(attemptId, subjects.resolveCurrent(attemptId).userId());
        if (prepared && !readback && granted.canCreateAttempt() && content != null) {
            var accepted = navigation.acceptedInSection(attemptId, granted.formId(), granted.quizRevisionId(), selection.sectionId());
            var policy = snapshots.readCurrentSection(granted.contentOwnerId(), granted.policySnapshotId()).resolution().policy();
            if (policy.answerChange().mode() == AnswerChangeMode.LOCK_ON_ACCEPTANCE
                    && selection.members().stream().anyMatch(item -> !accepted.contains(item.formItemId())
                            && (selection.cursor() == null || selection.cursor().currentFormItemId().equals(item.formItemId()))))
                actions.add(Type.SUBMIT_ANSWER);
        }
        var result = prepared && lifecycle.state().execution() == Execution.SUBMITTED
                ? results.readSection(granted, snapshots.readCurrentSection(granted.contentOwnerId(),
                        granted.policySnapshotId()).resolution(), state.layout().members().size()).orElse(null) : null;
        return new ParticipantAttemptView(ParticipantAttemptView.Representation.POLICY_DRIVEN, 1, attemptId,
                granted.quizId(), granted.quizRevisionId(), granted.formId(), granted.stateVersion(), 1,
                lifecycle.state().execution(), lifecycle.state().answers(), lifecycle.startedAt(), lifecycle.submittedAt(),
                overallTiming == null ? ParticipantAttemptView.Timing.UNTIMED : ParticipantAttemptView.Timing.TIMED,
                content == null ? WITHHELD : VISIBLE, content == null ? null : content.items(), actions, result,
                NavigationPosition.from(selection.cursor()), overallTiming, null, null, section);
    }

    private Selection closedSelection(Access granted, NavigationState state, UUID itemId) {
        var member = state.layout().members().stream().filter(item -> itemId.equals(item.formItemId()))
                .findFirst().orElseThrow(() -> new AttemptDeliveryException(NOT_FOUND));
        if (!state.attemptOpen() || !closed(state, member.sectionId()) || state.policy().rules() == null
                || !state.policy().acceptedRevisit() || !responses.exists(granted.attemptId(), itemId)
                || !SectionDeliveryEvidence.wasDelivered(navigation, state, granted.attemptId(), member)) {
            throw new AttemptDeliveryException(NOT_FOUND);
        }
        return new Selection(member.sectionId(), List.of(member), null, null, false);
    }

    private Selection activeSelection(Access granted, NavigationState state) {
        var section = state.activeSectionId();
        if (!state.activeSectionOpen()) return new Selection(section, List.of(), null, null, false);

        var active = state.layout().members().stream().filter(item -> section.equals(item.sectionId())).toList();
        require(!active.isEmpty());
        var cursor = state.policy().mode() == NavigationMode.SEQUENTIAL ? navigation.read(granted.attemptId()).orElse(null) : null;
        var accepted = state.policy().rules() == null ? Set.<UUID>of() : navigation.acceptedInSection(
                granted.attemptId(), granted.formId(), granted.quizRevisionId(), section);
        if (state.delivery() == DeliveryMode.ALL_AT_ONCE) {
            if (!SectionDeliveryEvidence.forSection(state, granted.attemptId(), section).saved(navigation)) {
                return new Selection(section, List.of(), null, cursor == null ? 0L : cursor.version(), true);
            }
            var members = active.stream().filter(item -> state.policy().acceptedRevisit() || !accepted.contains(item.formItemId())).toList();
            if (state.policy().mode() == NavigationMode.FREE) {
                return new Selection(section, members, null, null, state.policy().rules() != null && !members.isEmpty());
            }
            require(cursor != null && granted.formId().equals(cursor.formId())
                    && active.stream().anyMatch(item -> item.formItemId().equals(cursor.currentFormItemId())));
            var context = new FlatNavigation.Context(state.policy(), granted.formId(),
                    active.stream().map(Membership::formItemId).toList(), accepted, cursor);
            return new Selection(section, members, cursor, null, context.hasPermittedTransition());
        }

        require(state.policy().mode() == NavigationMode.SEQUENTIAL);
        if (cursor == null) return new Selection(section, List.of(), null, 0L, true);
        require(granted.formId().equals(cursor.formId())
                && navigation.wasDelivered(granted.attemptId(), granted.formId(), cursor.currentFormItemId()));
        var current = state.layout().members().stream().filter(item -> cursor.currentFormItemId().equals(item.formItemId()))
                .findFirst().orElseThrow(() -> new AttemptDeliveryException(CORRUPT));
        if (closed(state, current.sectionId())) return new Selection(section, List.of(), null, cursor.version(), true);
        require(section.equals(current.sectionId()));
        var context = new FlatNavigation.Context(state.policy(), granted.formId(),
                active.stream().map(Membership::formItemId).toList(), accepted, cursor);
        return new Selection(section, context.readable(current.formItemId()) ? List.of(current) : List.of(), cursor, null,
                context.hasPermittedTransition());
    }

    private Content readContent(Access granted, DeliveryState delivery, List<Membership> visible) {
        var layout = delivery.navigation().layout();
        var owner = granted.contentOwnerId();
        var savedForms = forms.findByIds(owner, List.of(granted.formId()));
        var savedOrders = orders.findByIds(owner, List.of(granted.formId()));
        require(savedForms.size() == 1 && savedOrders.size() == 1);
        var form = savedForms.get(0);
        var order = savedOrders.get(0);
        require(order.policy().equals(delivery.navigation().answerOrdering()));
        var revision = revisions.findById(owner, granted.quizRevisionId()).orElseThrow(() -> new AttemptDeliveryException(CORRUPT));
        require(revision.structured() && layout.equals(StructuredFormLayout.capture(form, revision, layout.policyId())));
        var selectedPerCase = layout.members().stream().filter(item -> item.caseId() != null)
                .collect(Collectors.groupingBy(Membership::caseId, Collectors.counting()));
        require(revision.caseBlocks().stream().filter(RevisionCaseBlock::atomic).allMatch(block -> {
            long selected = selectedPerCase.getOrDefault(block.id(), 0L);
            return selected == 0 || selected == block.itemIds().size();
        }));

        var visibleIds = visible.stream().map(Membership::formItemId).collect(Collectors.toUnmodifiableSet());
        var visibleForm = new FixedForm(form.id(), form.schemaVersion(), form.quizRevisionId(),
                form.items().stream().filter(item -> visibleIds.contains(item.id())).toList());
        var visibleOrder = new FormOptionOrder(order.formId(), order.schemaVersion(), order.policy(),
                order.items().stream().filter(item -> visibleIds.contains(item.formItemId())).toList());
        var material = ParticipantFormProjector.projectStructured(visibleForm, revision, visibleOrder, contracts.resolve(owner, revision.id()));
        var items = AttemptFormResponse.items(material).stream().map(item -> new ParticipantAttemptView.Item(
                item.id(), item.position(), item.type(), item.questionText(), item.content(), null)).toList();
        return new Content(items, passages(granted, layout, revision, visible));
    }

    private List<CasePassage> passages(Access granted, StructuredFormLayout layout, QuizRevision revision, List<Membership> visible) {
        var members = visible.stream().filter(item -> item.caseId() != null).collect(Collectors.groupingBy(Membership::caseId));
        if (members.isEmpty()) return List.of();

        var revisionCases = revision.caseBlocks().stream().collect(Collectors.toMap(RevisionCaseBlock::id, Function.identity()));
        var bindings = layout.cases().stream().filter(block -> members.containsKey(block.sourceId())).map(block ->
                new Binding(block.sourceId(), revisionCases.get(block.sourceId()).stimulusRevisionId())).toList();
        var snapshots = caseText.read(new ReadScope(granted.quizId(), revision.id(), granted.contentOwnerId()), Set.copyOf(bindings));
        require(snapshots.keySet().equals(Set.copyOf(bindings)));
        var result = new ArrayList<CasePassage>();
        for (var binding : bindings) {
            var passage = snapshots.get(binding);
            result.add(new CasePassage(binding.caseId(), passage.version(), passage.text(),
                    members.get(binding.caseId()).stream().sorted(java.util.Comparator.comparingInt(Membership::casePosition))
                            .map(Membership::formItemId).toList()));
        }
        return List.copyOf(result);
    }

    private static boolean closed(NavigationState state, UUID sectionId) {
        return state.layout().sections().stream().limit(state.closedCount()).anyMatch(section -> sectionId.equals(section.sourceId()));
    }

    private static void require(boolean valid) {
        if (!valid) throw new AttemptDeliveryException(CORRUPT);
    }

    private record Selection(UUID sectionId, List<Membership> members, Cursor cursor, Long firstDeliveryVersion,
                             boolean navigationAllowed) {}
    private record Content(List<ParticipantAttemptView.Item> items, List<CasePassage> passages) {}
}
