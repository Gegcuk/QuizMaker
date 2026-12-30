package uk.gegc.quizmaker.features.attempt.application.impl;

import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedFormException;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionCommandException;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Phase;
import uk.gegc.quizmaker.features.attempt.domain.model.submission.AttemptSubmissionException;
import uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming;
import uk.gegc.quizmaker.features.attempt.domain.repository.*;
import static uk.gegc.quizmaker.features.attempt.application.AttemptExpiryService.Failure.Reason.*;

@Service
public class AttemptExpiryServiceImpl implements AttemptExpiryService {
    private static final Logger log=LoggerFactory.getLogger(AttemptExpiryServiceImpl.class);
    private final AttemptExpiryRepository repository;
    private final AttemptAccessRepository bindings;
    private final AttemptLifecycleService lifecycle;
    private final AttemptExpiryFactsService facts;
    private final SubmissionResponseFinalizer finalizer;
    private final AttemptTerminalSubmission terminal;
    private final SectionProgressService sections;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate write,read;
    public AttemptExpiryServiceImpl(AttemptExpiryRepository repository, AttemptAccessRepository bindings, AttemptLifecycleService lifecycle,
            AttemptExpiryFactsService facts, SubmissionResponseFinalizer finalizer, AttemptTerminalSubmission terminal,
            SectionProgressService sections,
            Clock clock, MeterRegistry metrics, PlatformTransactionManager manager) {
        this.repository=repository; this.bindings=bindings; this.lifecycle=lifecycle; this.facts=facts;
        this.finalizer=finalizer; this.terminal=terminal; this.sections=sections; this.clock=clock; this.metrics=metrics;
        write=AttemptTransactions.readCommitted(manager); write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        read=AttemptTransactions.readCommitted(manager); read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW); read.setReadOnly(true);
    }
    @Override public Result expire(UUID attemptId) {
        if(attemptId==null) throw new Failure(INVALID);
        long start=System.nanoTime(); String outcome="unavailable";
        try {
            Result result=execute(write,()->expireLocked(attemptId));
            outcome=result.outcome().name().toLowerCase(Locale.ROOT);
            return result;
        } catch(Failure failure) {
            outcome=failure.reason().name().toLowerCase(Locale.ROOT);
            throw failure;
        } finally {
            try {
                metrics.timer("attempt.expiry.command","version","1","outcome",outcome)
                        .record(Duration.ofNanos(System.nanoTime()-start));
            } catch(RuntimeException ignored) { /* telemetry is not transaction authority */ }
        }
    }
    private Result expireLocked(UUID attempt) {
        var user=repository.lockSubject(attempt).orElseThrow(()->new Failure(CORRUPT));
        if(!repository.claim(attempt)) return new Result(Outcome.BUSY,null);
        var state=lifecycle.lock(attempt);
        var previous=repository.receipt(attempt);
        if (previous.isEmpty() && state.state().execution() == AttemptLifecycle.Execution.SUBMITTED)
            previous = repository.sectionReceipt(attempt);
        if(previous.isPresent()) {
            var receipt=previous.get();
            check(receipt.version()==1 && state.state().terminal() && receipt.acknowledgement().stateVersion()==state.rowVersion()
                    && receipt.deadline().equals(state.submittedAt()),CORRUPT);
            repository.removeWork(attempt);
            repository.removeSectionWork(attempt);
            return new Result(Outcome.REPLAYED,receipt.acknowledgement());
        }
        if(state.state().terminal()) {
            check(state.state().execution() == AttemptLifecycle.Execution.CANCELLED
                    || repository.voluntaryTerminal(attempt,state.rowVersion(),state.submittedAt()),CORRUPT);
            repository.removeWork(attempt);
            repository.removeSectionWork(attempt);
            return new Result(Outcome.ALREADY_TERMINAL,null);
        }
        var flatOrBranch = bindings.lockEvidence(attempt, user).or(() -> bindings.lockBranchEvidence(attempt, user));
        var bound = flatOrBranch.or(() -> bindings.lockSectionEvidence(attempt, user)).orElseThrow(() -> new Failure(CORRUPT));
        check(bound.lifecycle().equals(state),CORRUPT);
        var captured=new AttemptAccessService.Access(attempt,AttemptAccessService.Operation.ANSWER,bound.quizId(),bound.revisionId(),
                bound.formId(),bound.policySnapshotId(),state.rowVersion(),bound.contentOwnerId(),state,false);
        if (flatOrBranch.isEmpty()) {
            if (bound.stratified()) bindings.verifyStratifiedForm(attempt, bound);
            var observedAt = CommandReceipt.time(clock.instant());
            var result = sections.expireDue(captured, observedAt);
            if (result.isEmpty()) return new Result(Outcome.NOT_DUE, null);
            var transition = result.get();
            if (transition.phase() != Phase.TERMINAL_REQUIRED) return new Result(Outcome.SECTION_CLOSED, null);
            var acknowledgement = sections.finishExpired(captured, transition.terminalRequestId(), observedAt);
            if (acknowledgement.isEmpty()) return new Result(Outcome.NOT_DUE, null);
            repository.removeSectionWork(attempt);
            return new Result(Outcome.EXPIRED, acknowledgement.get());
        }
        var saved=facts.read(captured);
        check(saved!=null && saved.timing()!=null,UNSUPPORTED);
        Instant now=CommandReceipt.time(clock.instant());
        if(saved.timing().decide(now)!=AttemptTiming.Decision.EXPIRED) return new Result(Outcome.NOT_DUE,null);
        var completion=finalizer.prepare(saved,false);
        var command=UUID.randomUUID();
        var ack=terminal.expire(saved,state.rowVersion(),command,completion,saved.timing().effectiveDeadline());
        check(ack!=null && ack.attemptId().equals(attempt),CORRUPT);
        repository.record(attempt,saved.timing().effectiveDeadline(),now,command,ack);
        repository.removeWork(attempt);
        try { metrics.timer("attempt.expiry.lag","version","1").record(Duration.between(saved.timing().effectiveDeadline(),now)); }
        catch(RuntimeException ignored) { /* optional signal */ }
        return new Result(Outcome.EXPIRED,ack);
    }
    @Override public Batch runBatch(int limit, Cursor after) {
        check(limit>0 && limit<=100,INVALID);
        var observedAt = clock.instant();
        var page = execute(read, () -> repository.due(observedAt, limit, after));
        try {
            metrics.summary("attempt.expiry.page.candidates", "version", "1").record(page.size());
            if (after == null && !page.isEmpty()) {
                metrics.timer("attempt.expiry.oldest.due", "version", "1")
                        .record(Duration.between(page.get(0).deadline(), observedAt));
            }
        } catch (RuntimeException ignored) { /* Telemetry cannot prevent due work. */ }
        int expired=0,failed=0;
        for(var candidate:page) {
            try {
                var outcome = expire(candidate.attemptId()).outcome();
                if (outcome == Outcome.EXPIRED || outcome == Outcome.SECTION_CLOSED) expired++;
            }
            catch(Failure failure) {
                failed++;
                log.warn("Attempt expiry deferred: version=1 outcome={}",failure.reason().name().toLowerCase(Locale.ROOT));
            }
        }
        // A failing early row cannot starve later pages. The next sweep revisits unresolved work.
        return new Batch(page.size(),expired,failed,page.size()==limit ? page.get(page.size()-1) : null);
    }
    private static <T> T execute(TransactionTemplate tx,Supplier<T> work) {
        try {
            return tx.execute(status->{
                try { return work.get(); }
                catch(RuntimeException failure) { throw safe(failure); }
            });
        } catch(RuntimeException failure) { throw safe(failure); }
    }
    private static Failure safe(RuntimeException failure) {
        if (failure instanceof Failure known) return new Failure(known.reason());
        if (failure instanceof FixedFormException form && form.reason() == FixedFormException.Reason.INVALID_STORED_FORM)
            return new Failure(CORRUPT);
        if (failure instanceof AttemptSubmissionException submission) return new Failure(switch (submission.reason()) {
            case UNSUPPORTED -> UNSUPPORTED;
            case IN_PROGRESS, RETRYABLE, UNAVAILABLE, UNKNOWN_OUTCOME -> UNAVAILABLE;
            default -> CORRUPT;
        });
        if (failure instanceof SectionCommandException section) return new Failure(switch (section.reason()) {
            case NOT_FOUND, CORRUPT, CONFLICT, STALE -> CORRUPT;
            case UNSUPPORTED -> UNSUPPORTED;
            default -> UNAVAILABLE;
        });
        return new Failure(UNAVAILABLE);
    }
    private static void check(boolean ok, Failure.Reason reason) { if(!ok) throw new Failure(reason); }
}
