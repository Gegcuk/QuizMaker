package uk.gegc.quizmaker.features.attempt.application.impl;

import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import uk.gegc.quizmaker.features.assignment.application.AssignmentStartContextService;
import uk.gegc.quizmaker.features.assignment.application.AssignmentStartContextService.CapacityAdmission;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy;
import org.springframework.transaction.TransactionException;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContract;
import uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContractException;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands;
import uk.gegc.quizmaker.features.attempt.domain.model.form.*;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleState;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.AuthoredQuestionOrder;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.*;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.*;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.*;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException;
import uk.gegc.quizmaker.features.attempt.infra.selection.SelectionEvidenceJson;
import uk.gegc.quizmaker.features.attempt.domain.model.snapshot.PolicySnapshot;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.*;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace;
import uk.gegc.quizmaker.features.attempt.domain.repository.UngradedActivityRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AssignedActivityNoticeRepository;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import uk.gegc.quizmaker.features.attempt.infra.receipt.ReceiptDatabaseFailure;
import uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;

import java.time.Duration;
import java.util.*;
import uk.gegc.quizmaker.features.attempt.domain.model.retake.RetakeEligibility;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Collectors;

import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.require;
import static uk.gegc.quizmaker.features.attempt.domain.model.preset.LegacyPracticeRequest.*;

@Service
public class AttemptStartServiceImpl implements AttemptStartService {
    private static final Set<QuestionType> PUBLIC_PRACTICE_FAMILIES = Set.of(QuestionType.MCQ_SINGLE,
            QuestionType.MCQ_MULTI, QuestionType.TRUE_FALSE, QuestionType.FILL_GAP, QuestionType.ORDERING);

    private enum StartChannel { INTERNAL, PUBLIC_OPEN, PUBLIC_PAUSED }
    private enum AssignmentChannel { INTERNAL, SCENARIO, FORMAL_OPEN, FORMAL_PAUSED }
    private final TransactionTemplate read;
    private final AttemptAllowanceService allowance;
    private final UngradedActivityRepository activities;
    private final PracticeLanguageCapture practiceLanguages;
    private final ObjectProvider<AssignmentStartContextService> assignmentStarts;
    private final ObjectProvider<SectionedAttemptStart> sectionedStarts;
    private final ObjectProvider<BranchingAttemptService> branchStarts;
    private final ObjectProvider<AssignedScenarioParticipantFlow> scenarioFlow;
    private final ObjectProvider<AssignedCompletionActivityService> assignedActivities;
    private final ObjectProvider<AssignedActivityNoticeRepository> assignedNotices;
    private final ObjectProvider<FormalExamOpportunityService> formalOpportunities;
    private final AttemptTimingService timing;
    private final ObjectProvider<FormalExamAccommodation> accommodations;
    private final AuthenticatedSubjectResolver identity;
    private final QuizPracticeSourceService sources;
    private final AttemptPresetService presets;
    private final AttemptPolicyResolver policies;
    private final PolicySnapshotService snapshots;
    private final QuestionRevisionContractService contracts;
    private final QuestionSelectionService selection;
    private final FixedFormMaterializer forms;
    private final AttemptSubjectService subjects;
    private final AttemptLifecycleService lifecycle;
    private final ExecutionTraceService trace;
    private final CommandReceiptService receipts;
    private final MeterRegistry metrics;
    private final uk.gegc.quizmaker.features.attempt.domain.repository.NavigationRepository navigation;

    public AttemptStartServiceImpl(AuthenticatedSubjectResolver identity, QuizPracticeSourceService sources,
                                   AttemptPresetService presets, AttemptPolicyResolver policies,
                                   PolicySnapshotService snapshots, QuestionRevisionContractService contracts,
                                   QuestionSelectionService selection, FixedFormMaterializer forms,
                                   AttemptSubjectService subjects, AttemptLifecycleService lifecycle,
                                   ExecutionTraceService trace, CommandReceiptService receipts, MeterRegistry metrics,
                                   uk.gegc.quizmaker.features.attempt.domain.repository.NavigationRepository navigation, AttemptAllowanceService allowance, AttemptTimingService timing,
                                   UngradedActivityRepository activities, PlatformTransactionManager manager,
                                   PracticeLanguageCapture practiceLanguages,
                                   ObjectProvider<AssignmentStartContextService> assignmentStarts,
                                   ObjectProvider<SectionedAttemptStart> sectionedStarts,
                                   ObjectProvider<BranchingAttemptService> branchStarts,
                                   ObjectProvider<AssignedScenarioParticipantFlow> scenarioFlow,
                                   ObjectProvider<AssignedCompletionActivityService> assignedActivities,
                                   ObjectProvider<AssignedActivityNoticeRepository> assignedNotices,
                                   ObjectProvider<FormalExamOpportunityService> formalOpportunities,
                                   ObjectProvider<FormalExamAccommodation> accommodations) {
        this.read = AttemptTransactions.readCommitted(manager); this.read.setReadOnly(true);
        this.allowance = allowance; this.timing = timing; this.activities = activities;
        this.practiceLanguages = practiceLanguages;
        this.assignmentStarts = assignmentStarts;
        this.sectionedStarts = sectionedStarts;
        this.branchStarts = branchStarts;
        this.scenarioFlow = scenarioFlow;
        this.assignedActivities = assignedActivities;
        this.assignedNotices = assignedNotices;
        this.formalOpportunities = formalOpportunities;
        this.accommodations = accommodations;
        this.identity = identity; this.sources = sources; this.presets = presets; this.policies = policies;
        this.snapshots = snapshots; this.contracts = contracts; this.selection = selection; this.forms = forms;
        this.subjects = subjects; this.lifecycle = lifecycle; this.trace = trace; this.receipts = receipts; this.metrics = metrics; this.navigation = navigation;
    }

    @Override public Result start(Command command) {
        return start(command, null, null, StartChannel.INTERNAL);
    }

    @Override public Result startPublicPractice(PublicPracticeCommand command, boolean newStartsEnabled) {
        AttemptTransactions.requireCompatible(read.getTransactionManager(), true);
        require(command != null && command.revisionId() != null, INVALID_INPUT);
        var content = new ContentPolicy(command.revisionId(), 1, FormMode.PRECOMPUTED,
                SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED);
        var start = new Command(1, command.quizId(), content, command.publicationVersion(), command.key(),
                BuiltInPracticePreset.REFERENCE, LaunchContext.ORDINARY, "ALL_AT_ONCE", AnswerOrder.AUTHORED);
        return start(start, null, null, newStartsEnabled ? StartChannel.PUBLIC_OPEN : StartChannel.PUBLIC_PAUSED);
    }

    @Override public Result startTranslated(Command command, PracticeTranslationService.Selection language) {
        AttemptTransactions.requireCompatible(read.getTransactionManager(), true);
        require(language != null, INVALID_INPUT);
        return start(command, null, language, StartChannel.INTERNAL);
    }

    @Override public Result startUngraded(Command command, UngradedConfiguration configuration) {
        AttemptTransactions.requireCompatible(read.getTransactionManager(), true);
        require(configuration != null, INVALID_INPUT);
        return start(command, configuration, null, StartChannel.INTERNAL);
    }

    @Override public Result startAssignment(AssignmentCommand command) {
        return startAssignment(command, AssignmentChannel.INTERNAL).result();
    }

    @Override public AssignedScenarioStart startAssignedScenario(AssignmentCommand command) {
        return startAssignment(command, AssignmentChannel.SCENARIO);
    }

    @Override public Result startFormalExam(AssignmentCommand command, boolean newStartsEnabled) {
        return startAssignment(command, newStartsEnabled ? AssignmentChannel.FORMAL_OPEN : AssignmentChannel.FORMAL_PAUSED).result();
    }

    private AssignedScenarioStart startAssignment(AssignmentCommand command, AssignmentChannel channel) {
        return startAssignment(command, channel, null).start();
    }

    @Override public ExamTimingOffer previewAccommodatedExam(AssignmentCommand command) {
        var transaction = AttemptTransactions.readCommitted(read.getTransactionManager());
        AttemptTransactions.requireCompatible(transaction.getTransactionManager(), true);
        validateAssignment(command);
        var service = assignmentStarts.getIfUnique();
        require(service != null, ELIGIBILITY_UNAVAILABLE);
        var subject = resolveSubject();
        try {
            return transaction.execute(status -> {
                try {
                    var input = authorizeAssignment(command, AssignmentChannel.FORMAL_OPEN, service, subject, false);
                    return prepareAccommodation(command, service, input).offer();
                } catch (RuntimeException failure) { throw translate(failure); }
            });
        } catch (RuntimeException failure) { throw translate(failure); }
    }

