package uk.gegc.quizmaker.features.attempt.application.impl;

import java.util.*;
import org.springframework.transaction.PlatformTransactionManager;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedFormException;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.AuthoredQuestionOrder;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.OptionOrderException;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.QuestionOrderingException;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException;
import uk.gegc.quizmaker.features.attempt.domain.repository.*;
import uk.gegc.quizmaker.features.attempt.domain.repository.SubmittedAttemptRepository.PublicPracticeParticipant;
import uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;
import static uk.gegc.quizmaker.features.attempt.application.SubmittedAttemptSource.Failure.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class SubmittedAttemptSourceImpl implements SubmittedAttemptSource {
    private final SubmittedAttemptRepository repository;
    private final AttemptLifecycleService lifecycle;
    private final BranchingRepository branches;
    private final PlatformTransactionManager transactions;
    private final PolicySnapshotService snapshots;
    private final FixedFormRepository forms;
    private final FormOptionOrderRepository orders;
    private final QuizRevisionRepository revisions;
    private final QuestionRevisionContractService contracts;
    public SubmittedAttemptSourceImpl(SubmittedAttemptRepository repository, AttemptLifecycleService lifecycle,
            PolicySnapshotService snapshots, FixedFormRepository forms, FormOptionOrderRepository orders, QuizRevisionRepository revisions,
            QuestionRevisionContractService contracts, BranchingRepository branches, PlatformTransactionManager transactions) {
        this.branches = branches;
        this.transactions=transactions;
        this.repository=repository; this.lifecycle=lifecycle; this.snapshots=snapshots;
        this.forms=forms; this.orders=orders; this.revisions=revisions; this.contracts=contracts;
    }
    @Override public PublicPracticeParticipant reservePublicPractice(UUID submissionId) {
        AttemptTransactions.requireCompatible(transactions, true);
        check(submissionId != null, INVALID_INPUT);
        return repository.tryLockPublicPractice(submissionId).orElseThrow(() -> new Failure(BUSY));
    }

    @Override public Facts lock(UUID submissionId) {
        AttemptTransactions.requireCompatible(transactions, true);
        check(submissionId != null, INVALID_INPUT);
        var h=repository.lock(submissionId).orElseThrow(() -> new Failure(NOT_FOUND));
        var s=h.submission();
        check(h.submissionVersion()==1 && h.intentVersion()==1 && h.streamVersion()==1 && h.subjectVersion()==1
                && "AUTHENTICATED_USER".equals(h.subjectType()), UNSUPPORTED);
        check(s.formId().equals(h.boundFormId()) && s.policySnapshotId().equals(h.boundPolicyId()), CORRUPT);
        var state=lifecycle.lock(s.attemptId());
        check(state.state().terminal() && state.rowVersion()==s.stateVersion() && s.at().equals(state.submittedAt()), CORRUPT);
        var snapshot = h.sectioned() ? snapshots.readCurrentSection(h.revisionOwnerId(), s.policySnapshotId())
                : snapshots.readCurrent(h.revisionOwnerId(), s.policySnapshotId());
        var p=snapshot.resolution().policy();
        boolean supportedAnswers = switch (p.answerChange().mode()) {
            case LOCK_ON_ACCEPTANCE -> true;
            case EDIT_UNTIL_FINALIZATION -> p.content().formMode() == FormMode.PRECOMPUTED;
            case EDIT_UNTIL_SECTION_SUBMISSION -> h.sectioned() && p.content().formMode() == FormMode.PRECOMPUTED;
        };
        check(p.grading().mode()==GradingMode.BINARY && p.grading().units()==ScoreUnits.EXACT_POINTS_WITH_INTEGER_BASIS_POINTS
                && supportedAnswers, UNSUPPORTED);
        check(p.content().quizRevisionId().equals(s.quizRevisionId()), CORRUPT);
        contracts.declareScope(h.revisionOwnerId(),Set.of(s.quizRevisionId()));
        var form=forms.findByIds(h.revisionOwnerId(),List.of(s.formId()));
        var revision=revisions.findById(h.revisionOwnerId(),s.quizRevisionId()).orElseThrow(() -> new Failure(CORRUPT));
        check(form.size()==1 && form.get(0).quizRevisionId().equals(revision.id()) && !form.get(0).items().isEmpty(),CORRUPT);
        var fixed=form.get(0);
        if (h.sectioned()) {
            // The structured materializer validates exclusions and pins the selected membership.
            // The section writer validates that exact layout before creating the terminal journal.
            check(p.content().sections() == SectionMode.EXPLICIT && p.content().formMode() == FormMode.PRECOMPUTED, CORRUPT);
            if (p.questionSelection().mode() == SelectionMode.STRATIFIED)
                verifySelectedForm(h.revisionOwnerId(), p, fixed, revision, true);
        } else if (p.content().formMode() == FormMode.PROGRESSIVE) {
            var path = branches.head(s.attemptId(), s.formId(), s.quizRevisionId(), s.policySnapshotId());
            check(revision.scenarioGraph() != null && path.formVersion() == fixed.items().size()
                    && (path.terminalReady() || s.cause() == AttemptSubmissionRepository.Cause.EXPIRY), CORRUPT);
        } else if (p.questionSelection().mode() == SelectionMode.ALL) {
            check(fixed.items().stream().map(i->i.sourceItemId()).collect(Collectors.toSet())
                    .equals(revision.items().stream().map(i->i.id()).collect(Collectors.toSet())),CORRUPT);
        } else {
            verifySelectedForm(h.revisionOwnerId(), p, fixed, revision, false);
        }
        var resolved=contracts.resolve(h.revisionOwnerId(),revision.id());
        var responses=repository.responses(s.attemptId());
        check(s.acceptedCount()==responses.size() && (long)s.acceptedCount()+s.unansweredCount()==fixed.items().size()
                && (h.sectioned() || s.cause()==AttemptSubmissionRepository.Cause.EXPIRY
                || !p.submission().requireAllAnswers() || s.unansweredCount()==0),CORRUPT);
        var questions=revision.items().stream().collect(Collectors.toMap(i->i.id(),i->i.question()));
        var items=fixed.items().stream().collect(Collectors.toMap(i->i.id(),i->questions.get(i.sourceItemId())));
        var seen=new HashSet<UUID>();
        // acceptedAt is persistence time: an on-time command may wait for a root lock and
        // persist after the deadline. Expiry preserves authoritative accepted rows, bounded
        // by actual terminal processing time, while submission.at remains the effective deadline.
        for(var a:responses) {
            var q=items.get(a.formItemId());
            check(seen.add(a.formItemId()) && q!=null && a.formId().equals(fixed.id()) && a.questionRevisionId().equals(q.id())
                    && resolved.containsKey(q.id()) && a.contract().equals(resolved.get(q.id()).response().version())
                    && !a.acceptedAt().isAfter(s.cause()==AttemptSubmissionRepository.Cause.EXPIRY ? state.updatedAt() : s.at()),CORRUPT);
        }
        return new Facts(s,snapshot,fixed,revision,resolved,responses);
    }

    private void verifySelectedForm(UUID owner, ResolvedAttemptPolicy policy, FixedForm form, QuizRevision revision,
                                    boolean sectioned) {
        try {
            var selection = forms.readSelection(form).orElseThrow(() -> new Failure(CORRUPT));
            var configuration = policy.questionSelection().configuration();
            int candidateCount = revision.items().size();
            check(selection.configuration().equals(configuration)
                    && selection.matchesRevision(revision)
                    && form.items().size() == configuration.selectionSize(candidateCount)
                    && (selection.random() == null || selection.random().candidateCount() == candidateCount), CORRUPT);
            if (!sectioned) {
                var selected = form.items().stream().map(FixedForm.Item::sourceItemId).toList();
                var authored = AuthoredQuestionOrder.order(AuthoredQuestionOrder.Input.fromRevision(policy, revision, selected));
                check(authored.itemIds().equals(selected), CORRUPT);
            }

            // The existing fingerprint binds exact items and positions. Random evidence alone
            // proves the strategy and size; it cannot identify a same-size substituted set.
            var savedOrders = orders.findByIds(owner, List.of(form.id()));
            check(savedOrders.size() == 1, CORRUPT);
            var order = savedOrders.get(0);
            var sources = form.items().stream().collect(Collectors.toMap(FixedForm.Item::id, FixedForm.Item::sourceItemId));
            check(order.policy().equals(policy.answerOrdering()) && order.items().size() == sources.size()
                    && order.items().stream().allMatch(item -> item.sourceItemId().equals(sources.get(item.formItemId()))), CORRUPT);
        } catch (FixedFormException failure) {
            throw new Failure(failure.reason() == FixedFormException.Reason.PERSISTENCE_UNAVAILABLE ? UNAVAILABLE : CORRUPT);
        } catch (OptionOrderException failure) {
            throw new Failure(failure.reason() == OptionOrderException.Reason.PERSISTENCE_UNAVAILABLE ? UNAVAILABLE : CORRUPT);
        } catch (QuestionSelectionException | QuestionOrderingException invalid) {
            throw new Failure(CORRUPT);
        }
    }

    private static void check(boolean value, Failure.Reason reason) { if(!value) throw new Failure(reason); }

    @Override public List<AcceptedResponseRepository.Value> responses(UUID attemptId) {
        check(attemptId != null, INVALID_INPUT);
        try { return List.copyOf(repository.responses(attemptId)); }
        catch (RuntimeException failure) {
            var conflict = uk.gegc.quizmaker.shared.exception.DatabaseConflictException.from(failure);
            if (conflict.isPresent()) throw conflict.get();
            if (failure instanceof Failure known) throw new Failure(known.reason());
            throw new Failure(UNAVAILABLE);
        }
    }
}
