package uk.gegc.quizmaker.features.assignment.application.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import uk.gegc.quizmaker.features.assignment.application.*;
import uk.gegc.quizmaker.features.assignment.application.AssignmentManagementAuthority.Action;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import uk.gegc.quizmaker.features.quiz.application.CompletionActivityPublicationService;
import uk.gegc.quizmaker.features.result.application.ReleaseConfigurationReader;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import uk.gegc.quizmaker.shared.security.MembershipResolver;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.*;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.*;

@Service
@PreAuthorize("isAuthenticated()")
public class AssignmentPublicationServiceImpl implements AssignmentPublicationService {
    private final AssignmentPublicationRepository repository;
    private final AuthenticatedUserLookup users;
    private final List<AssignmentSourceVerifier> sources;
    private final List<AssignmentManagementAuthority> authorities;
    private final List<AssignmentAdministrationService> administration;
    private final MembershipResolver memberships;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final ObjectMapper mapper;
    private final TransactionTemplate transaction;
    private final FormalAssignmentPublication formal;
    private final ObjectProvider<CompletionActivityPublicationService> activities;
    private final List<FormalAssignmentQuestionBinding> formalBindings;

    public AssignmentPublicationServiceImpl(AssignmentPublicationRepository repository, AuthenticatedUserLookup users,
            List<AssignmentSourceVerifier> sources, List<AssignmentManagementAuthority> authorities,
            List<AssignmentAdministrationService> administration, MembershipResolver memberships, Clock clock, MeterRegistry metrics,
            ObjectMapper mapper, PlatformTransactionManager manager, ReleaseConfigurationReader releases,
            ObjectProvider<CompletionActivityPublicationService> activities, List<FormalAssignmentQuestionBinding> formalBindings) {
        this.repository=repository; this.users=users; this.sources=List.copyOf(sources); this.memberships=memberships;
        this.authorities=List.copyOf(authorities);
        this.administration=List.copyOf(administration);
        this.clock=clock; this.metrics=metrics; this.mapper=mapper;
        this.transaction=new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.formal = new FormalAssignmentPublication(repository, releases);
        this.activities = activities;
        this.formalBindings = List.copyOf(formalBindings);
    }
    @Override public Result create(Save command) { return save(command,Operation.CREATE); }
    @Override public Result save(Save command) { return save(command,Operation.SAVE); }
    private Result save(Save c,Operation operation) {
        return run(operation.name().toLowerCase(Locale.ROOT), PERSISTENCE_UNAVAILABLE, ()-> {
            require(c!=null && c.assignmentId()!=null && c.commandId()!=null && c.scope()!=null && c.definition()!=null
                    && (operation==Operation.CREATE?c.expectedVersion()==0:c.expectedVersion()>0),INVALID_INPUT);
            var actor=AssignmentActors.lockActor(users);
            var hash=hash(operation,c);
            var now=now();
            var action=operation==Operation.CREATE ? Action.CREATE_DRAFT : Action.SAVE_DRAFT;
            Head head;
            if(operation==Operation.CREATE) {
                var existing=repository.head(c.assignmentId(),true);
                if(existing.isPresent()) head=owned(existing.get(),actor);
                else {
                    requireMembership(actor,c.scope());
                    requireAuthority(actor,action,c.assignmentId(),c.scope());
                    repository.create(c.assignmentId(),actor,c.scope(),now);
                    head=owned(c.assignmentId(),actor,true);
                }
            } else head=managed(c.assignmentId(),actor,action,true);
            // Recheck the persisted scope, including a concurrent create winner and every replay.
            if (operation == Operation.CREATE) requireAuthority(actor,action,head.assignmentId(),head.scope());
            var replay=replay(head,actor,c.commandId(),operation,hash);
            if(replay.isPresent()) return replay.get();
            require(head.version()==c.expectedVersion(),STALE);
            require(head.scope().equals(c.scope()),INVALID_REFERENCE);
            var designations=verify(actor,c.scope(),c.definition());
            int number=head.draftId()==null?1:Math.addExact(snapshot(head,head.draftId(),Status.DRAFT).snapshot().version(),1);
            var captured=new Captured(new Snapshot(UUID.randomUUID(),head.assignmentId(),number,1,Status.DRAFT,
                    head.ownerId(),head.scope(),c.definition(),now),designations);
            repository.insert(captured);
            var next=new Head(head.assignmentId(),head.ownerId(),head.scope(),Math.addExact(head.version(),1),captured.snapshot().id(),
                    head.publicationId(),head.publishedDraftId());
            repository.point(head,next);
            repository.record(head.assignmentId(),actor,c.commandId(),new Receipt(operation,hash,next.version(),captured.snapshot().id()),now);
            return new Result(next.version(),captured,false);
        });
    }
    @Override public Result publish(Publish c) {
        return run("publish", PERSISTENCE_UNAVAILABLE, ()-> {
            require(c!=null && c.assignmentId()!=null && c.commandId()!=null && c.expectedVersion()>0,INVALID_INPUT);
            var actor=AssignmentActors.lockActor(users);
            var head=managed(c.assignmentId(),actor,Action.PUBLISH,true);
            var hash=hash(Operation.PUBLISH,c);
            var replay=replay(head,actor,c.commandId(),Operation.PUBLISH,hash);
            if(replay.isPresent()) return replay.get();
            require(head.version()==c.expectedVersion(),STALE);
            require(head.draftId()!=null,CORRUPT);
            var draft=snapshot(head,head.draftId(),Status.DRAFT);
            // Revalidate current source rights and immutable audience provenance before a new publication.
            var labels=verify(actor,head.scope(),draft.snapshot().definition());
            require(labels.equals(draft.designations()),INVALID_REFERENCE);
            var now=now();
            Captured published;
            Head next;
            if(head.draftId().equals(head.publishedDraftId())) {
                published=snapshot(head,head.publicationId(),Status.PUBLISHED); next=head;
                var exam = published.snapshot().definition().policy().formalExam();
                if (exam != null) FormalAssignmentPublication.requireReleaseScope(head.scope(), exam.release().rule());
            } else {
                var previous = head.publicationId() == null ? null : snapshot(head, head.publicationId(), Status.PUBLISHED).snapshot();
                var definition = draft.snapshot().definition();
                require(previous == null || previous.definition().capacity().equals(definition.capacity()), CAPACITY_FIXED);
                if (previous != null && (previous.definition().policy().scenario() != null || definition.policy().scenario() != null)) {
                    var oldPolicy = previous.definition().policy();
                    var newPolicy = definition.policy();
                    boolean sameTerms = oldPolicy.scenario() != null && newPolicy.scenario() != null
                            && java.util.Objects.equals(oldPolicy.scenario().attemptLimit(), newPolicy.scenario().attemptLimit());
                    if (!sameTerms && repository.attemptPolicyFixed(head.assignmentId())) {
                        throw new AssignmentPublicationException(FormalFinding.ATTEMPT_POLICY_FIXED);
                    }
                }
                formal.verifyAttemptTerms(head.assignmentId(),
                        previous == null ? null : previous.definition().policy().formalExam(), definition.policy().formalExam());
                var priorExam = previous == null ? null : previous.definition().policy().formalExam();
                if (priorExam != null && priorExam.certificate() != null && repository.attemptPolicyFixed(head.assignmentId())) {
                    throw new AssignmentPublicationException(FormalFinding.ATTEMPT_POLICY_FIXED);
                }
                int number = previous == null ? 1 : Math.addExact(previous.version(), 1);
                published=new Captured(new Snapshot(UUID.randomUUID(),head.assignmentId(),number,1,Status.PUBLISHED,
                        head.ownerId(),head.scope(),formal.bind(definition, head.scope()),now),labels);
                repository.insert(published);
                next=new Head(head.assignmentId(),head.ownerId(),head.scope(),Math.addExact(head.version(),1),head.draftId(),
                        published.snapshot().id(),head.draftId());
                repository.point(head,next);
            }
            for (var binding : formalBindings) binding.bind(published.snapshot().definition());
            repository.record(head.assignmentId(),actor,c.commandId(),new Receipt(Operation.PUBLISH,hash,next.version(),published.snapshot().id()),now);
            return new Result(next.version(),published,false);
        });
    }
    @Override public Result draft(UUID assignmentId) {
        return run("draft", PERSISTENCE_UNAVAILABLE, ()-> { var actor=AssignmentActors.lockActor(users);
            var h=managed(assignmentId,actor,Action.READ_DRAFT,false);
            require(h.draftId()!=null,CORRUPT); return new Result(h.version(),snapshot(h,h.draftId(),Status.DRAFT),false); });
    }
    @Override public Optional<Result> current(UUID assignmentId) {
        return run("current",()-> { var actor=AssignmentActors.lockActor(users);
            var h=managed(assignmentId,actor,Action.READ_CURRENT,false);
            return h.publicationId()==null?Optional.empty():Optional.of(new Result(h.version(),snapshot(h,h.publicationId(),Status.PUBLISHED),false)); });
    }
    @Override public Result read(UUID assignmentId,UUID publicationId) {
        return run("read",()-> { var actor=AssignmentActors.lockActor(users);
            var h=managed(assignmentId,actor,Action.READ_PUBLICATION,false);
            require(publicationId!=null,INVALID_INPUT); return new Result(h.version(),snapshot(h,publicationId,Status.PUBLISHED),false); });
    }
    private Head owned(UUID id,UUID actor,boolean lock) {
        require(id!=null,INVALID_INPUT);
        return owned(repository.head(id,lock).orElseThrow(()->new AssignmentPublicationException(UNAVAILABLE)),actor);
    }
    private Head owned(Head h,UUID actor) {
        require(h.ownerId().equals(actor),UNAVAILABLE);
        requireMembership(actor,h.scope());
        return h;
    }
    private void requireMembership(UUID actor,Scope scope) {
        require(scope.kind()==ScopeKind.PERSONAL || memberships.isMemberOfOrganization(actor,scope.organizationId()),UNAVAILABLE);
    }
    private void requireAuthority(UUID actor,Action action,UUID assignment,Scope scope) {
        require(authorities.size()==1,UNAVAILABLE);
        // PUBLISH reaches this check only after verifying ownership and scope membership.
        require(authorities.get(0).allows(new AssignmentManagementAuthority.Context(actor,action,assignment,scope)),
                action == Action.PUBLISH ? FORBIDDEN : UNAVAILABLE);
    }

