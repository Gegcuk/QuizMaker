package uk.gegc.quizmaker.features.attempt.application.impl;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import uk.gegc.quizmaker.features.attempt.application.AccommodationOverlayResolver;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.TimingMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.TimingPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.ReceiptException;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Applied;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Code;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Grant;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.GrantReference;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Request;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Result;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlayException;
import uk.gegc.quizmaker.features.attempt.domain.model.snapshot.PolicySnapshotException;
import uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming;
import uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTimingException;
import uk.gegc.quizmaker.features.attempt.infra.policy.CanonicalPolicyFormat;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.VERSION;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlayException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlayException.require;
import static uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming.isRepresentableTime;

@Service
public final class AccommodationOverlayResolverImpl implements AccommodationOverlayResolver {
    private final CanonicalPolicyFormat baseFormat = new CanonicalPolicyFormat();
    private final MeterRegistry metrics;

    public AccommodationOverlayResolverImpl(MeterRegistry metrics) {
        this.metrics = metrics;
    }

    @Override
    public Result resolve(Request request) {
        try {
            var result = resolveTiming(request);
            count(result.applied().isPresent() ? "applied" : "no_overlay");
            return result;
        } catch (AccommodationOverlayException failure) {
            count(failure.reason().name().toLowerCase(Locale.ROOT));
            throw failure;
        }
    }

    private Result resolveTiming(Request request) {
        require(request != null && request.scope() != null, INVALID_INPUT);
        require(request.version() == VERSION, UNSUPPORTED_VERSION);
        var scope = request.scope();
        require(scope.assignmentVersionId() != null && scope.quizRevisionId() != null
                && scope.participantId() != null, INVALID_INPUT);
        var start = request.proposedStartAt();
        require(isRepresentableTime(start) && (request.assignmentClosesAt() == null
                || isRepresentableTime(request.assignmentClosesAt())), INVALID_TIMING);
        try {
            baseFormat.verify(request.basePolicy());
        } catch (PolicySnapshotException failure) {
            throw new AccommodationOverlayException(INVALID_BASE_POLICY);
        }
        var base = request.basePolicy().policy();
        require(scope.quizRevisionId().equals(base.content().quizRevisionId()), SCOPE_MISMATCH);
        var applicable = applicableGrants(request);
        var baseTiming = base.timing();
        var close = earlier(baseTiming.overallDeadline(), request.assignmentClosesAt());
        require(close == null || start.isBefore(close), CLOSED_WINDOW);

        var code = applicable.stream().map(Grant::code).max(Comparator.comparingInt(Code::percentage)).orElse(null);
        if (baseTiming.mode() == TimingMode.NONE) {
            require(code == null, UNSUPPORTED_TIMING);
            return new Result(baseTiming, Optional.empty());
        }
        var baseDuration = baseTiming.duration();
        require(code == null || baseDuration != null, UNSUPPORTED_TIMING);
        var duration = code == null ? baseDuration : adjustedDuration(baseDuration, code);
        var timing = new TimingPolicy(baseTiming.mode(), duration, close);
        try {
            var deadlines = AttemptTiming.calculateDeadlines(timing, start);
            if (code == null) return new Result(timing, Optional.empty());

            var sources = applicable.stream().filter(grant -> grant.code() == code)
                    .map(grant -> new GrantReference(grant.grantId(), grant.grantVersion())).toList();
            var available = Duration.between(start, deadlines.effectiveDeadline());
            var applied = new Applied(VERSION, code, sources, hash(request, timing, code, sources),
                    deadlines.effectiveDeadline(), available, available.compareTo(duration) < 0);
            return new Result(timing, Optional.of(applied));
        } catch (AttemptTimingException failure) {
            throw new AccommodationOverlayException(INVALID_TIMING);
        }
    }

    private static List<Grant> applicableGrants(Request request) {
        var grants = new TreeMap<UUID, Grant>();
        for (var grant : request.grants()) {
            require(grant.overlayVersion() == VERSION, UNSUPPORTED_VERSION);
            require(request.scope().equals(grant.scope()), SCOPE_MISMATCH);
            require(grant.grantId() != null && grant.grantVersion() > 0 && grant.code() != null, INVALID_INPUT);
            require(isRepresentableTime(grant.effectiveFrom()) && (grant.expiresAt() == null
                    || isRepresentableTime(grant.expiresAt()) && grant.effectiveFrom().isBefore(grant.expiresAt())),
                    INVALID_TIMING);
            var previous = grants.putIfAbsent(grant.grantId(), grant);
            require(previous == null || previous.equals(grant), CONFLICTING_GRANT);
        }
        var applicable = new ArrayList<Grant>();
        for (var grant : grants.values()) {
            var start = request.proposedStartAt();
            if (!start.isBefore(grant.effectiveFrom()) && (grant.expiresAt() == null || start.isBefore(grant.expiresAt()))) {
                applicable.add(grant);
            }
        }
        return applicable;
    }

    private static Duration adjustedDuration(Duration base, Code code) {
        var seconds = BigDecimal.valueOf(base.getSeconds()).add(BigDecimal.valueOf(base.getNano(), 9));
        var multiplier = BigDecimal.valueOf(100L + code.percentage(), 2);
        try {
            return Duration.ofSeconds(seconds.multiply(multiplier).setScale(0, RoundingMode.CEILING).longValueExact());
        } catch (ArithmeticException failure) {
            throw new AccommodationOverlayException(INVALID_TIMING);
        }
    }

    private static Instant earlier(Instant first, Instant second) {
        return first == null || second != null && second.isBefore(first) ? second : first;
    }

    /** Hash only the timing policy and its grant provenance. Preview time is transient. */
    private static String hash(Request request, TimingPolicy timing, Code code, List<GrantReference> sources) {
        var scope = request.scope();
        var evidence = JsonNodeFactory.instance.objectNode()
                .put("kind", "accommodation-overlay")
                .put("version", VERSION)
                .put("basePolicyHash", request.basePolicy().hash())
                .put("assignmentVersionId", scope.assignmentVersionId().toString())
                .put("participantId", scope.participantId().toString())
                .put("code", code.name())
                .put("durationSeconds", timing.duration().getSeconds());
        if (scope.organizationId() != null) evidence.put("organizationId", scope.organizationId().toString());
        if (timing.overallDeadline() != null) evidence.put("overallDeadline", timing.overallDeadline().toString());
        var grants = evidence.putArray("grants");
        for (var source : sources) {
            grants.addObject().put("grantId", source.grantId().toString()).put("grantVersion", source.grantVersion());
        }
        try {
            return CanonicalCommandInput.fingerprint(VERSION, evidence).digest();
        } catch (ReceiptException failure) {
            throw new AccommodationOverlayException(CANONICALIZATION_FAILED);
        }
    }

    private void count(String outcome) {
        try {
            metrics.counter("attempt.accommodation.overlay.resolutions", "version", Integer.toString(VERSION),
                    "outcome", outcome).increment();
        } catch (RuntimeException ignored) {
            // Metrics cannot change a resolution result or mask its rejection reason.
        }
    }
}
