package uk.gegc.quizmaker.features.result.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.ExecutionTraceService;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace;
import uk.gegc.quizmaker.features.result.application.ManualResultReleaseContext;
import uk.gegc.quizmaker.features.result.application.FormalResultReleased;
import uk.gegc.quizmaker.features.result.application.ManualResultReleaseService;
import uk.gegc.quizmaker.features.result.application.ReleaseConfigurationReader;
import uk.gegc.quizmaker.features.result.domain.model.ResultRelease;
import uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException;
import uk.gegc.quizmaker.features.result.domain.model.disclosure.ResultDisclosure;
import uk.gegc.quizmaker.features.result.domain.model.release.ManualRelease.Assignment;
import uk.gegc.quizmaker.features.result.domain.model.release.ManualRelease.Receipt;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfigurationException;
import uk.gegc.quizmaker.features.result.domain.repository.ManualResultReleaseRepository;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNotificationEventRepository;
import uk.gegc.quizmaker.features.result.domain.repository.ResultReleaseRepository;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import static uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException.require;
import static uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException.Reason.*;

@Service
public class ManualResultReleaseServiceImpl implements ManualResultReleaseService {
    private final List<ManualResultReleaseContext> contexts;
    private final AuthenticatedUserLookup users;
    private final ManualResultReleaseRepository commands;
    private final ResultReleaseRepository releases;
    private final ResultNotificationEventRepository events;
    private final ApplicationEventPublisher applicationEvents;
    private final ReleaseConfigurationReader configurations;
    private final ExecutionTraceService trace;
    private final ExecutionAuditService audit;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public ManualResultReleaseServiceImpl(List<ManualResultReleaseContext> contexts, AuthenticatedUserLookup users,
            ManualResultReleaseRepository commands, ResultReleaseRepository releases, ResultNotificationEventRepository events,
            ReleaseConfigurationReader configurations, ExecutionTraceService trace, ExecutionAuditService audit,
            Clock clock, MeterRegistry metrics, PlatformTransactionManager transactions, ApplicationEventPublisher applicationEvents) {
        this.contexts = List.copyOf(contexts);
        this.users = users;
        this.commands = commands;
        this.releases = releases;
        this.events = events;
        this.applicationEvents = applicationEvents;
        this.configurations = configurations;
        this.trace = trace;
        this.audit = audit;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = AttemptTransactions.readCommitted(transactions);
    }

    @Override
    public Acknowledgement release(Command command) {
        AttemptTransactions.requireCompatible(transaction.getTransactionManager(), true);
        try {
            return transaction.execute(status -> {
                try {
                    return execute(command);
                } catch (RuntimeException failure) {
                    throw safe(failure);
                }
            });
        } catch (RuntimeException failure) {
            var safe = safe(failure);
            count(safe.reason() == NOT_FOUND ? "denied" : safe.reason().name().toLowerCase(Locale.ROOT));
            throw safe;
        }
    }