    private Head managed(UUID id, UUID actor, Action action, boolean write) {
        require(id != null, INVALID_INPUT);
        var head = (write ? repository.head(id, true) : repository.headForStart(id))
                .orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
        requireMembership(actor, head.scope());
        boolean owner = head.ownerId().equals(actor);
        if (owner && authorities.size() == 1 && authorities.get(0).allows(
                new AssignmentManagementAuthority.Context(actor, action, id, head.scope()))) return head;
        if (administration.size() == 1 && administration.get(0).allowsManaging(head, actor, action.permission())) return head;
        throw new AssignmentPublicationException(owner && authorities.size() == 1 && action == Action.PUBLISH ? FORBIDDEN : UNAVAILABLE);
    }
    private Map<UUID,String> verify(UUID actor,Scope scope,Definition definition) {
        require(sources.size()==1,INVALID_REFERENCE);
        var labels=sources.get(0).verify(actor,scope,definition);
        require(repository.revisionExists(definition.quizRevisionId(),definition.contentSchemaVersion()),INVALID_REFERENCE);
        var activity = definition.policy().completionActivityPublicationId();
        if (activity != null) {
            var publications = activities.getIfUnique();
            require(publications != null, PERSISTENCE_UNAVAILABLE);
            require(publications.validAssignmentSource(activity, definition.quizRevisionId()), INVALID_REFERENCE);
        }
        return labels;
    }
    private Captured snapshot(Head h,UUID id,Status status) {
        var value=repository.snapshot(h.assignmentId(),id,status).orElseThrow(()->new AssignmentPublicationException(UNAVAILABLE));
        require(value.snapshot().scope().equals(h.scope())
                && repository.matchesCapturedOwner(h, value.snapshot().ownerId()), CORRUPT);
        return value;
    }
    private Optional<Result> replay(Head h,UUID actor,UUID command,Operation operation,String hash) {
        return repository.receipt(h.assignmentId(),actor,command).map(r->{
            require(r.operation()==operation && r.fingerprint().equals(hash),CONFLICT);
            require(r.version()>0 && r.version()<=h.version(),CORRUPT);
            var captured = snapshot(h, r.snapshotId(), operation == Operation.PUBLISH ? Status.PUBLISHED : Status.DRAFT);
            var definition = captured.snapshot().definition();
            var policy = definition.policy();
            if (operation == Operation.PUBLISH && policy.formalExam() != null) {
                var authored = definition.withPolicy(new PolicyReference(policy.schemaVersion(), policy.preset(),
                        policy.formalExam().draftSettings()));
                require(verify(actor, h.scope(), authored).equals(captured.designations()), INVALID_REFERENCE);
            }
            if (policy.completionActivityPublicationId() != null) {
                require(verify(actor, h.scope(), definition).equals(captured.designations()), INVALID_REFERENCE);
            }
            return new Result(r.version(), captured, true);
        });
    }
    private String hash(Operation operation,Object command) {
        var input=mapper.createObjectNode().put("version",1).put("operation",operation.name());
        input.set("command",mapper.valueToTree(command));
        return CanonicalCommandInput.fingerprint(1,input).digest();
    }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
    private <T> T run(String operation,Supplier<T> work) {
        return run(operation, UNAVAILABLE, work);
    }
    private <T> T run(String operation, Reason unexpectedFailure, Supplier<T> work) {
        boolean joined = TransactionSynchronizationManager.isActualTransactionActive();
        require(!joined
                || !TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                && Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),TransactionDefinition.ISOLATION_READ_COMMITTED),
                UNSUPPORTED_TRANSACTION);
        long started = System.nanoTime();
        String outcome="unavailable";
        try {
            T result=transaction.execute(status->{
                try { return work.get(); }
                catch(AssignmentPublicationException failure) { throw failure.sanitized(); }
                catch(RuntimeException failure) { throw new AssignmentPublicationException(unexpectedFailure); }
            });
            outcome=result instanceof Result r && r.replayed()?"replayed":"success";
            if (joined && operation.equals("publish")) {
                recordJoinedPublication(outcome, started);
                outcome = null;
            }
            return result;
        } catch(AssignmentPublicationException failure) { outcome=failure.reason().name().toLowerCase(Locale.ROOT); throw failure; }
        catch(RuntimeException failure) {
            outcome=unexpectedFailure.name().toLowerCase(Locale.ROOT);
            throw new AssignmentPublicationException(unexpectedFailure);
        }
        finally {
            if (outcome != null) recordMetrics(operation, outcome, started);
        }
    }

    private void recordJoinedPublication(String committedOutcome, long started) {
        try {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCompletion(int status) {
                        String outcome = switch (status) {
                            case STATUS_COMMITTED -> committedOutcome;
                            case STATUS_ROLLED_BACK -> "rolled_back";
                            default -> "unknown";
                        };
                        recordMetrics("publish", outcome, started);
                    }
                });
                return;
            }
        } catch (RuntimeException ignored) {
            // A missed synchronization cannot change the outcome of the command.
        }
        recordMetrics("publish", "unknown", started);
    }

    private void recordMetrics(String operation, String outcome, long started) {
        try {
            metrics.counter("quizmaker.assignment.publication", "operation", operation, "outcome", outcome).increment();
            if (operation.equals("publish")) {
                metrics.timer("quizmaker.assignment.publication.duration", "operation", operation, "outcome", outcome)
                        .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
            }
        } catch (RuntimeException ignored) {
            // Telemetry cannot change the transaction outcome.
        }
    }
}