    @Override public AccommodatedExamOutcome startAccommodatedExam(AccommodatedExamCommand launch, boolean newStartsEnabled) {
        var accommodation = accommodationService();
        require(launch != null && (launch.offerReference() == null || launch.offerReference().matches("[0-9a-f]{64}")),
                INVALID_INPUT);
        var channel = newStartsEnabled ? AssignmentChannel.FORMAL_OPEN : AssignmentChannel.FORMAL_PAUSED;
        try {
            var outcome = startAssignment(launch.assignment(), channel, launch);
            if (outcome.confirmation() != null) return new ExamTimingConfirmationRequired(outcome.confirmation());
            return new AccommodatedExamStarted(outcome.start().result(), outcome.captured());
        } catch (AttemptStartException failure) {
            accommodation.count(switch (failure.reason()) {
                case UNKNOWN_OUTCOME -> "unknown_outcome";
                case PERSISTENCE_UNAVAILABLE -> "failed";
                default -> "denied";
            });
            throw failure;
        }
    }

    private record AssignmentExecution(AssignedScenarioStart start, ExamTimingOffer confirmation, ExamTiming captured) { }

    private FormalExamAccommodation accommodationService() {
        var service = accommodations.getIfUnique();
        require(service != null, ELIGIBILITY_UNAVAILABLE);
        return service;
    }

    private AssignmentExecution startAssignment(AssignmentCommand command, AssignmentChannel channel,
            AccommodatedExamCommand launch) {
        long started = System.nanoTime();
        try {
            AttemptTransactions.requireCompatible(read.getTransactionManager(), true);
            validateAssignment(command);
            var service = assignmentStarts.getIfUnique();
            require(service != null, ELIGIBILITY_UNAVAILABLE);
            var subject = resolveSubject();
            var publication = command.publication();
            var input = JsonNodeFactory.instance.objectNode()
                    .put("context", LaunchContext.ASSIGNMENT.name()).put("version", command.version())
                    .put("assignment", publication.assignmentId().toString())
                    .put("publication", publication.snapshotId().toString())
                    .put("publicationVersion", publication.assignmentVersion());
            if (command.riskOfferId() != null) input.put("riskOfferId", command.riskOfferId().toString());
            if (launch != null) input.put("accommodationOffer", launch.offerReference());
            var request = new CommandReceipt.Request(1, subject.userId(), publication.assignmentId(),
                    AttemptCommands.Type.START, publication.snapshotId(), publication.assignmentVersion(),
                    command.key(), CanonicalCommandInput.fingerprint(1, input));
            Predicate<AssignmentInput> ready = launch == null ? null : authorized -> {
                require(channel != AssignmentChannel.FORMAL_PAUSED, STARTS_PAUSED);
                authorized.accommodation = prepareAccommodation(command, service, authorized);
                authorized.admission = service.checkCapacity(authorized.context);
                require(authorized.admission != CapacityAdmission.EXHAUSTED, CAPACITY_EXHAUSTED);
                return accommodationService().accepts(authorized.accommodation, launch.offerReference());
            };
            var result = execute(request, () -> authorizeAssignment(command, channel, service, subject, true),
                    (authorized, commandId) -> {
                        require(channel != AssignmentChannel.FORMAL_PAUSED, STARTS_PAUSED);
                        if (channel == AssignmentChannel.FORMAL_OPEN && launch == null) {
                            service.requireParticipantReadAccess(authorized.context);
                        }
                        try {
                            var acknowledgement = createAssignment(command, subject, service, authorized, commandId);
                            if (launch != null) authorized.captured = accommodationService().captured(publication.assignmentId(), acknowledgement.attemptId());
                            return Optional.of(acknowledgement);
                        } catch (RevisedExamTiming deferred) {
                            return Optional.empty();
                        }
                    }, (authorized, receipt) -> {
                        var attempt = receipt.acknowledgement().attemptId();
                        authorized.replayWarning = service.replayCapacityWarning(authorized.context, attempt);
                        if (launch != null) authorized.captured = accommodationService().captured(publication.assignmentId(), attempt);
                    }, ready);
            if (result.receipt() == null) {
                accommodationService().count("confirmation_required");
                return new AssignmentExecution(null, result.access().accommodation.offer(), null);
            }
            var stored = result.receipt();
            var ack = stored.receipt().acknowledgement();
            var admitted = result.access();
            boolean overage = stored.replayed() ? admitted.replayWarning : admitted.admission == CapacityAdmission.OVER_CAPACITY;
            var acknowledgement = new Result(ack.attemptId(), ack.resultId(), admitted.source.revisionId(),
                    ack.stateVersion(), stored.replayed(), overage ? Warning.ASSIGNMENT_CAPACITY_EXCEEDED : null);
            recordAssignmentStartAfterCompletion(acknowledgement.replayed() ? "replayed" : "success", started,
                    capacityOutcome(admitted, stored.replayed()));
            if (launch != null) {
                accommodationService().completed(stored.replayed(), admitted.accommodation);
            }
            var start = new AssignedScenarioStart(acknowledgement,
                    admitted.context.assignment().definition().availability().closesAt());
            return new AssignmentExecution(start, null, admitted.captured);
        } catch (AttemptTransactionException failure) {
            recordAssignmentStart(failure.reason().name().toLowerCase(Locale.ROOT), started);
            throw failure;
        } catch (RuntimeException failure) {
            var bounded = translate(failure);
            recordAssignmentStart(bounded.reason().name().toLowerCase(Locale.ROOT), started);
            if (bounded.reason() == CAPACITY_EXHAUSTED) recordCapacity("exhausted");
            if (bounded.reason() == CAPACITY_UNAVAILABLE) recordCapacity("unavailable");
            throw bounded;
        }
    }

    private static void validateAssignment(AssignmentCommand command) {
        require(command != null && command.publication() != null && command.key() != null, INVALID_INPUT);
        require(command.version() == 1, UNSUPPORTED_VERSION);
    }

    private AssignmentInput authorizeAssignment(AssignmentCommand command, AssignmentChannel channel,
            AssignmentStartContextService service, AttemptSubject subject, boolean start) {
        require(subject.equals(identity.resolveCurrent(subject.attemptId())), ACCESS_DENIED);
        var publication = command.publication();
        var context = service.lockAuthorizedPublication(publication, subject);
        var definition = context.assignment().definition();
        require(definition.policy().completionActivityPublicationId() == null, ACCESS_DENIED);
        boolean scenario = definition.policy().scenario() != null;
        require(channel != AssignmentChannel.SCENARIO || scenario, ACCESS_DENIED);
        if (channel == AssignmentChannel.FORMAL_OPEN || channel == AssignmentChannel.FORMAL_PAUSED) {
            require(FormalExamPolicy.REFERENCE.equals(definition.policy().preset()), ACCESS_DENIED);
            var exam = definition.policy().formalExam();
            require(exam != null && exam.supportsParticipantStart()
                    && (exam.release().rule().schedule() == null || !exam.release().rule().schedule().instant()
                            .isBefore(definition.availability().closesAt())),
                    UNSUPPORTED_CAPABILITY);
        }
        require(command.riskOfferId() == null || channel == AssignmentChannel.FORMAL_OPEN
                || channel == AssignmentChannel.FORMAL_PAUSED, UNSUPPORTED_CAPABILITY);
        var source = scenario ? sources.lockPublishedScenario(definition.quizRevisionId())
                : sources.lockPublishedRevision(definition.quizRevisionId());
        RetakeEligibility.Scope allowanceScope = null;
        if (scenario || FormalExamPolicy.REFERENCE.equals(definition.policy().preset())) {
            allowanceScope = new RetakeEligibility.Scope(subject.userId(), RetakeEligibility.ContextKind.ASSIGNMENT,
                    publication.assignmentId(), RetakeEligibility.VERSION);
            // Queue this entrant before touching the receipt's secondary unique index.
            if (start) allowance.lockAssignment(allowanceScope);
        }
        // Only a start attempt prepares the capacity lock row. A preview reserves no seat.
        if (start) service.lockCapacityForStart(context);
        return new AssignmentInput(context, source, allowanceScope);
    }

    private FormalExamAccommodation.Plan prepareAccommodation(AssignmentCommand command,
            AssignmentStartContextService service, AssignmentInput input) {
        service.requireParticipantReadAccess(input.context);
        requireFreshAssignment(command, service, input);
        var definition = input.context.assignment().definition();
        var exam = definition.policy().formalExam();
        // Certificate windows and risk offers remain on their own start path.
        require(exam != null && exam.supportsD38() && exam.certificate() == null && command.riskOfferId() == null,
                UNSUPPORTED_CAPABILITY);
        var terms = formalTerms(exam);
        allowance.checkAssignment(input.allowanceScope, terms);
        var content = new ContentPolicy(definition.quizRevisionId(), definition.contentSchemaVersion(),
                FormMode.PRECOMPUTED, SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED);
        var base = policies.resolveFormalAssignment(content, terms, input.context.closesAt());
        return accommodationService().resolve(command, input.context, base);
    }

