package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRecoveryGuard;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.*;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming;
import uk.gegc.quizmaker.features.attempt.domain.repository.AccommodationInspectionRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AccommodationInspectionRepository.Target;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptAccessRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptTimingRepository;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;

import static uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.Reason.*;

@Service
@PreAuthorize("isAuthenticated()")
@ConditionalOnProperty(name = AccommodationInspectionService.ENABLED, havingValue = "true")
public class AccommodationInspectionServiceImpl implements AccommodationInspectionService {
    private final AuthenticatedUserLookup users;
    private final List<AccommodationInspectionAuthority> authorities;
    private final AccommodationInspectionRepository store;
    private final AttemptAccessRepository attempts;
    private final PolicySnapshotService snapshots;
    private final AttemptTimingRepository timings;
    private final AttemptPolicyResolver policies;
    private final AccommodationOverlayResolver overlays;
    private final ExecutionAuditService audit;
    private final AccommodationRecoveryGuard recovery;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public AccommodationInspectionServiceImpl(AuthenticatedUserLookup users, List<AccommodationInspectionAuthority> authorities,
            AccommodationInspectionRepository store, AttemptAccessRepository attempts, PolicySnapshotService snapshots,
            AttemptTimingRepository timings, AttemptPolicyResolver policies, AccommodationOverlayResolver overlays,
            ExecutionAuditService audit, Clock clock, MeterRegistry metrics, PlatformTransactionManager manager,
            AccommodationRecoveryGuard recovery) {
        this.users = users;
        this.authorities = List.copyOf(authorities);
        this.store = store;
        this.attempts = attempts;
        this.snapshots = snapshots;
        this.timings = timings;
        this.policies = policies;
        this.overlays = overlays;
        this.audit = audit;
        this.recovery = recovery;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = AttemptTransactions.readCommitted(manager);
    }

    @Override public Inspection inspect(UUID attemptId) {
        var sample = Timer.start();
        String outcome = "unavailable";
        try {
            var result = transaction.execute(status -> {
                try {
                    // A caller-owned transaction could still roll back the audit after disclosure.
                    if (!status.isNewTransaction()) throw unavailable();
                    return resolve(attemptId);
                } catch (RuntimeException failure) {
                    var safe = AttemptReadFailures.translate(failure);
                    throw switch (safe.reason()) {
                        case UNAUTHENTICATED, NOT_FOUND, UNSUPPORTED -> safe;
                        default -> unavailable();
                    };
                }
            });
            // Return a scoped denial only after its audit fact and outbox entry have committed.
            if (result == null) throw new AttemptDeliveryException(NOT_FOUND);
            outcome = result.source() == Source.ACCOMMODATION ? "accommodated" : "ordinary";
            return result;
        } catch (AttemptDeliveryException failure) {
            outcome = switch (failure.reason()) {
                case NOT_FOUND, UNAUTHENTICATED -> "denied";
                case UNSUPPORTED -> "version_error";
                default -> "unavailable";
            };
            throw failure;
        } catch (RuntimeException failure) {
            throw unavailable();
        } finally {
            try { sample.stop(metrics.timer("quizmaker.attempt.accommodation.inspection", "version", "1", "outcome", outcome)); }
            catch (RuntimeException ignored) { /* Telemetry cannot affect disclosure. */ }
        }
    }

