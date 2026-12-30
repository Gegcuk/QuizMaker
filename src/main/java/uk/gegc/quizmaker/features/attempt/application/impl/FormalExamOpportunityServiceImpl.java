package uk.gegc.quizmaker.features.attempt.application.impl;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.assignment.application.AssignmentStartContextService;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Context;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy.CompletionMode;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository.RetainedFormalPublication;
import uk.gegc.quizmaker.features.attempt.application.AttemptAllowanceService;
import uk.gegc.quizmaker.features.attempt.application.AuthenticatedSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AttemptLimitMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AttemptLimitPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.retake.RetakeEligibility;
import uk.gegc.quizmaker.features.attempt.domain.model.retake.RetakeEligibility.Scope;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubject;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptAllowanceRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.FixedFormRepository;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.repository.FormalExamOpportunityRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.FormalExamOpportunityRepository.Closure;
import uk.gegc.quizmaker.features.attempt.domain.repository.FormalExamOpportunityRepository.GradedAttempt;
import uk.gegc.quizmaker.features.attempt.domain.repository.FormalExamOpportunityRepository.Offer;
import uk.gegc.quizmaker.features.attempt.domain.repository.FormalExamOpportunityRepository.State;
import uk.gegc.quizmaker.features.result.application.CapturedResultRelease;
import uk.gegc.quizmaker.features.result.application.ResultSelectionService;
import uk.gegc.quizmaker.features.result.application.ResultSelectionService.FormalScore;
import uk.gegc.quizmaker.features.result.domain.model.ResultSelection;
import uk.gegc.quizmaker.features.result.domain.model.ResultSelection.RiskConsent;
import uk.gegc.quizmaker.features.result.domain.model.disclosure.ResultDisclosure;
import uk.gegc.quizmaker.features.result.domain.repository.ResultReleaseRepository;
import uk.gegc.quizmaker.features.result.domain.repository.ResultSelectionRepository;

import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.require;

@Service
public class FormalExamOpportunityServiceImpl implements FormalExamOpportunityService {
    private final FormalExamOpportunityRepository opportunities;
    private final AttemptAllowanceRepository allowances;
    private final AttemptAllowanceService allowanceGuard;
    private final AssignmentStartContextService assignments;
    private final AuthenticatedSubjectResolver identity;
    private final ResultSelectionService selection;
    private final ResultSelectionRepository selectedResults;
    private final ResultReleaseRepository releases;
    private final FixedFormRepository forms;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public FormalExamOpportunityServiceImpl(FormalExamOpportunityRepository opportunities, AttemptAllowanceRepository allowances,
            AttemptAllowanceService allowanceGuard, AssignmentStartContextService assignments, AuthenticatedSubjectResolver identity,
            ResultSelectionService selection, ResultSelectionRepository selectedResults, ResultReleaseRepository releases, FixedFormRepository forms,
            Clock clock, MeterRegistry metrics, PlatformTransactionManager manager) {
        this.opportunities = opportunities;
        this.allowances = allowances;
        this.allowanceGuard = allowanceGuard;
        this.assignments = assignments;
        this.identity = identity;
        this.selection = selection;
        this.selectedResults = selectedResults;
        this.releases = releases;
        this.forms = forms;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = AttemptTransactions.readCommitted(manager);
    }