    @Override public Result startAssignedCompletionActivity(AssignedActivityCommand command) {
        long started = System.nanoTime();
        try {
            AttemptTransactions.requireCompatible(read.getTransactionManager(), true);
            require(command != null && command.assignment() != null && command.activityId() != null
                    && command.noticeId() != null && command.noticeVersion() > 0 && command.key() != null, INVALID_INPUT);
            var service = assignmentStarts.getIfUnique();
            var activityAccess = assignedActivities.getIfUnique();
            var notices = assignedNotices.getIfUnique();
            require(service != null && activityAccess != null && notices != null, ELIGIBILITY_UNAVAILABLE);
            var subject = resolveSubject();
            var reference = command.assignment();
            var input = JsonNodeFactory.instance.objectNode().put("context", "ASSIGNED_COMPLETION_ACTIVITY")
                    .put("assignmentVersionId", reference.snapshotId().toString()).put("assignmentVersion", reference.assignmentVersion())
                    .put("activityId", command.activityId().toString()).put("noticeId", command.noticeId().toString())
                    .put("noticeVersion", command.noticeVersion());
            var request = new CommandReceipt.Request(1, subject.userId(), reference.assignmentId(), AttemptCommands.Type.START,
                    reference.snapshotId(), reference.assignmentVersion(), command.key(), CanonicalCommandInput.fingerprint(1, input));
            var result = execute(request, () -> {
                require(subject.equals(identity.resolveCurrent(subject.attemptId())), ACCESS_DENIED);
                var launch = activityAccess.lockForStart(reference, command.activityId(), subject);
                var notice = notices.lock(reference.snapshotId(), subject.userId()).orElse(null);
                boolean presented = notice != null && notice.id().equals(command.noticeId())
                        && launch.publication().noticeVersion() == command.noticeVersion();
                if (presented && notice.start() == null) service.lockCapacityForStart(launch.assignment());
                return new AssignedActivityInput(launch, notice, presented);
            }, (authorized, commandId) -> {
                var acknowledgement = createAssignedActivity(command, subject, service, authorized, commandId, activityAccess.enabled(), notices);
                authorized.verifyCapacityWarning(service, acknowledgement);
                return acknowledgement;
            }, (authorized, stored) -> {
                require(authorized.presented && stored.acknowledgement().equals(authorized.notice.start()), PERSISTENCE_UNAVAILABLE);
                authorized.verifyCapacityWarning(service, stored.acknowledgement());
            });
            var stored = result.receipt();
            var ack = stored.receipt().acknowledgement();
            var notice = result.access().notice;
            String outcome = stored.replayed() ? "replayed" : notice.start() == null ? "success" : "reopened";
            recordAssignmentStartAfterCompletion(outcome, started, null);
            return new Result(ack.attemptId(), ack.resultId(), result.access().launch.source().revisionId(),
                    ack.stateVersion(), stored.replayed(), result.access().warning);
        } catch (AttemptTransactionException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            var bounded = translate(failure);
            recordAssignmentStart(bounded.reason().name().toLowerCase(Locale.ROOT), started);
            throw bounded;
        }
    }

    private static final class AssignedActivityInput {
        private final AssignedCompletionActivityService.Launch launch;
        private final AssignedActivityNoticeRepository.Notice notice;
        private final boolean presented;
        private Warning warning;

        private AssignedActivityInput(AssignedCompletionActivityService.Launch launch,
                AssignedActivityNoticeRepository.Notice notice, boolean presented) {
            this.launch = launch;
            this.notice = notice;
            this.presented = presented;
        }

        private void verifyCapacityWarning(AssignmentStartContextService service, CommandReceipt.Acknowledgement ack) {
            if (service.replayCapacityWarning(launch.assignment(), ack.attemptId())) warning = Warning.ASSIGNMENT_CAPACITY_EXCEEDED;
        }
    }

    private CommandReceipt.Acknowledgement createAssignedActivity(AssignedActivityCommand command, AttemptSubject subject,
            AssignmentStartContextService service, AssignedActivityInput input, UUID commandId, boolean enabled,
            AssignedActivityNoticeRepository notices) {
        var context = input.launch.assignment();
        if (input.presented && input.notice.start() != null) return input.notice.start();
        require(enabled, STARTS_PAUSED);
        requireFreshAssignment(command.assignment(), service, context);
        require(input.presented, NOTICE_REQUIRED);
        var capacity = service.checkCapacity(context);
        require(capacity != CapacityAdmission.EXHAUSTED, CAPACITY_EXHAUSTED);
        var source = input.launch.source();
        var publication = input.launch.publication();
        contracts.declareScope(source.ownerId(), Set.of(source.revisionId()));
        var revision = sources.readRevision(source);
        require(revision.schemaVersion() == 1 && revision.flat() && revision.items().size() == publication.questionCount(),
                UNSUPPORTED_CAPABILITY);
        contracts.resolve(source.ownerId(), revision.id());
        var content = new ContentPolicy(revision.id(), 1, FormMode.PRECOMPUTED, SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED);
        var resolution = policies.resolve(new PolicyResolutionRequest(1, 1, PolicyResolutionRequest.HASH_ALGORITHM,
                BuiltInPracticePreset.REFERENCE, content, List.of()));
        var requirements = publication.requirements().stream().map(item -> item.sourceItemId()).collect(Collectors.toUnmodifiableSet());
        var activity = new UngradedConfiguration(ActivityContract.ResponseRetention.COMPLETION_ONLY_NO_RESPONSE_RETENTION,
                requirements, new ActivityContract.StartFacts(true));
        var acknowledgement = persistStart(subject, source.ownerId(), revision, resolution, commandId,
                null, activity, null, null, false, false);
        service.bindAttempt(command.assignment(), context, acknowledgement.attemptId(), capacity);
        require(notices.bind(input.notice.id(), acknowledgement), PERSISTENCE_UNAVAILABLE);
        return acknowledgement;
    }

