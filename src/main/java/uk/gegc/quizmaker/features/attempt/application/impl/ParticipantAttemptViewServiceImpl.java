package uk.gegc.quizmaker.features.attempt.application.impl;

import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.api.dto.*;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands;
import uk.gegc.quizmaker.features.attempt.domain.model.compatibility.LegacyCompatibility;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.DeliveryMode;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptSubmissionRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptViewRouteRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptViewRouteRepository.Route;
import uk.gegc.quizmaker.features.result.api.dto.ParticipantResultView;

import static uk.gegc.quizmaker.features.attempt.application.ParticipantViewDisclosureReader.ContentVisibility.*;
import static uk.gegc.quizmaker.features.attempt.application.impl.LegacyAttemptStatusMetrics.Outcome.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.Reason.*;

@Service
@ConditionalOnProperty(name = "quizmaker.attempts.participant-view-enabled", havingValue = "true")
public class ParticipantAttemptViewServiceImpl implements ParticipantAttemptViewService {
    private enum Purpose { DETAILS, REVIEW_WITHOUT_CONTEXT, REVIEW_WITH_CONTEXT }

    private final AuthenticatedSubjectResolver identity;
    private final AttemptViewRouteRepository routes;
    private final AttemptReadFactsService facts;
    private final ParticipantViewDisclosureReader disclosure;
    private final ParticipantViewMediaReader media;
    private final TransactionTemplate transaction;
    private final MeterRegistry metrics;
    private final java.time.Clock clock;
    private final boolean responsesEnabled;
    private final boolean batchResponsesEnabled;
    private final boolean submissionEnabled;
    private final boolean accommodationApi;
    private final PracticeLanguageProjection languages;
    private final SectionParticipantView sectionView;
    private final AttemptSubmissionRepository submissions;

    private final PracticeFeedback practice;