    private Acknowledgement execute(Command command) {
        require(command != null && command.submissionId() != null && command.expectedResultId() != null
                && command.commandId() != null, INVALID_INPUT);
        require(contexts.size() == 1, NOT_FOUND);
        var context = contexts.get(0);
        var actor = currentActor();
        var assignment = commands.assignment(command.submissionId()).orElseThrow(ManualResultReleaseServiceImpl::notFound);
        var installation = context.lockGrant(actor, assignment).orElseThrow(ManualResultReleaseServiceImpl::notFound);

        var recorded = commands.receipt(actor, command.commandId());
        if (recorded.isPresent()) return replay(command, assignment, recorded.get());

        var source = releases.lockSource(command.submissionId());
        require(source.binding().quizRevisionId().equals(assignment.quizRevisionId()), CORRUPT);
        // A contender may have committed while this transaction waited for the submission lock.
        var committedWhileWaiting = commands.receipt(actor, command.commandId());
        if (committedWhileWaiting.isPresent()) return replay(command, assignment, committedWhileWaiting.get());
        require(source.resultId().equals(command.expectedResultId()), CONFLICT);
        require(releases.find(source.resultId()).isEmpty() && !releases.scheduled(source.resultId()), CONFLICT);

        var captured = context.capturedRule(assignment).orElseThrow(() -> new ResultReleaseException(UNSUPPORTED));
        require(captured.configurationId() != null && captured.auditRetainedUntil() != null, UNSUPPORTED);
        var configuration = configurations.readBound(source.ownerId(), source.quizId(), assignment.quizRevisionId(),
                captured.configurationId());
        var rule = configuration.rule();
        require(rule.family() == ResultDisclosure.Family.FORMAL_ASSESSMENT
                && rule.triggers().equals(Set.of(ReleaseConfiguration.Trigger.MANUAL))
                && rule.manualAuthority() == ReleaseConfiguration.ManualAuthority.DEDICATED_ASSIGNMENT_AND_ORGANIZATION_PERMISSION,
                UNSUPPORTED);

        var at = CommandReceipt.time(clock.instant());
        require(!at.isBefore(source.createdAt()) && captured.auditRetainedUntil().isAfter(at), UNAVAILABLE);
        var formal = releases.formalConfiguration(source);
        formal.ifPresent(binding -> {
            require(binding.id().equals(configuration.id())
                    && binding.version() == configuration.publicationVersion(), CORRUPT);
            require(!at.isBefore(binding.releaseFloor()), NOT_READY);
        });
        var release = new ResultRelease(UUID.randomUUID(), 1, source.resultId(), at, true);
        var binding = source.binding();
        // The execution trace references the release. The protected receipt and audit record the actual caller.
        trace.append(new ExecutionTrace.Scope(binding.attemptId(), binding.policySnapshotId(), binding.formId()),
                new ExecutionTrace.Event(1, release.id(), ExecutionTrace.Type.RESULT_RELEASED, ExecutionTrace.Actor.SYSTEM,
                        new ExecutionTrace.Data(release.id(), null, null, null, ExecutionTrace.ReasonCode.RELEASED)));
        releases.insert(release);
        commands.insert(new Receipt(actor, command.commandId(), command.submissionId(), source.resultId(), release.id(),
                assignment.versionId(), configuration.id(), configuration.hash()));
        audit.record(new ExecutionAudit.Fact(release.id(), new ExecutionAudit.Scope(installation, assignment.organizationId()),
                actor, ExecutionAudit.Purpose.RESULT_ADMINISTRATION, ExecutionAudit.Resource.RESULT, source.resultId(),
                ExecutionAudit.Operation.RELEASE_RESULT, ExecutionAudit.Outcome.APPLIED, command.commandId(),
                rule.version(), captured.auditRetainedUntil()));
        events.insertFormal(release, ReleaseConfiguration.Trigger.MANUAL);
        if (formal.isPresent()) applicationEvents.publishEvent(new FormalResultReleased(release));
        afterCommit("released", Duration.between(source.createdAt(), at).toMillis());
        return new Acknowledgement(release, false);
    }

    private Acknowledgement replay(Command command, Assignment assignment, Receipt receipt) {
        require(receipt.submissionId().equals(command.submissionId())
                && receipt.resultId().equals(command.expectedResultId()), CONFLICT);
        require(receipt.assignmentVersionId().equals(assignment.versionId()), CORRUPT);
        var release = releases.find(receipt.resultId()).orElseThrow(() -> new ResultReleaseException(CORRUPT));
        require(release.manual() && release.id().equals(receipt.releaseId())
                && releases.manualRule(receipt.resultId()).isPresent(), CORRUPT);
        afterCommit("replayed", null);
        return new Acknowledgement(release, true);
    }

    private UUID currentActor() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof UsernamePasswordAuthenticationToken) || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserDetails principal)
                || !principal.isEnabled() || !principal.isAccountNonLocked() || !principal.isAccountNonExpired()
                || !principal.isCredentialsNonExpired() || principal.getUsername() == null
                || !principal.getUsername().equals(authentication.getName())) throw notFound();
        return users.lockActiveUserId(principal.getUsername()).orElseThrow(ManualResultReleaseServiceImpl::notFound);
    }

    private static ResultReleaseException notFound() {
        return new ResultReleaseException(NOT_FOUND);
    }

    private static ResultReleaseException safe(RuntimeException failure) {
        if (failure instanceof ReleaseConfigurationException configuration) {
            return new ResultReleaseException(switch (configuration.reason()) {
                case UNAVAILABLE -> UNAVAILABLE;
                case CORRUPT -> CORRUPT;
                default -> UNSUPPORTED;
            });
        }
        return ResultReleaseFailures.safe(failure);
    }

    private void afterCommit(String outcome, Long lag) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                count(outcome);
                if (lag != null) {
                    ResultNotificationMetrics.written(metrics, ReleaseConfiguration.Trigger.MANUAL);
                    try { metrics.summary("quizmaker.result.manual.release_lag_ms", "version", "1").record(lag); }
                    catch (RuntimeException ignored) { /* Optional telemetry cannot change a committed outcome. */ }
                }
            }
        });
    }

    private void count(String outcome) {
        try { metrics.counter("quizmaker.result.manual", "version", "1", "outcome", outcome).increment(); }
        catch (RuntimeException ignored) { /* Optional telemetry cannot change a command outcome. */ }
    }
}