    private void recordAssignmentStartAfterCompletion(String committed, long started, String capacityOutcome) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            // The receipt service has already committed its own transaction.
            recordAssignmentStart(committed, started);
            recordCapacity(capacityOutcome);
            return;
        }
        try {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    recordAssignmentStart(switch (status) {
                        case STATUS_COMMITTED -> committed;
                        case STATUS_ROLLED_BACK -> "rolled_back";
                        default -> "unknown_outcome";
                    }, started);
                    if (status == STATUS_COMMITTED) recordCapacity(capacityOutcome);
                }
            });
        } catch (RuntimeException ignored) {
            recordAssignmentStart("unknown_outcome", started);
        }
    }

    private void recordAssignmentStart(String outcome, long started) {
        try {
            metrics.timer("quizmaker.attempt.assignment.start", "version", "1", "outcome", outcome)
                    .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        } catch (RuntimeException ignored) { /* Telemetry must not affect transaction outcomes. */ }
    }

    private static String capacityOutcome(AssignmentInput input, boolean replayed) {
        if (replayed) return input.replayWarning ? "over_capacity_replayed" : null;
        return input.admission == CapacityAdmission.UNLIMITED ? null : input.admission.name().toLowerCase(Locale.ROOT);
    }

    private void recordCapacity(String outcome) {
        if (outcome == null) return;
        try {
            metrics.counter("quizmaker.attempt.assignment.capacity", "outcome", outcome).increment();
        } catch (RuntimeException ignored) { /* Telemetry must not affect transaction outcomes. */ }
    }

    private static final class AssignmentInput {
        private final AssignmentEligibility.Context context;
        private final QuizPracticeSourceService.PublishedRevision source;
        private final RetakeEligibility.Scope allowanceScope;
        private CapacityAdmission admission;
        private boolean replayWarning;
        private FormalExamAccommodation.Plan accommodation;
        private ExamTiming captured;

        private AssignmentInput(AssignmentEligibility.Context context, QuizPracticeSourceService.PublishedRevision source,
                RetakeEligibility.Scope allowanceScope) {
            this.context = context;
            this.source = source;
            this.allowanceScope = allowanceScope;
        }
    }

    private CommandReceipt.Acknowledgement createAssignment(AssignmentCommand command, AttemptSubject subject,
            AssignmentStartContextService service, AssignmentInput input, UUID commandId) {
        requireFreshAssignment(command, service, input);
        try {
            metrics.counter("quizmaker.attempt.assignment.start.eligible", "version", "1").increment();
        } catch (RuntimeException ignored) { /* Eligibility remains valid when telemetry is unavailable. */ }
        var definition = input.context.assignment().definition();
        if (definition.policy().scenario() != null) return createScenarioAssignment(subject, service, input, commandId);
        var preset = definition.policy().preset();
        boolean formal = FormalExamPolicy.REFERENCE.equals(preset);
        require(definition.policy().schemaVersion() == 1 && (formal || BuiltInPracticePreset.REFERENCE.equals(preset)),
                UNSUPPORTED_PRESET);
        var closesAt = input.context.closesAt();
        AttemptLimitPolicy formalTerms = null;
        FormalExamOpportunityService opportunities = null;
        FormalExamOpportunityService.StartPlan opportunity = null;
        if (formal) {
            var exam = definition.policy().formalExam();
            require(exam != null && exam.release() != null && closesAt != null, ELIGIBILITY_UNAVAILABLE);
            formalTerms = formalTerms(exam);
            if (input.accommodation == null) allowance.checkAssignment(input.allowanceScope, formalTerms);
            if (exam.certificate() != null || command.riskOfferId() != null) {
                opportunities = formalOpportunities.getIfUnique();
                require(opportunities != null, ELIGIBILITY_UNAVAILABLE);
                opportunity = opportunities.prepare(input.context, input.allowanceScope, input.source.ownerId(), command.riskOfferId());
                closesAt = opportunity.deadline();
            }
        }
        var admission = input.accommodation == null ? service.checkCapacity(input.context) : input.admission;
        require(admission != CapacityAdmission.EXHAUSTED, CAPACITY_EXHAUSTED);

        var source = input.source;
        contracts.declareScope(source.ownerId(), Set.of(source.revisionId()));
        var revision = sources.readRevision(source);
        require(revision.schemaVersion() == definition.contentSchemaVersion(), UNSUPPORTED_VERSION);
        require(revision.flat(), UNSUPPORTED_CAPABILITY);
        contracts.resolve(source.ownerId(), revision.id());
        var content = new ContentPolicy(revision.id(), revision.schemaVersion(), FormMode.PRECOMPUTED,
                SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED);

        PolicyResolution resolution;
        if (input.accommodation != null) {
            require(content.equals(input.accommodation.base().policy().content()), ELIGIBILITY_UNAVAILABLE);
            resolution = accommodationService().policy(input.accommodation);
        } else {
            resolution = formal ? policies.resolveFormalAssignment(content, formalTerms, closesAt)
                    : policies.resolve(new PolicyResolutionRequest(1, 1, PolicyResolutionRequest.HASH_ALGORITHM,
                            preset, content, List.of()));
        }
        var anchor = opportunity != null && opportunity.first() ? opportunity.acceptedAt() : null;
        Supplier<java.time.Instant> recheckTiming = input.accommodation == null ? null
                : () -> confirmStartTiming(command, input);
        var acknowledgement = persistStart(subject, source.ownerId(), revision, resolution,
                commandId, null, null, null, null, false, false, opportunity == null ? null : opportunity.retainedSelection(),
                anchor, recheckTiming);
        if (input.accommodation != null) {
            accommodationService().capture(command.publication().assignmentId(), acknowledgement.attemptId(), input.accommodation);
        }
        // The binding both spends the formal entrant's allowance and freezes the shared terms
        // for publication. The shared assignment head and entrant guard are held until commit.
        service.bindAttempt(command.publication(), input.context, acknowledgement.attemptId(), admission);
        if (opportunity != null) {
            var started = lifecycle.lock(acknowledgement.attemptId());
            require(started.startedAt().isBefore(opportunity.deadline()), ENTRY_CLOSED);
            opportunities.bind(input.context, input.allowanceScope, opportunity, acknowledgement.attemptId(), started.startedAt());
        }
        input.admission = admission;
        return acknowledgement;
    }

    private java.time.Instant confirmStartTiming(AssignmentCommand command, AssignmentInput input) {
        var offered = input.accommodation;
        var atStart = accommodationService().refresh(command, input.context, offered);
        input.accommodation = atStart;
        if (!atStart.effective().timing().equals(offered.effective().timing())) throw new RevisedExamTiming();
        return atStart.at();
    }

    /** Local control flow, caught before leaving the receipt's tentative JDBC work. */
    private static final class RevisedExamTiming extends RuntimeException { }

    private static AttemptLimitPolicy formalTerms(FormalExamPolicy exam) {
        return new AttemptLimitPolicy(AttemptLimitMode.FIXED_COUNT, exam.attemptLimit(),
                Duration.ofSeconds(exam.cooldownSeconds()));
    }

    private CommandReceipt.Acknowledgement createScenarioAssignment(AttemptSubject subject,
            AssignmentStartContextService service, AssignmentInput input, UUID commandId) {
        var flow = scenarioFlow.getIfUnique();
        require(flow != null && flow.enabled(), STARTS_PAUSED);
        var branch = branchStarts.getIfUnique();
        require(branch != null, ELIGIBILITY_UNAVAILABLE);
        var definition = input.context.assignment().definition();
        var scenario = definition.policy().scenario();
        var attemptLimit = scenario.attemptLimit() == null ? new AttemptLimitPolicy(AttemptLimitMode.UNLIMITED)
                : new AttemptLimitPolicy(AttemptLimitMode.FIXED_COUNT, scenario.attemptLimit(), Duration.ZERO);
        allowance.checkScenarioAssignment(input.allowanceScope, attemptLimit);
        var admission = service.checkCapacity(input.context);
        require(admission != CapacityAdmission.EXHAUSTED, CAPACITY_EXHAUSTED);
        var source = input.source;
        var content = new ContentPolicy(source.revisionId(), definition.contentSchemaVersion(), FormMode.PROGRESSIVE,
                SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED);
        var resolution = policies.resolveAssignedScenario(content, attemptLimit, definition.availability().closesAt(),
                scenario.requireAllAnswers());
        var snapshot = snapshots.createOrReplay(source.ownerId(), new PolicySnapshot(UUID.randomUUID(), resolution));
        subjects.bindOrReplay(subject.userId(), subject);
        var started = begin(snapshot, lifecycle.initialize(subject.attemptId()));
        var form = UUID.randomUUID();
        try {
            branch.bindAssigned(new BranchingAttemptService.Admission(subject.attemptId(), subject.userId(),
                    source.quizId(), source.ownerId(), source.revisionId(), snapshot.id(), form, commandId),
                    input.context, admission);
        } catch (AttemptAccessException conflict) {
            throw new AttemptStartException(switch (conflict.reason()) {
                case IN_PROGRESS -> IN_PROGRESS;
                case RETRYABLE -> RETRYABLE;
                default -> PERSISTENCE_UNAVAILABLE;
            });
        } catch (BranchingException failure) {
            throw new AttemptStartException(switch (failure.reason()) {
                case DENIED -> ACCESS_DENIED;
                case INACTIVE -> ENTRY_CLOSED;
                case UNSUPPORTED -> UNSUPPORTED_CAPABILITY;
                case RETRYABLE -> RETRYABLE;
                default -> PERSISTENCE_UNAVAILABLE;
            });
        }
        input.admission = admission;
        return new CommandReceipt.Acknowledgement(1, subject.attemptId(), form, started.rowVersion());
    }

    private static void requireFreshAssignment(AssignmentCommand command, AssignmentStartContextService service,
            AssignmentInput input) {
        requireFreshAssignment(command.publication(), service, input.context);
    }

    private static void requireFreshAssignment(AssignmentEligibility.Reference reference, AssignmentStartContextService service,
            AssignmentEligibility.Context context) {
        var decision = service.evaluateFreshStart(context);
        if (decision.outcome() != AssignmentEligibility.Outcome.ALLOW) {
            throw new AttemptStartException(switch (decision.reason()) {
                case SUPERSEDED -> STALE_PUBLICATION;
                case NOT_OPEN, CLOSED -> ENTRY_CLOSED;
                case CLOCK_UNAVAILABLE -> ELIGIBILITY_UNAVAILABLE;
                default -> ACCESS_DENIED;
            });
        }
        require(reference.equals(decision.eligibleVersion()), ELIGIBILITY_UNAVAILABLE);
        var exam = context.assignment().definition().policy().formalExam();
        require(exam == null || !exam.requiresCertificateApproval(), UNSUPPORTED_CAPABILITY);
    }

    private AttemptSubject resolveSubject() {
        return read.execute(status -> {
            try { return identity.resolve(UUID.randomUUID()); }
            catch (RuntimeException failure) { throw translate(failure); }
        });
    }

    private Result start(Command command, UngradedConfiguration ungraded, PracticeTranslationService.Selection language,
                         StartChannel channel) {
        AttemptTransactions.requireCompatible(read.getTransactionManager(), true);
        Timer.Sample timer = null;
        try { timer = Timer.start(metrics); } catch (RuntimeException ignored) { /* best effort */ }
        String outcome = "rejected";
        try {
            validate(command);
            if (ungraded != null) validateUngraded(command, ungraded);
            if (language != null) {
                PracticeLanguageCapture.validateScope(command, language.settings());
                require(PracticeLanguageCapture.validCode(language.language()) && language.previewFingerprint() != null
                        && language.previewFingerprint().matches("[0-9a-f]{64}"), INVALID_INPUT);
            }
            var subject = resolveSubject();
            boolean publicPractice = channel != StartChannel.INTERNAL;
            var request = new CommandReceipt.Request(1, subject.userId(), command.quizId(), AttemptCommands.Type.START,
                    command.content().quizRevisionId(), command.publicationVersion(), command.key(),
                    fingerprint(command, ungraded, language, publicPractice));
            var sectionStart = publicPractice ? sectionedStarts.getIfAvailable() : null;
            boolean requestedSection = sectionStart != null && sectionStart.matches(command.quizId(), command.content().quizRevisionId());
            var execution = execute(request, () -> {
                var source = publicPractice
                        ? sources.lockPublicPracticeAccess(subject.userId(), command.quizId())
                        : sources.lockAccess(subject.userId(), command.quizId());
                // Queue same-participant section starts before reserving the receipt's secondary unique key.
                // A waiting duplicate there can otherwise block an independent participant's insert.
                if (requestedSection) allowance.lockSectionStart(subject.userId(), command.content().quizRevisionId());
                return new StartAccess(source);
            },
                    (authorized, id) -> {
                        require(channel != StartChannel.PUBLIC_PAUSED, STARTS_PAUSED);
                        if (requestedSection) {
                            authorized.sectioned = true;
                            return createSectioned(command, subject, authorized.source, id, sectionStart);
                        }
                        return create(command, subject, authorized.source, id, ungraded, language, publicPractice);
                    }, (authorized, receipt) -> {
                        if (sectionStart != null) authorized.sectioned = sectionStart.wasSectioned(
                                authorized.source.ownerId(), receipt.acknowledgement().resultId());
                    });
            var result = execution.receipt();
            outcome = result.replayed() ? "replayed" : "start_returned";
            var ack = result.receipt().acknowledgement();
            return new Result(ack.attemptId(), ack.resultId(), command.content().quizRevisionId(), ack.stateVersion(),
                    result.replayed(), null, execution.access().sectioned);
        } catch (RuntimeException failure) {
            var bounded = translate(failure);
            outcome = bounded.reason().name().toLowerCase(Locale.ROOT);
            throw bounded;
        } finally {
            try {
                if (timer != null) timer.stop(Timer.builder("quizmaker.attempt.start")
                        .tags("version", "1", "strategy", command == null || command.selection() == null
                                ? "none" : command.selection().strategy().name(), "outcome", outcome).register(metrics));
            } catch (RuntimeException ignored) { /* telemetry never changes command authority */ }
        }
    }

    private record AuthorizedReceipt<T>(CommandReceipt.Result receipt, T access) { }

    private <T> AuthorizedReceipt<T> execute(CommandReceipt.Request request, Supplier<T> authorize,
            BiFunction<T, UUID, CommandReceipt.Acknowledgement> write) {
        return execute(request, authorize, write, (access, stored) -> { });
    }

    private <T> AuthorizedReceipt<T> execute(CommandReceipt.Request request, Supplier<T> authorize,
            BiFunction<T, UUID, CommandReceipt.Acknowledgement> write, BiConsumer<T, CommandReceipt.Stored> replay) {
        return execute(request, authorize, (access, id) -> Optional.ofNullable(write.apply(access, id)), replay, null);
    }

    private <T> AuthorizedReceipt<T> execute(CommandReceipt.Request request, Supplier<T> authorize,
            BiFunction<T, UUID, Optional<CommandReceipt.Acknowledgement>> write, BiConsumer<T, CommandReceipt.Stored> replay,
            Predicate<T> ready) {
        // Invocation-local state: never retained across a retry, thread or process restart.
        class Invocation {
            T access;
            AttemptStartException failure;

            <V> V checked(Supplier<V> action) {
                try { return action.get(); }
                catch (RuntimeException rejected) { failure = translate(rejected); throw failure; }
            }
        }
        var call = new Invocation();
        try {
            CommandReceiptService.Authorization check = () -> call.checked(() -> call.access = authorize.get());
            CommandReceiptService.ConditionalWork work = id -> call.checked(() -> write.apply(call.access, id));
            CommandReceiptService.ReplayCheck verify = stored -> call.checked(() -> {
                replay.accept(call.access, stored);
                return null;
            });
            var receipt = ready == null ? receipts.execute(request, check, id -> work.execute(id).orElse(null), verify)
                    : receipts.executeIf(request, check, () -> call.checked(() -> ready.test(call.access)), work, verify)
                            .orElse(null);
            return new AuthorizedReceipt<>(receipt, call.access);
        } catch (ReceiptException failure) {
            // Restore bounded callback denials only when receipt execution confirms the outcome.
            if (call.failure != null && (failure.reason() == ReceiptException.Reason.COMMAND_DENIED
                    || failure.reason() == ReceiptException.Reason.ACCESS_DENIED)) throw call.failure;
            throw failure;
        }
    }

    private static final class StartAccess {
        private final QuizPracticeSourceService.Access source;
        private boolean sectioned;

        private StartAccess(QuizPracticeSourceService.Access source) {
            this.source = source;
        }
    }

    private CommandReceipt.Acknowledgement createSectioned(Command command, AttemptSubject subject,
            QuizPracticeSourceService.Access access, UUID commandId, SectionedAttemptStart sectionStart) {
        sectionStart.requireFreshPublication(access, command.publicationVersion());
        UUID revisionId = command.content().quizRevisionId();
        contracts.declareScope(access.ownerId(), Set.of(revisionId));
        var revision = sources.readPublishedStructure(access, revisionId);
        require(revision.items().stream().allMatch(item -> PUBLIC_PRACTICE_FAMILIES.contains(item.question().type())),
                UNSUPPORTED_CAPABILITY);
        var resolution = sectionStart.resolve(revision);
        var allowanceScope = new RetakeEligibility.Scope(subject.userId(), RetakeEligibility.ContextKind.SECTION_PUBLICATION,
                revision.id(), command.publicationVersion());
        allowance.check(allowanceScope, resolution.policy().attempts());
        sectionStart.requireCaseContent(revision);
        var snapshot = snapshots.createOrReplaySection(access.ownerId(), new PolicySnapshot(UUID.randomUUID(), resolution));
        var form = sectionStart.materialize(access.ownerId(), revision, resolution.policy(), commandId, this::selectForm);
        return persistFormStart(subject, snapshot, form, commandId, allowanceScope, null, null, null, false, sectionStart);
    }

    private CommandReceipt.Acknowledgement create(Command command, AttemptSubject subject,
                                                  QuizPracticeSourceService.Access access, UUID commandId,
                                                  UngradedConfiguration ungraded,
                                                  PracticeTranslationService.Selection language, boolean publicPractice) {
        require(command.content().quizRevisionId().equals(access.currentRevisionId())
                && command.publicationVersion() == access.publicationVersion(), STALE_PUBLICATION);
        if (ungraded != null && ungraded.publication() != null) {
            switch (ungraded.publication().admission()) {
                case ALLOWED -> { }
                case PAUSED -> throw new AttemptStartException(STARTS_PAUSED);
                case STALE_PUBLICATION -> throw new AttemptStartException(STALE_PUBLICATION);
                case NOTICE_REQUIRED -> throw new AttemptStartException(NOTICE_REQUIRED);
            }
        }
        require(BuiltInPracticePreset.REFERENCE.equals(command.preset()), UNSUPPORTED_PRESET);
        var mapping = presets.mapLegacy(new LegacyPracticeRequest(1, command.legacyMode(), command.context(), true,
                access.owner() ? ResourceAuthority.OWNER : ResourceAuthority.FULL_CONTENT_EDITOR,
                access.timerEnabled() == null ? QuizTimerState.UNKNOWN
                        : access.timerEnabled() ? QuizTimerState.ENABLED : QuizTimerState.DISABLED, List.of(), null));
        if (mapping instanceof LegacyPracticeMapping.Unsupported) throw new AttemptStartException(UNSUPPORTED_LEGACY_MODE);
        require(mapping instanceof LegacyPracticeMapping.Mapped, UNSUPPORTED_CAPABILITY);
        // Declare the complete READ scope before aggregate reads; binding alone reserves WRITE.
        contracts.declareScope(access.ownerId(), Set.of(command.content().quizRevisionId()));
        var revision = sources.readRevision(access, command.content().quizRevisionId());
        require(revision.schemaVersion() == command.content().revisionSchemaVersion(), UNSUPPORTED_VERSION);
        if (publicPractice) {
            require(revision.flat() && revision.scenarioGraph() == null && !revision.items().isEmpty()
                    && revision.items().stream().allMatch(item -> PUBLIC_PRACTICE_FAMILIES.contains(item.question().type())),
                    UNSUPPORTED_CAPABILITY);
        }
        contracts.resolve(access.ownerId(), revision.id());
        var languages = language == null ? null : practiceLanguages.verify(revision, access.publicationVersion(), language);
        var overrides = new ArrayList<SourceOverrides>(command.answerOrder() == AnswerOrder.AUTHORED ? List.<SourceOverrides>of()
                : List.of(new SourceOverrides(OverrideSource.PARTICIPANT, 1,
                new AllowedChoices(Set.of(AnswerOrder.AUTHORED, AnswerOrder.SHUFFLED_PER_ATTEMPT), Set.of()),
                List.of(new AnswerOrderChoice(command.answerOrder())))));
        // lockAccess already proved current owner/full-editor authority. No participant grant is accepted.
        var authorChoices = new ArrayList<Choice>();
        if (command.draftsEnabled()) authorChoices.add(new DraftsChoice(true));
        var editable = command.editable() == null ? null : new EditableResponsesChoice(command.editable().requireAllAnswers());
        if (editable != null) authorChoices.add(editable);
        boolean configuredNavigation = !command.navigation().equals(new NavigationPolicy(NavigationMode.FREE));
        if (configuredNavigation) authorChoices.add(new NavigationChoice(command.navigation()));
        boolean configuredDelivery = command.delivery() != DeliveryMode.ALL_AT_ONCE;
        if (configuredDelivery) authorChoices.add(new DeliveryChoice(command.delivery()));
        boolean configuredSelection = !command.selection().equals(QuestionSelection.Configuration.all());
        if (configuredSelection) authorChoices.add(new SelectionChoice(SelectionPolicy.from(command.selection())));
        boolean configuredLimit = !command.attemptLimit().equals(new AttemptLimitPolicy(AttemptLimitMode.UNLIMITED));
        if (configuredLimit) authorChoices.add(new AttemptLimitChoice(command.attemptLimit()));
        boolean configuredTiming = command.timing().mode() != TimingMode.NONE;
        if (configuredTiming) authorChoices.add(new TimingChoice(command.timing()));
        if (!authorChoices.isEmpty()) overrides.add(new SourceOverrides(OverrideSource.AUTHOR, 1,
                new AllowedChoices(Set.of(), Set.of(), command.draftsEnabled() ? Set.of(true) : Set.of(),
                        configuredNavigation ? Set.of(command.navigation()) : Set.of(),
                        configuredDelivery ? Set.of(command.delivery()) : Set.of(),
                        configuredSelection ? Set.of(SelectionPolicy.from(command.selection())) : Set.of(),
                        configuredLimit ? Set.of(command.attemptLimit()) : Set.of(),
                        configuredTiming ? Set.of(command.timing()) : Set.of(),
                        editable == null ? Set.of() : Set.of(editable)), authorChoices));
        var allowanceScope = new RetakeEligibility.Scope(
                subject.userId(), RetakeEligibility.ContextKind.PUBLICATION,
                revision.id(), command.publicationVersion());
        var resolution = policies.resolve(new PolicyResolutionRequest(1, 1, PolicyResolutionRequest.HASH_ALGORITHM,
                command.preset(), command.content(), overrides));
        return persistStart(subject, access.ownerId(), revision, resolution, commandId,
                ungraded == null ? allowanceScope : null, ungraded, languages, language, command.editable() != null,
                publicPractice);
    }

    private CommandReceipt.Acknowledgement persistStart(AttemptSubject subject, UUID ownerId,
            QuizRevision revision, PolicyResolution resolution,
            UUID commandId, RetakeEligibility.Scope allowanceScope, UngradedConfiguration ungraded,
            PracticeLanguageCapture.Plan languages, PracticeTranslationService.Selection language, boolean editable,
            boolean publicPractice) {
        return persistStart(subject, ownerId, revision, resolution, commandId, allowanceScope, ungraded,
                languages, language, editable, publicPractice, null, null, null);
    }

    private CommandReceipt.Acknowledgement persistStart(AttemptSubject subject, UUID ownerId,
            QuizRevision revision, PolicyResolution resolution,
            UUID commandId, RetakeEligibility.Scope allowanceScope, UngradedConfiguration ungraded,
            PracticeLanguageCapture.Plan languages, PracticeTranslationService.Selection language, boolean editable,
            boolean publicPractice, QuestionSelection.Result retainedSelection, java.time.Instant anchor,
            Supplier<java.time.Instant> recheckTiming) {
        if (allowanceScope != null) allowance.check(allowanceScope, resolution.policy().attempts());
        var snapshot = snapshots.createOrReplay(ownerId, new PolicySnapshot(UUID.randomUUID(), resolution));
        var policy = resolution.policy();
        var config = policy.questionSelection().configuration();
        var context = config.strategy().random() ? retainedSelection == null ? new QuestionSelection.SelectionContext(1, commandId)
                : retainedSelection.evidence().random().context() : null;
        var input = QuestionSelection.Input.fromRevision(policy.content(), revision, config, List.of(), context);
        var selected = retainedSelection == null ? selectForm(input) : retainedSelection;
        require(selected != null && selected.evidence().configuration().equals(config)
                && selected.evidence().quizRevisionId().equals(revision.id())
                && selected.evidence().revisionSchemaVersion() == revision.schemaVersion()
                && selected.itemIds().size() == config.selectionSize(revision.items().size())
                && (config.equals(QuestionSelection.Configuration.all()) || !selected.itemIds().isEmpty()), SELECTION_REJECTED);
        if (config.strategy().random()) require(selected.evidence().random().context().equals(context)
                && selected.evidence().random().candidateCount() == revision.items().size(), SELECTION_REJECTED);
        if (editable) {
            var chosen = new HashSet<>(selected.itemIds());
            require(!chosen.isEmpty() && revision.items().stream().noneMatch(item -> chosen.contains(item.id())
                    && item.question().type() == uk.gegc.quizmaker.features.question.domain.model.QuestionType.HOTSPOT),
                    UNSUPPORTED_CAPABILITY);
        }
        var ordered = AuthoredQuestionOrder.order(AuthoredQuestionOrder.Input.fromRevision(policy, revision, selected.itemIds()));
        var form = new FixedForm(UUID.randomUUID(), 1, revision.id(), IntStream.range(0, ordered.itemIds().size())
                .mapToObj(n -> new FixedForm.Item(UUID.randomUUID(), ordered.itemIds().get(n), n)).toList());
        forms.materializeSelected(ownerId, new FixedFormMaterializer.Command(form, selected, ordered, policy.answerOrdering()));
        return persistFormStart(subject, snapshot, form, commandId, allowanceScope, ungraded, languages, language,
                publicPractice, null, anchor, recheckTiming);
    }

    private QuestionSelection.Result selectForm(QuestionSelection.Input input) {
        var config = input.configuration();
        if (config.strategy() != QuestionSelection.Strategy.STRATIFIED) return selection.select(input);
        String outcome = "unavailable";
        try {
            var result = selection.select(input);
            var evidence = result == null ? null : result.evidence();
            if (evidence == null || !evidence.configuration().equals(config)
                    || !evidence.quizRevisionId().equals(input.quizRevisionId())
                    || evidence.revisionSchemaVersion() != input.revisionSchemaVersion()
                    || !evidence.random().context().equals(input.context())
                    || evidence.random().candidateCount() != input.eligibleItems().size()
                    || !evidence.matchesAllocation(input.eligibleItems()))
                throw new QuestionSelectionException(QuestionSelectionException.Reason.INVALID_RESULT);
            outcome = "allocated";
            return result;
        } catch (QuestionSelectionException failure) {
            outcome = failure.reason().name().toLowerCase(Locale.ROOT);
            throw failure;
        } finally {
            var bucket = config.quotas().shares().get(0).bucket();
            String dimension = bucket.topicId() == null ? "difficulty"
                    : bucket.difficulty() == null ? "topic" : "topic_and_difficulty";
            try {
                metrics.counter("quizmaker.attempt.selection", "strategy", config.strategy().name(),
                        "version", Integer.toString(config.algorithmVersion()), "quota", dimension, "outcome", outcome)
                        .increment();
            } catch (RuntimeException ignored) { /* Allocation telemetry cannot change the start outcome. */ }
        }
    }

    private CommandReceipt.Acknowledgement persistFormStart(AttemptSubject subject, PolicySnapshot snapshot, FixedForm form,
            UUID commandId, RetakeEligibility.Scope allowanceScope, UngradedConfiguration ungraded,
            PracticeLanguageCapture.Plan languages, PracticeTranslationService.Selection language,
            boolean publicPractice, SectionedAttemptStart sectionStart) {
        return persistFormStart(subject, snapshot, form, commandId, allowanceScope, ungraded, languages, language,
                publicPractice, sectionStart, null, null);
    }

    private CommandReceipt.Acknowledgement persistFormStart(AttemptSubject subject, PolicySnapshot snapshot, FixedForm form,
            UUID commandId, RetakeEligibility.Scope allowanceScope, UngradedConfiguration ungraded,
            PracticeLanguageCapture.Plan languages, PracticeTranslationService.Selection language,
            boolean publicPractice, SectionedAttemptStart sectionStart, java.time.Instant anchor,
            Supplier<java.time.Instant> recheckTiming) {
        var policy = snapshot.resolution().policy();
        subjects.bindOrReplay(subject.userId(), subject);
        if (languages != null) practiceLanguages.save(subject.attemptId(), languages, language);
        var initial = anchor != null ? lifecycle.initializeAt(subject.attemptId(), anchor)
                : ungraded == null ? lifecycle.initialize(subject.attemptId()) : lifecycle.initializeUngraded(subject.attemptId());
        if (sectionStart == null) {
            var decision = AttemptCommands.evaluate(new AttemptCommands.Command(1, AttemptCommands.Type.START),
                    new AttemptCommands.Context(AttemptCommands.Access.VERIFIED, policy, initial.state(), 0, null, null),
                    new AttemptCommands.Metadata(0, commandId, AttemptLifecycle.CommandIdentity.FRESH));
            require(decision.outcome() == AttemptCommands.Outcome.ALLOWED, UNSUPPORTED_CAPABILITY);
        }
        // A structured start has already validated its published form and policy; both paths use the same lifecycle transition.
        var started = begin(snapshot, initial, recheckTiming == null ? anchor : recheckTiming.get());
        if (sectionStart == null && policy.navigation().mode() == NavigationMode.SEQUENTIAL) {
            require(!form.items().isEmpty(), UNSUPPORTED_CAPABILITY);
            navigation.initialize(subject.attemptId(), new uk.gegc.quizmaker.features.attempt.domain.model.navigation.FlatNavigation.Cursor(
                    form.id(), form.items().get(0).id(), 1));
        }
        var scope = new ExecutionTrace.Scope(subject.attemptId(), snapshot.id(), form.id());
        trace.append(scope, new ExecutionTrace.Event(1, UUID.randomUUID(), ExecutionTrace.Type.FORM_CREATED,
                ExecutionTrace.Actor.SYSTEM, new ExecutionTrace.Data(commandId, null, null, null, ExecutionTrace.ReasonCode.MATERIALIZED)));
        var startEventId = UUID.randomUUID();
        trace.append(scope, new ExecutionTrace.Event(1, startEventId, ExecutionTrace.Type.ATTEMPT_STARTED,
                ExecutionTrace.Actor.PARTICIPANT, new ExecutionTrace.Data(commandId, null, initial.state(), started.state(), ExecutionTrace.ReasonCode.ACCEPTED)));
        if (sectionStart == null && policy.delivery().mode() == DeliveryMode.ONE_AT_A_TIME)
            trace.append(scope, new ExecutionTrace.Event(1, UUID.randomUUID(), ExecutionTrace.Type.QUESTION_DELIVERED,
                    ExecutionTrace.Actor.PARTICIPANT, new ExecutionTrace.Data(commandId, form.items().get(0).id(), null, null, ExecutionTrace.ReasonCode.DELIVERED)));
        if (sectionStart != null) sectionStart.initializeTiming(subject.attemptId());
        if (allowanceScope != null) {
            allowance.bind(allowanceScope, subject.attemptId(), startEventId, publicPractice);
        } else if (ungraded != null) {
            bindUngraded(subject.attemptId(), form, ungraded);
        }
        return new CommandReceipt.Acknowledgement(1, subject.attemptId(), form.id(), started.rowVersion());
    }

    private LifecycleState begin(PolicySnapshot snapshot, LifecycleState initial) {
        return begin(snapshot, initial, null);
    }

    private LifecycleState begin(PolicySnapshot snapshot, LifecycleState initial, java.time.Instant anchor) {
        var transition = AttemptLifecycle.evaluate(initial.state(), AttemptLifecycle.Event.START, AttemptLifecycle.Context.fresh());
        require(transition instanceof AttemptLifecycle.Advance, UNSUPPORTED_CAPABILITY);
        var next = ((AttemptLifecycle.Advance) transition).state();
        var started = anchor == null ? lifecycle.save(initial.attemptId(), 0, next)
                : lifecycle.startAt(initial.attemptId(), next, anchor);
        timing.capture(snapshot, started);
        UncommittedAttemptStarts.record(started.attemptId());
        return started;
    }

    private void bindUngraded(UUID attemptId, FixedForm form, UngradedConfiguration configuration) {
        var selected = new HashSet<UUID>();
        var requirements = form.items().stream().map(item -> {
            selected.add(item.sourceItemId());
            return new ActivityContract.ItemRequirement(item.id(), configuration.requiredSourceItems().contains(item.sourceItemId()));
        }).toList();
        require(!requirements.isEmpty() && selected.containsAll(configuration.requiredSourceItems()), SELECTION_REJECTED);
        var policy = new ActivityContract.UngradedPolicy(ActivityContract.VERSION, configuration.retention(),
                new ActivityContract.ParticipationRequirements(requirements));
        ActivityContract.start(policy, configuration.startFacts());
        activities.bind(new UngradedActivityRepository.Binding(attemptId, form.id(), policy, configuration.startFacts()));
    }

    private static void validateUngraded(Command command, UngradedConfiguration configuration) {
        require(configuration.retention() != null && configuration.requiredSourceItems() != null
                && configuration.startFacts() != null, INVALID_INPUT);
        var publication = configuration.publication();
        if (publication != null) {
            require(publication.publicationId() != null && publication.noticeId() != null
                    && publication.noticeVersion() > 0 && publication.admission() != null, INVALID_INPUT);
        }
        // This internal composition uses the already supported flat online form. It has no
        // timed, sequential, editable-response, or shared assessment allowance integration.
        require(command.delivery() == DeliveryMode.ALL_AT_ONCE
                && command.navigation().equals(new NavigationPolicy(NavigationMode.FREE))
                && command.editable() == null && !command.draftsEnabled() && command.timing().mode() == TimingMode.NONE
                && command.attemptLimit().equals(new AttemptLimitPolicy(AttemptLimitMode.UNLIMITED)), UNSUPPORTED_CAPABILITY);
        require(configuration.retention() != ActivityContract.ResponseRetention.COMPLETION_ONLY_NO_RESPONSE_RETENTION
                || configuration.startFacts().privacyNoticePresented()
                || (publication != null && publication.admission() != ActivityAdmission.ALLOWED), UNSUPPORTED_CAPABILITY);
    }

    static void validate(Command c) {
        require(c != null, INVALID_INPUT);
        require(c.version() == 1, UNSUPPORTED_VERSION);
        require(c.quizId() != null && c.content() != null && c.publicationVersion() > 0 && c.key() != null
                && c.preset() != null && c.context() != null && c.legacyMode() != null && c.legacyMode().length() <= 32
                && c.answerOrder() != null && c.navigation() != null && c.delivery() != null && c.selection() != null && c.attemptLimit() != null && c.timing() != null, INVALID_INPUT);
        require(c.content().formMode() == FormMode.PRECOMPUTED, UNSUPPORTED_CAPABILITY);
        require(c.editable() == null || c.draftsEnabled() && c.delivery() == DeliveryMode.ALL_AT_ONCE
                && c.navigation().mode() == NavigationMode.FREE, UNSUPPORTED_CAPABILITY);
    }

    private static CommandReceipt.Fingerprint fingerprint(Command c, UngradedConfiguration ungraded,
            PracticeTranslationService.Selection language, boolean publicPractice) {
        var json = JsonNodeFactory.instance.objectNode();
        json.put("version", c.version()).put("quiz", c.quizId().toString())
                .put("revision", c.content().quizRevisionId().toString()).put("publicationVersion", c.publicationVersion())
                .put("revisionVersion", c.content().revisionSchemaVersion()).put("formMode", c.content().formMode().name())
                .put("sections", c.content().sections().name()).put("cases", c.content().cases().name())
                .put("preset", c.preset().id()).put("presetVersion", c.preset().version())
                .put("context", c.context().name()).put("legacyMode", c.legacyMode()).put("answerOrder", c.answerOrder().name());
        if (publicPractice) json.put("publicPractice", true);
        if (c.delivery() != DeliveryMode.ALL_AT_ONCE) json.put("delivery", c.delivery().name());
        // Preserve exact fingerprints for starts created before #542 with drafts disabled.
        if (c.draftsEnabled()) json.put("draftsEnabled", true);
        if (c.editable() != null) json.putObject("editable").put("requireAllAnswers", c.editable().requireAllAnswers());
        if (!c.navigation().equals(new NavigationPolicy(NavigationMode.FREE))) {
            var nav = json.putObject("navigation").put("mode", c.navigation().mode().name());
            var rules = c.navigation().rules();
            if (rules != null) nav.putObject("rules").put("version", rules.version())
                    .put("allowSkipAndReturn", rules.allowSkipAndReturn()).put("allowAcceptedRevisit", rules.allowAcceptedRevisit());
        }
        if (!c.selection().equals(QuestionSelection.Configuration.all())) {
            var selected = json.putObject("selection").put("version", c.selection().version())
                    .put("strategy", c.selection().strategy().name()).put("algorithmVersion", c.selection().algorithmVersion());
            if (c.selection().count() != null) selected.put("count", c.selection().count());
            if (c.selection().percentageBasisPoints() != null) selected.put("percentageBasisPoints", c.selection().percentageBasisPoints());
            if (c.selection().quotas() != null) selected.set("quotas", SelectionEvidenceJson.quotaTree(c.selection().quotas()));
            if (c.selection().strategy() == QuestionSelection.Strategy.MANUAL_SET) {
                var ids = selected.putArray("manualItemIds"); c.selection().manualItemIds().forEach(id -> ids.add(id.toString()));
            }
        }
        if (!c.attemptLimit().equals(new AttemptLimitPolicy(AttemptLimitMode.UNLIMITED))) {
            var limits = json.putObject("attemptLimit").put("mode", c.attemptLimit().mode().name())
                    .put("cooldownSeconds", c.attemptLimit().cooldown().getSeconds()).put("cooldownNanos", c.attemptLimit().cooldown().getNano());
            if (c.attemptLimit().maximumAttempts() != null) limits.put("maximumAttempts", c.attemptLimit().maximumAttempts());
        }
        if (c.timing().mode() != TimingMode.NONE) json.set("timing", com.fasterxml.jackson.databind.json.JsonMapper.builder()
                .addModule(uk.gegc.quizmaker.features.attempt.infra.policy.TimingPolicyJson.module()).build().valueToTree(c.timing()));
        if (ungraded != null) {
            var activity = json.putObject("activity").put("version", ActivityContract.VERSION)
                    .put("kind", ActivityContract.Kind.UNGRADED.name()).put("retention", ungraded.retention().name())
                    .put("privacyNoticePresented", ungraded.startFacts().privacyNoticePresented());
            var required = activity.putArray("requiredSourceItems");
            ungraded.requiredSourceItems().stream().map(UUID::toString).sorted().forEach(required::add);
            var publication = ungraded.publication();
            if (publication != null) {
                activity.remove("privacyNoticePresented");
                activity.put("publicationId", publication.publicationId().toString())
                        .put("noticeId", publication.noticeId().toString())
                        .put("noticeVersion", publication.noticeVersion());
            }
        }
        if (language != null) {
            var settings = language.settings();
            var translation = json.putObject("translation").put("language", language.language())
                    .put("preview", language.previewFingerprint()).put("allowMixed", settings.allowMixed())
                    .put("allowSwitch", settings.allowSwitch());
            var languages = translation.putArray("languages");
            settings.languages().stream().sorted().forEach(languages::add);
        }
        return CanonicalCommandInput.fingerprint(1, json);
    }

    static AttemptStartException translate(RuntimeException failure) {
        AttemptTransactionException.preserve(failure);
        if (failure instanceof AttemptStartException start) return new AttemptStartException(start.reason(), start.nextEligibleAt());
        if (failure instanceof ActivityContractException) return new AttemptStartException(UNSUPPORTED_CAPABILITY);
        if (failure instanceof uk.gegc.quizmaker.features.attempt.domain.model.section.SectionCommandException section)
            return new AttemptStartException(switch (section.reason()) {
                case NOT_FOUND, UNAUTHENTICATED -> ACCESS_DENIED;
                case RETRYABLE -> RETRYABLE;
                case UNSUPPORTED -> UNSUPPORTED_CAPABILITY;
                default -> PERSISTENCE_UNAVAILABLE;
            });
        if (failure instanceof SubjectResolutionException subject) return new AttemptStartException(switch (subject.reason()) {
            case UNAUTHENTICATED -> UNAUTHENTICATED;
            case UNAVAILABLE -> PERSISTENCE_UNAVAILABLE;
            default -> ACCESS_DENIED;
        });
        if (failure instanceof ReceiptException receipt) return new AttemptStartException(switch (receipt.reason()) {
            case CONFLICT -> CONFLICT;
            case IN_PROGRESS -> IN_PROGRESS;
            case RETRYABLE -> RETRYABLE;
            case EXPIRED -> EXPIRED;
            case UNKNOWN_OUTCOME -> UNKNOWN_OUTCOME;
            case ACCESS_DENIED -> ACCESS_DENIED;
            case INVALID_INPUT -> INVALID_INPUT;
            case UNSUPPORTED_VERSION -> UNSUPPORTED_VERSION;
            default -> PERSISTENCE_UNAVAILABLE;
        });
        if (failure instanceof QuestionSelectionException selected)
            return new AttemptStartException(switch (selected.reason()) {
                case SEED_UNAVAILABLE -> SELECTION_UNAVAILABLE;
                case UNSUPPORTED_VERSION, UNSUPPORTED_REVISION_VERSION, UNSUPPORTED_STRATEGY_VERSION -> UNSUPPORTED_VERSION;
                default -> SELECTION_REJECTED;
            });
        if (failure instanceof ContractResolutionException contract)
            return new AttemptStartException(contract.reason() == ContractResolutionException.Reason.PERSISTENCE_UNAVAILABLE
                    ? PERSISTENCE_UNAVAILABLE : CONTRACT_UNAVAILABLE);
        if (failure instanceof FixedFormException form)
            return new AttemptStartException(form.reason() == FixedFormException.Reason.PERSISTENCE_UNAVAILABLE
                    ? PERSISTENCE_UNAVAILABLE : MATERIAL_UNAVAILABLE);
        if (failure instanceof FormMaterializationException form)
            return new AttemptStartException(form.reason() == FormMaterializationException.Reason.PERSISTENCE_UNAVAILABLE
                    ? PERSISTENCE_UNAVAILABLE : MATERIAL_UNAVAILABLE);
        if (failure instanceof uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException)
            return new AttemptStartException(ACCESS_DENIED);
        if (failure instanceof AssignmentPublicationException assignment)
            return new AttemptStartException(switch (assignment.reason()) {
                case UNAVAILABLE -> ACCESS_DENIED;
                case CAPACITY_UNAVAILABLE -> CAPACITY_UNAVAILABLE;
                default -> PERSISTENCE_UNAVAILABLE;
            });
        if (failure instanceof uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTimingException timed)
            return new AttemptStartException(switch (timed.reason()) {
                case CLOSED -> ENTRY_CLOSED; case INVALID -> INVALID_INPUT; case UNSUPPORTED -> UNSUPPORTED_VERSION;
                default -> PERSISTENCE_UNAVAILABLE;
            });
        if (failure instanceof PresetResolutionException) return new AttemptStartException(UNSUPPORTED_PRESET);
        if (failure instanceof DataAccessException || failure instanceof TransactionException
                || failure instanceof DatabaseConflictException)
            return new AttemptStartException(switch (ReceiptDatabaseFailure.reason(failure)) {
                case RETRYABLE -> RETRYABLE;
                case IN_PROGRESS -> IN_PROGRESS;
                default -> PERSISTENCE_UNAVAILABLE;
            });
        // A dependency failure never retains its cause, payload or arbitrary exception message.
        return new AttemptStartException(PERSISTENCE_UNAVAILABLE);
    }
}
