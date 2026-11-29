package uk.gegc.quizmaker.features.attempt.resolution;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import uk.gegc.quizmaker.features.attempt.application.AccommodationOverlayResolver;
import uk.gegc.quizmaker.features.attempt.application.impl.AccommodationOverlayResolverImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptPolicyResolverImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptPresetServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptTimingServiceImpl;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleState;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.BuiltInPracticePreset;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.*;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlayException;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.*;
import uk.gegc.quizmaker.features.attempt.domain.model.snapshot.PolicySnapshot;
import uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptTimingRepository;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Code.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlayException.Reason.*;

class AccommodationOverlayResolverTest {
    private static final Instant START = Instant.parse("2026-11-29T12:00:00.000001Z");
    private static final Scope SCOPE = new Scope(id(1), id(2), id(3), id(4));
    private static final Duration BASE_DURATION = Duration.ofMinutes(30);
    private static final Duration ACCOMMODATED_DURATION = Duration.ofMinutes(45);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final AccommodationOverlayResolver resolver = new AccommodationOverlayResolverImpl(metrics);
    private final AttemptPolicyResolverImpl baseResolver = new AttemptPolicyResolverImpl(new AttemptPresetServiceImpl(), metrics);

    @Test
    void appliesTheGreatestIncreaseAndKeepsStableProvenanceAcrossInputOrder() {
        var base = basePolicy(BASE_DURATION, null);
        var quarter = grant(10, EXTRA_TIME_25);
        var half = grant(11, EXTRA_TIME_50);
        var result = resolver.resolve(request(base, null, quarter, half));
        var applied = result.applied().orElseThrow();

        assertThat(result.timing().duration()).isEqualTo(ACCOMMODATED_DURATION);
        assertThat(applied.availableTime()).isEqualTo(ACCOMMODATED_DURATION);
        assertThat(applied.effectiveDeadline()).isEqualTo(START.plus(ACCOMMODATED_DURATION));
        assertThat(applied.reducedTimeWarning()).isFalse();
        assertThat(applied.version()).isEqualTo(1);
        assertThat(applied.code()).isEqualTo(EXTRA_TIME_50);
        assertThat(applied.grants()).containsExactly(new GrantReference(half.grantId(), 1));
        assertThat(applied.hash()).matches("[0-9a-f]{64}");
        assertThat(resolver.resolve(request(base, null, half, quarter, half))).isEqualTo(result);
        assertThat(base.policy().timing().duration()).isEqualTo(BASE_DURATION);
    }

    @Test
    void retainsEveryGrantAtTheMaximumAndBindsTheHashToTheirVersions() {
        var base = basePolicy(BASE_DURATION, null);
        var first = grant(11, EXTRA_TIME_100);
        var second = grant(12, EXTRA_TIME_100);
        var result = resolver.resolve(request(base, null, second, first));
        var applied = result.applied().orElseThrow();

        assertThat(applied.availableTime()).isEqualTo(Duration.ofHours(1));
        assertThat(applied.grants()).containsExactly(new GrantReference(first.grantId(), 1),
                new GrantReference(second.grantId(), 1));
        assertThat(resolver.resolve(request(base, null, first, second))).isEqualTo(result);

        var updated = new Grant(1, second.grantId(), 2, SCOPE, second.code(), second.effectiveFrom(), null);
        var newEvidence = resolver.resolve(request(base, null, first, updated)).applied().orElseThrow();
        assertThat(newEvidence.availableTime()).isEqualTo(applied.availableTime());
        assertThat(newEvidence.hash()).isNotEqualTo(applied.hash());
    }

    @Test
    void preservesAbsoluteCloseAndUsesTheSameDeadlineAsAttemptTiming() {
        var close = START.plus(Duration.ofMinutes(25));
        var base = basePolicy(BASE_DURATION, close.plusSeconds(60));
        var half = grant(10, EXTRA_TIME_50);
        var result = resolver.resolve(request(base, close, half));
        var applied = result.applied().orElseThrow();
        var captured = AttemptTiming.capture(id(20), id(21), result.timing(), START);

        assertThat(result.timing().duration()).isEqualTo(ACCOMMODATED_DURATION);
        assertThat(result.timing().overallDeadline()).isEqualTo(close);
        assertThat(applied.availableTime()).isEqualTo(Duration.ofMinutes(25));
        assertThat(applied.effectiveDeadline()).isEqualTo(captured.effectiveDeadline()).isEqualTo(close);
        assertThat(applied.reducedTimeWarning()).isTrue();
        assertThat(resolver.resolve(request(base, close.plusSeconds(120), half)).timing().overallDeadline())
                .isEqualTo(base.policy().timing().overallDeadline());

        var later = resolver.resolve(new Request(1, SCOPE, base, START.plusSeconds(60), close, List.of(half)))
                .applied().orElseThrow();
        assertThat(later.availableTime()).isEqualTo(Duration.ofMinutes(24));
        assertThat(later.hash()).isEqualTo(applied.hash());
    }

