package uk.gegc.quizmaker.features.result.application.impl;

import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.result.api.dto.ParticipantResultView;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolution;
import uk.gegc.quizmaker.features.result.application.*;
import uk.gegc.quizmaker.features.result.domain.model.*;
import uk.gegc.quizmaker.features.result.domain.model.disclosure.ResultDisclosure.*;
import uk.gegc.quizmaker.features.result.domain.repository.*;
import static uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException.*;
import static uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException.Reason.*;

@Service
public class ParticipantResultServiceImpl implements ParticipantResultService {
    private final AttemptAccessService access;
    private final AuthenticatedSubjectResolver subjects;
    private final SubmittedAttemptSource responses;
    private final AutomaticResultRepository results;
    private final ResultReleaseRepository releases;
    private final ResultDisclosureService disclosure;
    private final TransactionTemplate transaction;

    public ParticipantResultServiceImpl(AttemptAccessService access, AuthenticatedSubjectResolver subjects,
            SubmittedAttemptSource responses, AutomaticResultRepository results, ResultReleaseRepository releases,
            ResultDisclosureService disclosure, PlatformTransactionManager manager) {
        this.access = access; this.subjects = subjects; this.responses = responses;
        this.results = results; this.releases = releases; this.disclosure = disclosure;
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
    }
    @Override public Optional<ParticipantResultView> read(AttemptReadFactsService.Facts facts) {
        return transaction.execute(status -> {
            try { return project(facts); }
            catch (RuntimeException failure) { throw safeRead(failure); }
        });
    }
    private Optional<ParticipantResultView> project(AttemptReadFactsService.Facts facts) {
        require(facts != null, INVALID_INPUT);
        if (facts.access().lifecycle().state().execution() != AttemptLifecycle.Execution.SUBMITTED) return Optional.empty();
        var attemptId = facts.access().attemptId();
        var granted = facts.branchProgress() == null
                ? access.requireAccess(attemptId, AttemptAccessService.Operation.RESULT)
                : access.requireBranchAccess(attemptId, AttemptAccessService.Operation.RESULT);
        require(granted.operation() == AttemptAccessService.Operation.RESULT
                && granted.attemptId().equals(facts.access().attemptId()) && granted.formId().equals(facts.form().id())
                && granted.quizId().equals(facts.access().quizId()) && granted.contentOwnerId().equals(facts.access().contentOwnerId())
                && granted.quizRevisionId().equals(facts.revision().id())
                && granted.policySnapshotId().equals(facts.access().policySnapshotId())
                && granted.lifecycle().equals(facts.access().lifecycle()), CORRUPT);
        var binding = binding(granted, facts.policyHash());
        return released(granted, binding, facts.policy(), ScoredResultItems.from(facts.form(), facts.revision()).size(),
                EnumSet.allOf(Category.class)).map(visible -> {
            var decisions = visible.decisions();
            boolean itemCategories = List.of(Category.QUESTION_SCORE, Category.CORRECTNESS, Category.CORRECT_ANSWER,
                    Category.EXPLANATION, Category.SUBMITTED_ANSWERS).stream().anyMatch(decisions::allows);
            var items = itemCategories ? PracticeReviewProjector.items(facts, visible.result(),
                    responses.responses(attemptId), decisions) : null;
            return response(visible, decisions.allows(Category.REVIEW) ? true : null, items);
        });
    }

    @Override public Optional<ParticipantResultView> readSection(AttemptAccessService.Access view, PolicyResolution snapshot, int itemCount) {
        return transaction.execute(status -> {
            try {
                if (view.lifecycle().state().execution() != AttemptLifecycle.Execution.SUBMITTED) return Optional.empty();
                var granted = access.requireSectionAccess(view.attemptId(), AttemptAccessService.Operation.RESULT);
                require(granted.operation() == AttemptAccessService.Operation.RESULT
                        && granted.attemptId().equals(view.attemptId()) && granted.formId().equals(view.formId())
                        && granted.quizId().equals(view.quizId()) && granted.contentOwnerId().equals(view.contentOwnerId())
                        && granted.quizRevisionId().equals(view.quizRevisionId())
                        && granted.policySnapshotId().equals(view.policySnapshotId())
                        && granted.lifecycle().equals(view.lifecycle())
                        && snapshot.policy().content().sections() == ResolvedAttemptPolicy.SectionMode.EXPLICIT
                        && snapshot.policy().content().quizRevisionId().equals(granted.quizRevisionId()), CORRUPT);
                return released(granted, binding(granted, snapshot.hash()), snapshot.policy(), itemCount, EnumSet.of(Category.TOTAL_SCORE))
                        .filter(visible -> visible.decisions().allows(Category.TOTAL_SCORE))
                        .map(visible -> response(visible, null, null));
            } catch (RuntimeException failure) {
                throw safeRead(failure);
            }
        });
    }