    /** Invoked after the assignment and entrant guard are locked, before a fresh start creates effects. */
    @Override public StartPlan prepare(Context context, Scope scope, UUID contentOwner, UUID riskOffer) {
        var exam = context.assignment().definition().policy().formalExam();
        if (exam.certificate() == null) {
            require(riskOffer == null, CONFLICT);
            return new StartPlan(null, context.closesAt(), false, null, null);
        }
        var current = inspect(context, scope);
        require(current.closure() == null && current.now().isBefore(current.close()), ENTRY_CLOSED);
        var first = current.state() == null;
        require(!first || current.facts().starts().isEmpty(), ELIGIBILITY_UNAVAILABLE);
        require(!current.waitingForAutomaticGrade(), ELIGIBILITY_UNAVAILABLE);
        Offer offer = null;
        if (riskOffer != null) {
            require(exam.certificate().riskRetake() && !first, CONFLICT);
            offer = opportunities.offer(scope).filter(saved -> saved.id().equals(riskOffer)
                    && matches(saved, current.selected()) && current.now().isBefore(saved.deadline())
                    && !saved.deadline().isAfter(current.close())).orElseThrow(() -> new AttemptStartException(CONFLICT));
        }
        var close = first ? cap(current.now(), current.close(), exam.certificate().windowSeconds()) : current.close();
        return new StartPlan(first ? null : retainedSelection(current.state(), contentOwner),
                offer == null ? close : offer.deadline(), first, offer, current.now());
    }

    private QuestionSelection.Result retainedSelection(State state, UUID owner) {
        var form = forms.findByIdsForShare(owner, List.of(state.firstFormId())).stream().findFirst()
                .orElseThrow(() -> new AttemptStartException(ELIGIBILITY_UNAVAILABLE));
        var evidence = forms.readSelection(form).orElseThrow(() -> new AttemptStartException(ELIGIBILITY_UNAVAILABLE));
        return new QuestionSelection.Result(1, evidence, form.items().stream().map(FixedForm.Item::sourceItemId).toList());
    }

    @Override public void bind(Context context, Scope scope, StartPlan plan, UUID attempt, Instant startedAt) {
        if (context.assignment().definition().policy().formalExam().certificate() == null) return;
        if (plan.first()) opportunities.open(scope, context.assignment().id(), attempt, startedAt);
        if (plan.risk() != null) {
            var start = selectedResults.start(attempt);
            require(plan.risk().deadline().equals(start.deadline()), CONFLICT);
            try {
                selection.recordRiskConsent(new RiskConsent(plan.risk().id(), attempt, start.policySnapshotId(),
                        plan.acceptedAt(), start.deadline(), plan.risk().resultId(), plan.risk().resultVersion()));
            } catch (ResultSelection.Failure failure) {
                throw new AttemptStartException(failure.reason() == ResultSelection.Reason.CONFLICT
                        ? CONFLICT : ELIGIBILITY_UNAVAILABLE);
            }
        }
        opportunities.clearOffer(scope);
    }

    @Override public Progress read(AssignmentEligibility.Reference reference) {
        return participant(reference, (context, scope) -> progress(context, reconcile(context, scope), null));
    }

    @Override public Progress offerRisk(AssignmentEligibility.Reference reference) {
        return participant(reference, (context, scope) -> {
            require(assignments.evaluateFreshStart(context).outcome() == AssignmentEligibility.Outcome.ALLOW, ENTRY_CLOSED);
            var exam = context.assignment().definition().policy().formalExam();
            require(exam != null && !exam.requiresCertificateApproval(), UNSUPPORTED_CAPABILITY);
            var current = inspect(context, scope);
            require(current.exam().certificate() != null && current.exam().certificate().riskRetake()
                    && current.state() != null && current.selected() != null && current.closure() == null
                    && current.assessment().decision().outcome() == RetakeEligibility.Outcome.ALLOW
                    && current.now().isBefore(current.close()), CONFLICT);
            var existing = opportunities.offer(scope).filter(saved -> matches(saved, current.selected())
                    && current.now().isBefore(saved.deadline()) && !saved.deadline().isAfter(current.close()));
            var offer = existing.orElseGet(() -> {
                var deadline = earlier(current.close(), current.now().plusSeconds(FormalExamPolicy.RULES.durationSeconds()));
                var created = new Offer(UUID.randomUUID(), current.selected().resultId(), current.selected().version(), deadline);
                opportunities.saveOffer(scope, created);
                return created;
            });
            return progress(context, current, new RiskOffer(offer.id(), offer.deadline()));
        });
    }