    private Inspection resolve(UUID attempt) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (!(auth instanceof UsernamePasswordAuthenticationToken) || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserDetails principal) || !principal.isEnabled()
                || principal.getUsername() == null || principal.getUsername().isBlank()
                || !principal.getUsername().equals(auth.getName())
                || !principal.isAccountNonLocked() || !principal.isAccountNonExpired() || !principal.isCredentialsNonExpired())
            throw new AttemptDeliveryException(UNAUTHENTICATED);
        if (attempt == null || authorities.size() != 1) throw new AttemptDeliveryException(NOT_FOUND);
        var actor = users.lockActiveUserId(principal.getUsername()).orElseThrow(() -> new AttemptDeliveryException(NOT_FOUND));
        var target = store.target(attempt).orElseThrow(() -> new AttemptDeliveryException(NOT_FOUND));
        var decision = authorities.get(0).lock(actor, AccommodationInspectionAuthority.PERMISSION, target)
                .orElseThrow(() -> new AttemptDeliveryException(NOT_FOUND));
        if (!Objects.equals(target.organization(), decision.organization()) || decision.installation() == null)
            throw new AttemptDeliveryException(NOT_FOUND);
        if (decision.auditVersion() < 1 || decision.retainedUntil() == null
                || !decision.retainedUntil().isAfter(clock.instant())) throw unavailable();

        var view = decision.permitted() ? project(target) : null;
        var event = UUID.randomUUID();
        audit.record(new Fact(event, new Scope(decision.installation(), target.organization()), actor,
                Purpose.OPERATIONS, Resource.ATTEMPT, target.attempt(), Operation.PROTECTED_INVESTIGATION,
                view == null ? Outcome.DENIED : Outcome.ACCESSED, event, decision.auditVersion(), decision.retainedUntil()));
        return view;
    }

    private Inspection project(Target target) {
        recovery.requireAccess(target.assignment());
        var saved = attempts.lockEvidence(target.attempt(), target.learner()).orElseThrow(AccommodationInspectionServiceImpl::unavailable);
        var binding = saved.assignment();
        if (binding == null || !target.assignment().equals(binding.assignmentId())
                || !target.publication().equals(binding.snapshotId()) || !target.learner().equals(binding.subjectId())
                || !target.revision().equals(saved.revisionId())
                || !Objects.equals(target.organization(), binding.scope().organizationId())) throw unavailable();

        var resolution = snapshots.readCurrent(saved.contentOwnerId(), saved.policySnapshotId()).resolution();
        var checkpoint = timings.read(target.attempt()).orElseThrow(AccommodationInspectionServiceImpl::unavailable);
        if (!FormalExamPolicy.REFERENCE.equals(resolution.preset())
                || !target.revision().equals(resolution.policy().content().quizRevisionId())
                || !checkpoint.policySnapshotId().equals(saved.policySnapshotId())
                || !checkpoint.policy().equals(resolution.policy().timing())
                || !checkpoint.startedAt().equals(saved.lifecycle().startedAt())) throw unavailable();
        var version = verifyCapture(target, resolution, checkpoint);
        var current = timings.adjusted(checkpoint).orElse(checkpoint);
        return new Inspection(version == null ? Source.FORMAL_EXAM : Source.ACCOMMODATION, version,
                checkpoint.policy().duration().getSeconds(), current.effectiveDeadline());
    }

    private Integer verifyCapture(Target target, PolicyResolution saved, AttemptTiming checkpoint) {
        var captures = store.captured(target.attempt());
        if (!saved.hasAccommodatedDuration()) {
            if (!captures.isEmpty()) throw unavailable();
            return null;
        }
        if (captures.isEmpty()) throw unavailable();
        var scope = new AccommodationOverlay.Scope(target.organization(), target.publication(), target.revision(), target.learner());
        var close = checkpoint.policy().overallDeadline();
        // Verify the hash over all tied winners at the saved instant. Never look up current grants.
        var base = policies.resolveFormalAssignment(saved.policy().content(), saved.policy().attempts(), close);
        var resolved = overlays.resolve(new AccommodationOverlay.Request(AccommodationOverlay.VERSION, scope, base,
                checkpoint.startedAt(), close, captures.stream().map(AccommodationInspectionRepository.Capture::grant).toList()));
        var applied = resolved.applied().orElseThrow(AccommodationInspectionServiceImpl::unavailable);
        if (!resolved.timing().equals(checkpoint.policy()) || applied.grants().size() != captures.size()
                || captures.stream().anyMatch(c -> !target.assignment().equals(c.assignment()) || !applied.hash().equals(c.hash())))
            throw unavailable();
        return applied.version();
    }

    private static AttemptDeliveryException unavailable() { return new AttemptDeliveryException(UNAVAILABLE); }
}