    public ParticipantAttemptViewServiceImpl(AuthenticatedSubjectResolver identity, AttemptViewRouteRepository routes,
            AttemptReadFactsService facts, ParticipantViewDisclosureReader disclosure,
            ParticipantViewMediaReader media, PlatformTransactionManager manager, MeterRegistry metrics, java.time.Clock clock,
            @Value("${quizmaker.attempts.response-acceptance-enabled:false}") boolean responsesEnabled,
            @Value("${quizmaker.attempts.submission-enabled:false}") boolean submissionEnabled,
            PracticeLanguageProjection languages, @Nullable SectionParticipantView sectionView,
            AttemptSubmissionRepository submissions) {
        this(identity, routes, facts, disclosure, media, manager, metrics, clock, responsesEnabled, false,
                submissionEnabled, languages, sectionView, submissions, null, "false");
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ParticipantAttemptViewServiceImpl(AuthenticatedSubjectResolver identity, AttemptViewRouteRepository routes,
            AttemptReadFactsService facts, ParticipantViewDisclosureReader disclosure,
            ParticipantViewMediaReader media, PlatformTransactionManager manager, MeterRegistry metrics, java.time.Clock clock,
            @Value("${quizmaker.attempts.response-acceptance-enabled:false}") boolean responsesEnabled,
            @Value("${quizmaker.attempts.response-batch-enabled:false}") boolean batchResponsesEnabled,
            @Value("${quizmaker.attempts.submission-enabled:false}") boolean submissionEnabled,
            PracticeLanguageProjection languages, @Nullable SectionParticipantView sectionView,
            AttemptSubmissionRepository submissions,
            @Nullable PracticeFeedback practice,
            @Value("${quizmaker.attempts.accommodation-api-enabled:false}") String accommodationApi) {
        this.accommodationApi = "true".equalsIgnoreCase(accommodationApi);
        this.practice = practice;
        this.identity = identity; this.routes = routes; this.facts = facts;
        this.disclosure = disclosure; this.media = media; this.metrics = metrics; this.clock = clock;
        this.responsesEnabled = responsesEnabled;
        this.batchResponsesEnabled = batchResponsesEnabled;
        this.submissionEnabled = submissionEnabled;
        this.languages = languages;
        this.sectionView = sectionView;
        this.submissions = submissions;
        transaction = AttemptTransactions.readCommitted(manager); transaction.setReadOnly(true);
    }

    @Override public ParticipantAttemptView read(UUID attemptId) {
        return read(attemptId, null);
    }

    @Override public ParticipantAttemptView read(UUID attemptId, UUID readbackItemId) {
        return read(attemptId, readbackItemId, Purpose.DETAILS);
    }

    private ParticipantAttemptView read(UUID attemptId, UUID readbackItemId, Purpose purpose) {
        AttemptTransactions.requireCompatible(transaction.getTransactionManager(), false);
        Timer.Sample timer = Timer.start(); String outcome = "unavailable";
        try {
            var result = purpose == Purpose.REVIEW_WITHOUT_CONTEXT
                    ? readInTransaction(attemptId, readbackItemId, purpose, media)
                    : ParticipantViewMediaReader.withCurrentImages(media,
                            current -> readInTransaction(attemptId, readbackItemId, purpose, current));
            if (purpose == Purpose.DETAILS)
                LegacyAttemptStatusMetrics.record(metrics, result.legacyStatus() == null ? UNMAPPABLE : MAPPED);
            if (result.timingDetails() != null && result.timingDetails().accommodation() != null) outcome = "accommodated_view";
            else if (result.section() == null) outcome = "view";
            else if (result.section().readOnly()) outcome = "section_readback";
            else outcome = result.items() == null ? "section_withheld" : "section_view";
            return result;
        } catch (RuntimeException failure) {
            var safe = AttemptReadFailures.translate(failure);
            outcome = safe.reason().name().toLowerCase(Locale.ROOT); throw safe;
        } finally {
            try { timer.stop(Timer.builder("quizmaker.attempt.view").tags("version", "1", "outcome", outcome).register(metrics)); }
            catch (RuntimeException ignored) { /* telemetry never changes disclosure */ }
        }
    }

    private ParticipantAttemptView readInTransaction(UUID attemptId, UUID readbackItemId, Purpose purpose,
                                                     ParticipantViewMediaReader current) {
        return transaction.execute(status -> {
            try {
                var view = readAuthorized(attemptId, readbackItemId, purpose, current);
                return purpose == Purpose.DETAILS ? withCompatibilityStatus(view) : view;
            } catch (RuntimeException failure) {
                throw AttemptReadFailures.translate(failure);
            }
        });
    }

    private ParticipantAttemptView withCompatibilityStatus(ParticipantAttemptView view) {
        // SUBMITTED includes expiry. The immutable submission row decides whether the old label applies.
        boolean voluntary = view.execution() == AttemptLifecycle.Execution.SUBMITTED && view.submittedAt() != null
                && submissions.hasVoluntarySubmission(view.attemptId(), view.formId(), view.quizRevisionId(),
                        view.stateVersion(), view.submittedAt());
        return LegacyCompatibility.projectStatus(view.execution(), voluntary).map(view::withLegacyStatus).orElse(view);
    }

    private ParticipantAttemptView readAuthorized(UUID attemptId, UUID readbackItemId, Purpose purpose,
                                                  ParticipantViewMediaReader currentMedia) {
        if (attemptId == null) throw new AttemptDeliveryException(NOT_FOUND);
        var subject = identity.resolveCurrent(attemptId);
        var route = routes.classify(attemptId, subject.userId());
        if (route == Route.LEGACY || route == Route.MIXED_AUTHORITY) {
            LegacyAttemptStatusMetrics.record(metrics, route == Route.LEGACY ? LEGACY : MIXED_AUTHORITY);
            throw new AttemptDeliveryException(NOT_FOUND);
        }
        if (route == Route.SECTIONED && purpose == Purpose.DETAILS) {
            if (sectionView == null) throw new AttemptDeliveryException(UNAVAILABLE);
            return sectionView.read(attemptId, readbackItemId);
        }
        if (route != Route.POLICY_DRIVEN || readbackItemId != null) {
            throw new AttemptDeliveryException(NOT_FOUND);
        }
        var saved = facts.read(attemptId, AttemptReadFactsService.Purpose.PARTICIPANT_VIEW);
        var granted = saved.access();
        var lifecycle = granted.lifecycle();
        var projected = ParticipantViewItems.project(saved);
        var disclosed = disclosure.project(saved);
        var visibility = disclosed.visibility();
        if (visibility == null) throw new AttemptDeliveryException(CORRUPT);
        List<ParticipantAttemptView.Item> items = null;
        ParticipantAttemptView.PracticeLanguage language = null;
        var result = disclosed.result();
        // An ineligible review does not need question media. Reject it after the read completes
        // so a caller-owned transaction stays usable.
        if (visibility == VISIBLE && (purpose == Purpose.DETAILS || reviewAvailable(result))) {
            var localized = languages.apply(saved, ParticipantViewItems.visible(saved, projected), result);
            if (purpose == Purpose.REVIEW_WITHOUT_CONTEXT) {
                ParticipantViewItems.readImages(attemptId, saved, projected, currentMedia, localized.form());
            } else {
                items = ParticipantViewItems.response(attemptId, saved, projected, currentMedia, localized.form(), localized.originalItems());
            }
            if (practice != null && purpose == Purpose.DETAILS) {
                boolean answerRouteEnabled = responsesEnabled
                        || (batchResponsesEnabled && saved.policy().delivery().mode() == DeliveryMode.ALL_AT_ONCE);
                items = practice.resume(saved, items, answerRouteEnabled, localized.texts());
            }
            language = localized.language();
            result = localized.result();
        }
        var context = new AttemptCommands.Context(AttemptCommands.Access.VERIFIED, saved.policy(), lifecycle.state(),
                granted.stateVersion(), null, null);
        var actions = new ArrayList<>(AttemptCommands.allowedActions(context).actions());
        if (!lifecycle.state().terminal() && saved.policy().navigation().rules() != null
                && saved.navigation().items().stream().anyMatch(saved.navigation()::readable))
            actions.add(AttemptCommands.Type.NAVIGATE_TO_ITEM);
        if (saved.oneAtATime()) actions = new ArrayList<>(CurrentItemDelivery.actions(saved));
        if (items != null && !items.isEmpty() && items.stream().allMatch(item ->
                item.practice() != null && !item.practice().canAnswer()))
            actions.remove(AttemptCommands.Type.SUBMIT_ANSWER);
        var original = accommodationApi && purpose == Purpose.DETAILS && saved.accommodatedDuration()
                ? ExamTimingView.captured(saved.policy().timing(), lifecycle.startedAt()) : null;
        var timingDetails = ParticipantAttemptTiming.from(saved.timing(), clock.instant(), original);
        boolean timingOpen = timingDetails == null
                || !timingDetails.expired() && !timingDetails.serverTime().isBefore(timingDetails.startedAt());
        if (!timingOpen) actions.removeIf(action -> action != AttemptCommands.Type.VIEW_ATTEMPT);
        ParticipantAttemptView.BranchProgress branch = null;
        if (saved.branchProgress() != null) {
            var progress = saved.branchProgress();
            var delivered = saved.form().items().stream().map(item -> item.id()).toList();
            boolean active = lifecycle.state().execution() == AttemptLifecycle.Execution.IN_PROGRESS;
            var current = active && !progress.terminalReady() ? delivered.get(delivered.size() - 1) : null;
            boolean canWrite = active && timingOpen && granted.canCreateAttempt();
            actions.clear();
            actions.add(AttemptCommands.Type.VIEW_ATTEMPT);
            boolean allAnswered = progress.acceptedItems().containsAll(delivered);
            if (canWrite && responsesEnabled && !allAnswered) actions.add(AttemptCommands.Type.SUBMIT_ANSWER);
            if (canWrite && submissionEnabled && progress.terminalReady() && (allAnswered || !saved.policy().submission().requireAllAnswers()))
                actions.add(AttemptCommands.Type.SUBMIT_ATTEMPT);
            branch = new ParticipantAttemptView.BranchProgress(progress.formVersion(), delivered, current,
                    progress.terminalReady(), canWrite && progress.canAdvance());
        }
        return new ParticipantAttemptView(ParticipantAttemptView.Representation.POLICY_DRIVEN, 1, attemptId,
                granted.quizId(), granted.quizRevisionId(), granted.formId(), granted.stateVersion(), saved.policy().schemaVersion(),
                lifecycle.state().execution(), lifecycle.state().answers(), lifecycle.startedAt(), lifecycle.submittedAt(),
                saved.timing() == null ? ParticipantAttemptView.Timing.UNTIMED : ParticipantAttemptView.Timing.TIMED,
                visibility, items, actions, result, NavigationPosition.from(saved.navigation().cursor()), timingDetails, branch, language);
    }

    @Override public ParticipantAttemptView review(UUID attemptId, boolean includeUserAnswers,
            boolean includeCorrectAnswers, boolean includeQuestionContext) {
        var view = read(attemptId, null, includeQuestionContext ? Purpose.REVIEW_WITH_CONTEXT : Purpose.REVIEW_WITHOUT_CONTEXT);
        var result = view.result();
        if (!reviewAvailable(result)) throw new AttemptDeliveryException(INACTIVE);
        var filtered = new ParticipantResultView(result.releaseVersion(), result.releasedAt(),
                result.totalScore(), result.passed(), result.reviewAvailable(), result.items() == null ? null : result.items().stream().map(item ->
                new ParticipantResultView.Item(item.formItemId(), item.score(), item.correctness(),
                        includeUserAnswers ? item.responseState() : null, includeUserAnswers ? item.submittedAnswer() : null,
                        includeCorrectAnswers ? item.correctAnswer() : null, includeCorrectAnswers ? item.explanation() : null)).toList());
        return new ParticipantAttemptView(view.representation(), view.schemaVersion(), view.attemptId(), view.quizId(), view.quizRevisionId(),
                view.formId(), view.stateVersion(), view.policyVersion(), view.execution(), view.answerCollection(), view.startedAt(),
                view.submittedAt(), view.timing(), view.contentVisibility(), view.items(),
                view.allowedActions(), filtered, view.navigation(), view.timingDetails(), view.branchProgress(), view.language());
    }

    private static boolean reviewAvailable(ParticipantResultView result) {
        return result != null && Boolean.TRUE.equals(result.reviewAvailable());
    }
}