    @Test
    void inactiveGrantsStillLeaveTimedAttemptsBoundByTheEarlierAbsoluteDeadline() {
        var close = START.plus(Duration.ofMinutes(25));
        var earlierClose = close.minusSeconds(60);
        var expired = new Grant(1, id(10), 1, SCOPE, EXTRA_TIME_50, START.minusSeconds(1), START);

        for (var grants : List.of(List.<Grant>of(), List.of(expired))) {
            for (var base : List.of(basePolicy(BASE_DURATION, null), basePolicy(null, close.plusSeconds(60)))) {
                var result = resolver.resolve(new Request(1, SCOPE, base, START, close, grants));
                assertThat(result.applied()).isEmpty();
                assertThat(result.timing().duration()).isEqualTo(base.policy().timing().duration());
                assertThat(result.timing().overallDeadline()).isEqualTo(close);
                assertThat(AttemptTiming.capture(id(20), id(21), result.timing(), START).effectiveDeadline())
                        .isEqualTo(close);
            }

            var base = basePolicy(BASE_DURATION, earlierClose);
            var result = resolver.resolve(new Request(1, SCOPE, base, START, close, grants));
            assertThat(result.timing().overallDeadline()).isEqualTo(earlierClose);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void capturesAssignmentCloseForAQuizWithoutAPersonalTimer(boolean expiredGrant) {
        var close = START.plus(Duration.ofMinutes(25));
        var base = basePolicy(null, null);
        var expired = new Grant(1, id(10), 1, SCOPE, EXTRA_TIME_50, START.minusSeconds(1), START);
        var grants = expiredGrant ? List.of(expired) : List.<Grant>of();
        var result = resolver.resolve(new Request(1, SCOPE, base, START, close, grants));
        var repository = mock(AttemptTimingRepository.class);
        captureTiming(result.timing(), repository);

        var inserted = ArgumentCaptor.forClass(AttemptTiming.class);
        verify(repository).insert(inserted.capture());
        var captured = inserted.getValue();
        assertThat(captured.policy()).isEqualTo(new TimingPolicy(TimingMode.TOTAL_ATTEMPT, null, close));
        assertThat(captured.durationDeadline()).isNull();
        assertThat(captured.effectiveDeadline()).isEqualTo(close);
        assertThat(captured.decide(close.minusNanos(1_000))).isEqualTo(AttemptTiming.Decision.OPEN);
        assertThat(captured.decide(close)).isEqualTo(AttemptTiming.Decision.EXPIRED);
        assertThat(result.applied()).isEmpty();
    }

    @Test
    void keepsAnUntimedQuizWithoutAnAssignmentCloseFreeOfTimingFacts() {
        var result = resolver.resolve(request(basePolicy(null, null), null));
        var repository = mock(AttemptTimingRepository.class);
        captureTiming(result.timing(), repository);

        assertThat(result.timing()).isEqualTo(new TimingPolicy(TimingMode.NONE));
        assertThat(result.applied()).isEmpty();
        verifyNoInteractions(repository);
    }

    @Test
    void validatesUnrepresentableTimedStartsEvenWithoutAnApplicableGrant() {
        var expired = new Grant(1, id(10), 1, SCOPE, EXTRA_TIME_50, START.minusSeconds(1), START);
        var close = START.plus(Duration.ofMinutes(25));
        for (var grants : List.of(List.<Grant>of(), List.of(expired))) {
            var oversized = basePolicy(Duration.ofSeconds(Long.MAX_VALUE), null);
            rejects(new Request(1, SCOPE, oversized, START, close, grants), INVALID_TIMING);
            var nearLimit = Instant.parse("9999-12-31T23:59:59Z");
            rejects(new Request(1, SCOPE, basePolicy(BASE_DURATION, null), nearLimit, null, grants), INVALID_TIMING);
        }
    }

    @Test
    void versionOneEvidenceMatchesThePublishedGoldenHash() {
        var close = START.plus(Duration.ofMinutes(25));
        var result = resolver.resolve(request(basePolicy(BASE_DURATION, null), close, grant(11, EXTRA_TIME_50)));

        assertThat(result.applied().orElseThrow().hash())
                .isEqualTo("1fef1065484c17eb49014006f03c80ee1f8cd176adc5f674e59f6bd97b610151");
    }

    @Test
    void rejectsClosedWindowsAndPreservesTheExactSubsecondCap() {
        var base = basePolicy(BASE_DURATION, null);
        var half = grant(10, EXTRA_TIME_50);
        for (var closed : List.of(START.minusNanos(1_000), START)) {
            rejects(request(base, closed, half), CLOSED_WINDOW);
            rejects(request(basePolicy(BASE_DURATION, closed), null, half), CLOSED_WINDOW);
        }

        var exactClose = START.plus(ACCOMMODATED_DURATION);
        var exact = resolver.resolve(request(base, exactClose, half)).applied().orElseThrow();
        assertThat(exact.availableTime()).isEqualTo(ACCOMMODATED_DURATION);
        assertThat(exact.reducedTimeWarning()).isFalse();

        var nearClose = START.plusNanos(1_000);
        var capped = resolver.resolve(request(base, nearClose, half)).applied().orElseThrow();
        assertThat(capped.availableTime()).isEqualTo(Duration.ofNanos(1_000));
        assertThat(capped.reducedTimeWarning()).isTrue();
    }

    @Test
    void roundsTheProductUpToWholeSecondsAndRejectsUnrepresentableTiming() {
        var quarter = grant(10, EXTRA_TIME_25);
        var fractional = basePolicy(Duration.ofSeconds(1, 1_000), null);
        var first = resolver.resolve(request(fractional, null, quarter));
        assertThat(first.timing().duration()).isEqualTo(Duration.ofSeconds(2));
        assertThat(resolver.resolve(request(fractional, null, quarter))).isEqualTo(first);
        assertThat(resolver.resolve(request(basePolicy(Duration.ofSeconds(4), null), null, quarter))
                .timing().duration()).isEqualTo(Duration.ofSeconds(5));

        rejects(request(basePolicy(Duration.ofSeconds(Long.MAX_VALUE), null), null, quarter), INVALID_TIMING);
        rejects(new Request(1, SCOPE, basePolicy(BASE_DURATION, null),
                Instant.parse("9999-12-31T23:59:59Z"), null, List.of(quarter)), INVALID_TIMING);
        rejects(request(fractional, START.plusNanos(1), quarter), INVALID_TIMING);
    }

    @Test
    void keepsTheBaseWhenNoGrantAppliesAndDoesNotCreateADurationForOtherTimingModes() {
        var expired = new Grant(1, id(10), 1, SCOPE, EXTRA_TIME_100, START.minusSeconds(1), START);
        var future = new Grant(1, id(11), 1, SCOPE, EXTRA_TIME_100, START.plusSeconds(1), null);
        var base = basePolicy(BASE_DURATION, null);
        var untimed = basePolicy(null, null);
        var deadlineOnly = basePolicy(null, START.plusSeconds(60));

        for (var policy : List.of(base, untimed, deadlineOnly)) {
            var unchanged = resolver.resolve(request(policy, null, expired, future));
            assertThat(unchanged.timing()).isEqualTo(policy.policy().timing());
            assertThat(unchanged.applied()).isEmpty();
            assertThat(resolver.resolve(request(policy, null))).isEqualTo(unchanged);
        }

        var active = grant(12, EXTRA_TIME_25);
        assertThat(resolver.resolve(request(base, null, expired, future, active)).applied().orElseThrow().code())
                .isEqualTo(EXTRA_TIME_25);
        rejects(request(untimed, null, active), UNSUPPORTED_TIMING);
        rejects(request(untimed, START.plusSeconds(60), active), UNSUPPORTED_TIMING);
        rejects(request(deadlineOnly, null, active), UNSUPPORTED_TIMING);
        rejects(request(untimed, START), CLOSED_WINDOW);
    }

    @Test
    void rejectsMismatchedScopesConflictingFactsAndUnknownInputsWithoutLeakingIdentifiers() {
        var base = basePolicy(BASE_DURATION, null);
        var original = grant(10, EXTRA_TIME_25);
        var otherScopes = List.of(
                new Scope(id(9), id(2), id(3), id(4)),
                new Scope(id(1), id(9), id(3), id(4)),
                new Scope(id(1), id(2), id(9), id(4)),
                new Scope(id(1), id(2), id(3), id(9)));
        for (var wrong : otherScopes) {
            var foreign = new Grant(1, id(11), 1, wrong, EXTRA_TIME_100, START, null);
            rejects(request(base, null, original, foreign), SCOPE_MISMATCH);
            assertThat(foreign.toString()).doesNotContain(id(11).toString(), id(9).toString());
        }
        rejects(new Request(1, otherScopes.get(2), base, START, null, List.of()), SCOPE_MISMATCH);
        rejects(request(base, null, original, grant(10, EXTRA_TIME_100)), CONFLICTING_GRANT);
        rejects(new Request(2, SCOPE, base, START, null, List.of()), UNSUPPORTED_VERSION);
        rejects(request(base, null, new Grant(2, id(11), 1, SCOPE, EXTRA_TIME_100, START, null)), UNSUPPORTED_VERSION);
        rejects(request(base, null, new Grant(1, id(11), 1, SCOPE, null, START, null)), INVALID_INPUT);
        rejects(request(base, null, new Grant(1, id(11), 1, SCOPE, EXTRA_TIME_100, START, START)), INVALID_TIMING);
        assertThat(metrics.find("attempt.accommodation.overlay.resolutions")
                .tags("version", "1", "outcome", "scope_mismatch").counter().count()).isEqualTo(5);
    }

    @Test
    void validatesTheTrustedPolicyEvidenceBeforeUsingIt() {
        var base = basePolicy(BASE_DURATION, null);
        var forged = new PolicyResolution(base.resolverVersion(), base.canonicalVersion(), base.hashAlgorithm(),
                base.preset(), basePolicy(Duration.ofHours(1), null).policy(), base.provenance(),
                base.canonicalJson(), base.hash());
        rejects(request(forged, null, grant(10, EXTRA_TIME_100)), INVALID_BASE_POLICY);
    }

    private void rejects(Request request, AccommodationOverlayException.Reason reason) {
        assertThatThrownBy(() -> resolver.resolve(request))
                .isInstanceOfSatisfying(AccommodationOverlayException.class, failure -> {
                    assertThat(failure.reason()).isEqualTo(reason);
                    assertThat(failure).hasMessage("Accommodation overlay rejected: " + reason).hasNoCause();
                });
    }

    private PolicyResolution basePolicy(Duration duration, Instant close) {
        var timing = duration == null && close == null
                ? new TimingPolicy(TimingMode.NONE) : new TimingPolicy(TimingMode.TOTAL_ATTEMPT, duration, close);
        return policyWithTiming(timing);
    }

    private PolicyResolution policyWithTiming(TimingPolicy timing) {
        var content = new ContentPolicy(SCOPE.quizRevisionId(), 1, FormMode.PRECOMPUTED,
                SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED);
        List<SourceOverrides> overrides = List.of();
        if (timing.mode() != TimingMode.NONE) {
            var allowed = new AllowedChoices(Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(),
                    Set.of(timing));
            overrides = List.of(new SourceOverrides(OverrideSource.AUTHOR, 1, allowed, List.of(new TimingChoice(timing))));
        }
        return baseResolver.resolve(new PolicyResolutionRequest(1, 1, "SHA-256", BuiltInPracticePreset.REFERENCE,
                content, overrides));
    }

    private void captureTiming(TimingPolicy timing, AttemptTimingRepository repository) {
        var started = LifecycleState.initial(id(20), START).advance(new AttemptLifecycle.State(
                AttemptLifecycle.VERSION, AttemptLifecycle.Execution.IN_PROGRESS,
                AttemptLifecycle.AnswerCollection.NOT_STARTED), START);
        var snapshot = new PolicySnapshot(id(21), policyWithTiming(timing));
        new AttemptTimingServiceImpl(repository, metrics).capture(snapshot, started);
    }

    private static Grant grant(int id, Code code) {
        return new Grant(1, id(id), 1, SCOPE, code, START, null);
    }

    private static Request request(PolicyResolution base, Instant close, Grant... grants) {
        return new Request(1, SCOPE, base, START, close, List.of(grants));
    }

    private static UUID id(int suffix) {
        return new UUID(0, suffix);
    }
}