    @Override public Progress finalizeOpportunity(AssignmentEligibility.Reference reference, UUID key) {
        require(key != null, INVALID_INPUT);
        return participant(reference, (context, scope) -> {
            var current = inspect(context, scope);
            require(current.exam().certificate() != null && current.exam().certificate().completionMode() == CompletionMode.LEARNER_CHOICE
                    && current.state() != null, CONFLICT);
            if (current.state().closure() == Closure.LEARNER) {
                require(key.equals(current.state().finalizeKey()), CONFLICT);
                return progress(context, current, null);
            }
            require(!current.finalizationRequiresPassFailDisclosure() && current.closure() == null && !current.active(), CONFLICT);
            close(scope, current.now(), Closure.LEARNER, key);
            return progress(context, inspect(context, scope), null);
        });
    }

    @Override public Optional<Proof> proof(Context context, Approval approval) {
        var captured = context.assignment();
        var eligibility = evaluateIssuance(new AssignmentEligibility.Reference(captured.assignmentId(), captured.id(),
                captured.version()), context.subject(), approval);
        return eligibility instanceof IssuanceEligibility.Eligible eligible ? Optional.of(eligible.proof()) : Optional.empty();
    }

    @Override public IssuanceEligibility evaluateIssuance(AssignmentEligibility.Reference publication,
            AttemptSubject subject, Approval approval) {
        require(TransactionSynchronizationManager.isActualTransactionActive(), ELIGIBILITY_UNAVAILABLE);
        AttemptTransactions.requireCompatible(transaction.getTransactionManager(), true);
        var context = assignments.lockPreviewPublication(publication, subject);
        var scope = scope(context);
        allowanceGuard.lockAssignment(scope);
        return issuanceEligibility(reconcile(context, scope), scope, approval);
    }

    @Override public ReplacementEvaluation evaluateReplacement(RetainedFormalPublication publication, Scope scope) {
        require(TransactionSynchronizationManager.isActualTransactionActive(), ELIGIBILITY_UNAVAILABLE);
        AttemptTransactions.requireCompatible(transaction.getTransactionManager(), true);
        require(scope.kind() == RetakeEligibility.ContextKind.ASSIGNMENT, ELIGIBILITY_UNAVAILABLE);
        var current = inspect(publication.id(), publication.policy(), publication.closesAt(), scope, false);
        require(current.state() != null && current.state().closure() != null, ELIGIBILITY_UNAVAILABLE);
        return new ReplacementEvaluation(ResultSelection.SelectedVersion.from(current.selected()),
                issuanceEligibility(current, scope, null));
    }

    private IssuanceEligibility issuanceEligibility(Snapshot current, Scope scope, Approval approval) {
        var terms = current.exam().certificate();
        var selected = current.selected();
        if (terms == null || current.state() == null) return IssuanceEligibility.Waiting.INELIGIBLE;
        if (current.closure() == null || current.active() || current.unresolvedResult()) {
            return IssuanceEligibility.Waiting.PENDING;
        }
        if (selected == null || selected.basisPoints() < FormalExamPolicy.RULES.passBasisPoints()) {
            return IssuanceEligibility.Waiting.INELIGIBLE;
        }
        var grade = current.grades().stream()
                .filter(g -> g.officiallyReleased() && g.resultId().equals(selected.resultId())).findFirst();
        if (grade.isEmpty()) return IssuanceEligibility.Waiting.PENDING;
        if (terms.approvalRequired() && (approval == null || !selected.resultId().equals(approval.resultId())
                || selected.version() != approval.resultVersion())) {
            return IssuanceEligibility.Waiting.APPROVAL_REQUIRED;
        }
        // A projection can predate damage to the release evidence or originate from an early score.
        var release = CapturedResultRelease.find(releases, selected.resultId(), grade.get().gradedAt(), () -> true)
                .filter(captured -> captured.formalRule().filter(current.exam().release().rule()::equals).isPresent())
                .orElseThrow(() -> new AttemptStartException(ELIGIBILITY_UNAVAILABLE)).release();
        var dueAt = terms.notBefore() == null || terms.notBefore().isBefore(release.releasedAt())
                ? release.releasedAt() : terms.notBefore();
        if (current.now().isBefore(dueAt)) return new IssuanceEligibility.Deferred(dueAt);
        return new IssuanceEligibility.Eligible(new Proof(scope.contextId(), current.state().publicationId(),
                scope.subjectId(), current.state().finalizedAt(), selected.resultId(), selected.version(),
                release.id(), release.version()));
    }