    private Optional<Released> released(AttemptAccessService.Access granted, Binding binding, ResolvedAttemptPolicy policy,
                                        int itemCount, Set<Category> requested) {
        var subject = subjects.resolveCurrent(granted.attemptId());
        var submission = releases.submission(granted.attemptId());
        if (submission.isEmpty()) return Optional.empty();
        var found = results.find(submission.get());
        if (found.isEmpty()) return Optional.empty();
        var result = found.get();
        require(binding.equals(Binding.of(result)) && result.items().size() == itemCount, CORRUPT);
        var scheduled = releases.scheduledRule(result.id());
        var released = releases.find(result.id());
        if (released.isEmpty()) return Optional.empty();
        var release = released.get();
        require(!release.releasedAt().isBefore(result.createdAt()), CORRUPT);
        if (scheduled.isPresent()) require(!release.releasedAt().isBefore(scheduled.get().schedule().instant()), CORRUPT);
        var formal = scheduled;
        if (release.manual()) {
            require(scheduled.isEmpty(), CORRUPT);
            formal = Optional.of(releases.manualRule(result.id()).orElseThrow(() -> new ResultReleaseException(CORRUPT)));
        }
        // An older practice release row cannot authorize disclosure for an assignment.
        if (formal.isEmpty() && releases.assignmentBound(result.attemptId())) return Optional.empty();
        var decisions = disclosure.evaluate(new Context(1,
                new Audience(Access.VERIFIED, granted.attemptId(), subject.userId(), subject.userId()),
                formal.map(rule -> new Policy(1,binding,rule.family(),rule.categories()))
                        .orElseGet(() -> Policy.practice(binding, policy)), new AttemptFacts(binding, granted.lifecycle().state()),
                ResultFacts.finalized(result), new ReleaseFacts(release.version(), binding, result.id(), ReleaseState.RELEASED),
                formal.isPresent() ? ReviewAccess.WITHHELD : ReviewAccess.AVAILABLE, requested));
        return Optional.of(new Released(result, release, decisions));
    }

    private static Binding binding(AttemptAccessService.Access access, String policyHash) {
        return new Binding(access.attemptId(), access.formId(), access.policySnapshotId(), access.quizRevisionId(), policyHash);
    }

    private static ParticipantResultView response(Released visible, Boolean review, List<ParticipantResultView.Item> items) {
        var score = visible.result().score();
        return new ParticipantResultView(visible.release().version(), visible.release().releasedAt(),
                visible.decisions().allows(Category.TOTAL_SCORE)
                        ? new ParticipantResultView.Score(score.earned(), score.possible(), score.basisPoints()) : null,
                visible.decisions().allows(Category.PASS_FAIL) ? score.passed() : null, review, items);
    }

    private record Released(AutomaticResult result, ResultRelease release,
                            Decisions decisions) {}

    private static RuntimeException safeRead(RuntimeException failure) {
        if (failure instanceof uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException access)
            return new uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException(access.reason());
        if (failure instanceof uk.gegc.quizmaker.features.attempt.domain.model.subject.SubjectResolutionException subject)
            return new uk.gegc.quizmaker.features.attempt.domain.model.subject.SubjectResolutionException(subject.reason());
        var safe = ResultReleaseFailures.safe(failure);
        // The language command needs the bounded conflict reason. Read adapters choose their own response.
        if (safe.reason() == RETRYABLE) return safe;
        return new AttemptDeliveryException(switch (safe.reason()) {
            case INVALID_INPUT, CORRUPT -> AttemptDeliveryException.Reason.CORRUPT;
            case UNSUPPORTED -> AttemptDeliveryException.Reason.UNSUPPORTED;
            case BUSY -> AttemptDeliveryException.Reason.BUSY;
            case NOT_FOUND -> AttemptDeliveryException.Reason.NOT_FOUND;
            default -> AttemptDeliveryException.Reason.UNAVAILABLE;
        });
    }
}
