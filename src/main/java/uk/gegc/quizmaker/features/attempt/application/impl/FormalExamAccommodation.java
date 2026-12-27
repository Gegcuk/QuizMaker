package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRecoveryGuard;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.State;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Context;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentAccommodationRepository;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentAccommodationRepository.StartGrant;
import uk.gegc.quizmaker.features.attempt.application.AccommodationOverlayResolver;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService.AssignmentCommand;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService.ExamTiming;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService.ExamTimingOffer;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.FormalAssignmentPreset;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Grant;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Scope;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlayException;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptTimingRepository;
import uk.gegc.quizmaker.features.attempt.infra.policy.CanonicalPolicyFormat;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;

import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.*;

/** Timing only. Callers verify current assignment authority and retain the admission locks. */
@Component
public final class FormalExamAccommodation {
    private static final String MAC = "HmacSHA256";
    private final AssignmentAccommodationRepository grants;
    private final AccommodationOverlayResolver resolver;
    private final AttemptTimingRepository timings;
    private final AccommodationRecoveryGuard recovery;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final SecretKeySpec offerKey;
    private final CanonicalPolicyFormat format = new CanonicalPolicyFormat();

    public FormalExamAccommodation(AssignmentAccommodationRepository grants, AccommodationOverlayResolver resolver,
            AttemptTimingRepository timings, Clock clock, MeterRegistry metrics, AuthRateLimitProperties keys,
            AccommodationRecoveryGuard recovery) {
        this.grants = grants;
        this.resolver = resolver;
        this.timings = timings;
        this.recovery = recovery;
        this.clock = clock;
        this.metrics = metrics;
        var shared = new SecretKeySpec(keys.getKeySecret().getBytes(StandardCharsets.UTF_8), MAC);
        this.offerKey = new SecretKeySpec(authenticate(shared, "quizmaker:formal-exam-timing-offer:v1"), MAC);
    }

    Plan resolve(AssignmentCommand command, Context context, PolicyResolution base) {
        var assignment = context.assignment();
        var scope = new Scope(assignment.scope().organizationId(), assignment.id(),
                assignment.definition().quizRevisionId(), context.subject().userId());
        recovery.requireAccess(assignment.assignmentId());
        var facts = grants.forStart(assignment.assignmentId(), scope);
        return resolve(command, context, base, scope, facts);
    }

    Plan refresh(AssignmentCommand command, Context context, Plan previous) {
        // The start still owns the learner guard. Only time can change the applicability of these facts.
        return resolve(command, context, previous.base(), previous.scope(), previous.grants());
    }

    private Plan resolve(AssignmentCommand command, Context context, PolicyResolution base, Scope scope,
            List<StartGrant> facts) {
        var assignment = context.assignment();
        var now = CommandReceipt.time(clock.instant());
        var opensAt = assignment.definition().availability().opensAt();
        if (opensAt != null && now.isBefore(opensAt)) throw new AttemptStartException(ENTRY_CLOSED);
        var current = new ArrayList<Grant>();
        boolean ended = false;
        for (var fact : facts) {
            var version = fact.version();
            var terms = version.terms();
            ended |= fact.previousIncreaseEndedAt() != null && !now.isBefore(fact.previousIncreaseEndedAt())
                    || version.state() == State.GRANTED && !now.isBefore(terms.expiresAt());
            if (version.state() == State.GRANTED) {
                current.add(new Grant(version.overlayVersion(), version.grantId(), version.version(), version.scope(),
                        terms.code(), terms.effectiveFrom(), terms.expiresAt()));
            }
        }

        AccommodationOverlay.Result effective;
        try {
            effective = resolver.resolve(new AccommodationOverlay.Request(AccommodationOverlay.VERSION,
                    scope, base, now, context.closesAt(), current));
        } catch (AccommodationOverlayException failure) {
            throw new AttemptStartException(switch (failure.reason()) {
                case CLOSED_WINDOW -> ENTRY_CLOSED;
                case UNSUPPORTED_TIMING -> UNSUPPORTED_CAPABILITY;
                default -> ELIGIBILITY_UNAVAILABLE;
            });
        }
        var timing = effective.timing();
        var deadline = AttemptTiming.calculateDeadlines(timing, now).effectiveDeadline();
        var offered = timing(timing.duration(), now, deadline);
        // Bind only stable terms. Time passing below the same absolute cap cannot stale an offer.
        String data = String.join("/", assignment.assignmentId().toString(), assignment.id().toString(),
                Long.toString(assignment.version()), scope.quizRevisionId().toString(),
                String.valueOf(scope.organizationId()), scope.participantId().toString(), command.key().digest(),
                base.hash(), timing.duration().toString());
        String reference = HexFormat.of().formatHex(authenticate(offerKey, data));
        return new Plan(now, base, scope, facts, effective, new ExamTimingOffer(offered, reference, ended));
    }

    boolean accepts(Plan current, String reference) {
        if (reference == null) return current.effective().applied().isEmpty() && !current.offer().previousIncreaseEnded();
        return MessageDigest.isEqual(reference.getBytes(StandardCharsets.US_ASCII),
                current.offer().reference().getBytes(StandardCharsets.US_ASCII));
    }

    PolicyResolution policy(Plan plan) {
        if (plan.effective().applied().isEmpty()) return plan.base();
        var policy = plan.base().policy();
        var timing = plan.effective().timing();
        return format.encodeAccommodatedFormalAssignment(FormalAssignmentPreset.bindAccommodation(
                policy.content(), policy.attempts(), timing.overallDeadline(), timing.duration()));
    }

    void capture(UUID assignment, UUID attempt, Plan plan) {
        plan.effective().applied().ifPresent(applied -> grants.capture(assignment, attempt, applied));
    }

    ExamTiming captured(UUID assignment, UUID attempt) {
        recovery.requireAccess(assignment);
        var saved = timings.read(attempt).orElseThrow(() -> new AttemptStartException(PERSISTENCE_UNAVAILABLE));
        return timing(saved.policy().duration(), saved.startedAt(), saved.effectiveDeadline());
    }

    void completed(boolean replayed, Plan plan) {
        var committed = replayed ? "replayed" : plan.offer().timing().cappedByClose()
                ? "capped" : plan.effective().applied().isPresent() ? "applied" : "ordinary";
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            count(committed);
            return;
        }
        try {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    count(switch (status) {
                        case STATUS_COMMITTED -> committed;
                        case STATUS_ROLLED_BACK -> "rolled_back";
                        default -> "unknown_outcome";
                    });
                }
            });
        } catch (RuntimeException ignored) { /* Telemetry cannot affect start. */ }
    }

    void count(String outcome) {
        try { metrics.counter("quizmaker.attempt.accommodation.start", "outcome", outcome).increment(); }
        catch (RuntimeException ignored) { /* Telemetry cannot affect start. */ }
    }

    private static ExamTiming timing(Duration nominal, Instant start, Instant deadline) {
        var available = Duration.between(start, deadline);
        return new ExamTiming(nominal, available, deadline, available.compareTo(nominal) < 0);
    }

    private static byte[] authenticate(SecretKeySpec key, String body) {
        try {
            Mac mac = Mac.getInstance(MAC);
            mac.init(key);
            return mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException failure) {
            throw new AttemptStartException(PERSISTENCE_UNAVAILABLE);
        }
    }

    record Plan(Instant at, PolicyResolution base, Scope scope, List<StartGrant> grants,
                AccommodationOverlay.Result effective, ExamTimingOffer offer) {
        @Override public String toString() { return "AccommodationStartPlan[redacted]"; }
    }
}