    private Snapshot reconcile(Context context, Scope scope) {
        var current = inspect(context, scope);
        if (current.closure() == null || current.state().closure() != null) return current;
        close(scope, current.now(), current.closure(), null);
        return inspect(context, scope);
    }

    private void close(Scope scope, Instant at, Closure cause, UUID key) {
        opportunities.close(scope, at, cause, key);
        opportunities.clearOffer(scope);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try { metrics.counter("quizmaker.attempt.formal.opportunity.closed", "reason", cause.name()).increment(); }
                catch (RuntimeException ignored) { /* Telemetry cannot change the committed outcome. */ }
            }
        });
    }

    private Snapshot inspect(Context context, Scope scope) {
        return inspect(context.assignment(), context.closesAt(), scope);
    }

    @Override public boolean permitsAdjustment(uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Snapshot assignment,
            Instant closesAt, Scope scope) {
        var current = inspect(assignment, closesAt, scope);
        return current.closure() == null && current.now().isBefore(current.close());
    }

    private Snapshot inspect(uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Snapshot assignment,
            Instant closesAt, Scope scope) {
        return inspect(assignment.id(), assignment.definition().policy().formalExam(), closesAt, scope, true);
    }

    private Snapshot inspect(UUID publicationId, FormalExamPolicy exam, Instant closesAt, Scope scope,
                             boolean projectMissingScores) {
        require(exam != null && exam.supportsParticipantStart() && closesAt != null, UNSUPPORTED_CAPABILITY);
        var now = CommandReceipt.time(clock.instant());
        var policy = new AttemptLimitPolicy(AttemptLimitMode.FIXED_COUNT, exam.attemptLimit(), Duration.ofSeconds(exam.cooldownSeconds()));
        var facts = allowances.readAssignment(scope, policy);
        var assessment = RetakeEligibility.assess(new RetakeEligibility.Context(1, scope, RetakeEligibility.Access.VERIFIED,
                RetakeEligibility.Entry.OPEN, new RetakeEligibility.Policy(1, policy.maximumAttempts(), policy.cooldown()), facts), now);
        require(assessment.remainingAttempts() != null, ELIGIBILITY_UNAVAILABLE);
        var state = opportunities.find(scope).orElse(null);
        require(state == null || state.publicationId().equals(publicationId), STALE_PUBLICATION);
        require(state == null || exam.certificate() != null, ELIGIBILITY_UNAVAILABLE);
        var close = state == null ? closesAt : cap(state.firstStartedAt(), closesAt, exam.certificate().windowSeconds());
        var grades = opportunities.grades(scope, publicationId);
        var selected = select(grades, exam, projectMissingScores);
        boolean active = facts.starts().stream().anyMatch(a -> a.execution() == RetakeEligibility.Execution.ACTIVE);
        boolean automatic = exam.certificate() != null && exam.certificate().completionMode() == CompletionMode.AUTOMATIC_SUCCESS;
        var outcomes = state == null ? null : opportunities.outcomes(scope, publicationId, FormalExamPolicy.RULES.passBasisPoints());
        var submittedIds = facts.starts().stream().filter(a -> a.execution() == RetakeEligibility.Execution.COMPLETED)
                .map(RetakeEligibility.StartFact::id).toList();
        var gradedIds = grades.stream().map(GradedAttempt::attemptId).collect(Collectors.toSet());
        // READ_COMMITTED can see a grade in outcomes that the earlier selection did not see.
        // Keep the admission gate closed until selection has also observed every submitted attempt.
        boolean awaitingGrade = automatic && (outcomes != null && outcomes.awaitingGrade()
                || !gradedIds.containsAll(submittedIds));
        boolean passingGrade = outcomes != null && outcomes.passingGrade();
        if (passingGrade && exam.certificate().riskRetake()) {
            // Risk retakes require earlyScore, so the selected version is visible to this learner.
            // A superseded passing grade cannot automatically close the opportunity.
            passingGrade = !outcomes.unresolvedRisk() && selected != null
                    && selected.basisPoints() >= FormalExamPolicy.RULES.passBasisPoints();
        }
        var closure = closure(state, now, close, active, automatic, passingGrade, assessment.remainingAttempts());
        // A submitted result can determine the closure even when it is not the learner's current score.
        var releasedIds = grades.stream().filter(GradedAttempt::officiallyReleased)
                .map(GradedAttempt::attemptId).collect(Collectors.toSet());
        boolean passFailRestricted = !submittedIds.isEmpty()
                && (!exam.release().rule().categories().contains(ResultDisclosure.Category.PASS_FAIL)
                    || !releasedIds.containsAll(submittedIds));
        return new Snapshot(exam, state, now, close, facts, assessment, active, awaitingGrade,
                outcomes != null && (outcomes.unresolvedResult() || outcomes.unresolvedRisk()),
                passFailRestricted, grades, selected, closure);
    }

    private ResultSelection.Reference select(List<GradedAttempt> grades, FormalExamPolicy exam, boolean projectMissing) {
        var visible = grades.stream().filter(grade -> grade.officiallyReleased() || exam.earlyScore() != null).toList();
        var missing = visible.stream().filter(grade -> grade.projectedScope() == null)
                .map(grade -> new FormalScore(grade.resultId(), grade.officiallyReleased())).toList();
        require(projectMissing || missing.isEmpty(), ELIGIBILITY_UNAVAILABLE);
        Map<UUID, ResultSelection.Location> projected = projectMissing ? selection.projectFormalScores(missing) : Map.of();
        UUID scope = null;
        UUID result = null;
        for (var grade : visible) {
            var scopeId = grade.projectedScope() == null ? projected.get(grade.resultId()).scopeId() : grade.projectedScope();
            if (scope != null && exam.certificate() != null) require(scope.equals(scopeId), CONFLICT);
            scope = scopeId;
            result = grade.resultId();
        }
        return result == null ? null : selectedResults.location(result).flatMap(selection::read)
                .map(ResultSelection.View::selected).orElse(null);
    }

    private static Closure closure(State state, Instant now, Instant close, boolean active, boolean automatic,
            boolean passingGrade, long remaining) {
        if (state == null || active) return null;
        if (state.closure() != null) return state.closure();
        if (!now.isBefore(close)) return Closure.WINDOW_CLOSED;
        if (!passingGrade) return null;
        if (automatic) return Closure.SUCCESS;
        return remaining == 0 ? Closure.EXHAUSTED : null;
    }

    private static boolean matches(Offer offer, ResultSelection.Reference selected) {
        return selected != null && offer.resultId().equals(selected.resultId()) && offer.resultVersion() == selected.version();
    }

    private static Instant earlier(Instant first, Instant second) {
        return first.isBefore(second) ? first : second;
    }

    private static Instant cap(Instant started, Instant outerClose, long windowSeconds) {
        return Duration.between(started, outerClose).compareTo(Duration.ofSeconds(windowSeconds)) > 0
                ? started.plusSeconds(windowSeconds) : outerClose;
    }

    private Progress progress(Context context, Snapshot snapshot, RiskOffer offer) {
        var terms = snapshot.exam().certificate();
        boolean canShowScore = snapshot.exam().earlyScore() != null
                || snapshot.exam().release().rule().categories().contains(ResultDisclosure.Category.TOTAL_SCORE);
        boolean learnerClosed = snapshot.closure() == Closure.LEARNER;
        boolean windowOpen = snapshot.now().isBefore(snapshot.close());
        boolean continuationAllowedWithoutResult = windowOpen && !learnerClosed
                && !snapshot.exam().requiresCertificateApproval()
                && snapshot.assessment().decision().outcome() == RetakeEligibility.Outcome.ALLOW
                && assignments.evaluateFreshStart(context).outcome() == AssignmentEligibility.Outcome.ALLOW;
        boolean finalizationAllowedWithoutResult = windowOpen && !learnerClosed && !snapshot.active() && snapshot.state() != null
                && terms != null && terms.completionMode() == CompletionMode.LEARNER_CHOICE;
        // A visible WINDOW_CLOSED would distinguish a missed pass from an earlier hidden SUCCESS.
        boolean outcomeVisible = !snapshot.passFailRestricted() || learnerClosed;
        Boolean canContinue = continuationAllowedWithoutResult
                && snapshot.passFailRestricted() && terms != null && terms.completionMode() == CompletionMode.AUTOMATIC_SUCCESS
                ? null : continuationAllowedWithoutResult && snapshot.closure() == null && !snapshot.waitingForAutomaticGrade();
        Boolean canFinalize = finalizationAllowedWithoutResult && snapshot.finalizationRequiresPassFailDisclosure()
                ? null : finalizationAllowedWithoutResult && snapshot.closure() == null;
        return new Progress(terms == null ? null : terms.completionMode(), snapshot.assessment().remainingAttempts(),
                snapshot.close(), snapshot.state() == null || !outcomeVisible ? null : snapshot.state().finalizedAt(),
                outcomeVisible ? snapshot.closure() : null,
                canContinue, canFinalize, !canShowScore || snapshot.selected() == null ? null : snapshot.selected().basisPoints(), offer);
    }

    private <T> T participant(AssignmentEligibility.Reference reference, Operation<T> operation) {
        require(reference != null, INVALID_INPUT);
        try {
            AttemptTransactions.requireCompatible(transaction.getTransactionManager(), true);
            return transaction.execute(status -> {
                try {
                    var subject = identity.resolveCurrent(UUID.randomUUID());
                    var context = assignments.lockAuthorizedPublication(reference, subject);
                    assignments.requireParticipantReadAccess(context);
                    var scope = scope(context);
                    allowanceGuard.lockAssignment(scope);
                    return operation.perform(context, scope);
                } catch (AssignmentPublicationException failure) {
                    throw AttemptStartServiceImpl.translate(failure);
                } catch (ResultSelection.Failure failure) {
                    throw new AttemptStartException(failure.reason() == ResultSelection.Reason.CONFLICT ? CONFLICT : ELIGIBILITY_UNAVAILABLE);
                } catch (RuntimeException failure) {
                    throw AttemptStartServiceImpl.translate(failure);
                }
            });
        } catch (RuntimeException failure) {
            throw AttemptStartServiceImpl.translate(failure);
        }
    }

    private static Scope scope(Context context) {
        return new Scope(context.subject().userId(), RetakeEligibility.ContextKind.ASSIGNMENT,
                context.assignment().assignmentId(), RetakeEligibility.VERSION);
    }

    private interface Operation<T> {
        T perform(Context context, Scope scope);
    }

    private record Snapshot(FormalExamPolicy exam, State state, Instant now, Instant close, RetakeEligibility.Facts facts,
                            RetakeEligibility.Assessment assessment, boolean active, boolean waitingForAutomaticGrade,
                            boolean unresolvedResult, boolean passFailRestricted, List<GradedAttempt> grades,
                            ResultSelection.Reference selected, Closure closure) {
        boolean finalizationRequiresPassFailDisclosure() {
            return passFailRestricted && assessment.remainingAttempts() == 0;
        }
    }
}
