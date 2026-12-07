package uk.gegc.quizmaker.features.live.domain.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundScore.OpeningWindow;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractScore;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static uk.gegc.quizmaker.features.live.domain.model.LiveRoundScoringException.Reason.INVALID_EVIDENCE;
import static uk.gegc.quizmaker.features.live.domain.model.LiveRoundScoringException.Reason.UNSUPPORTED_VERSION;

class LiveRoundScoreTest {
    private static final Instant OPENED = Instant.parse("2026-12-07T15:00:00.123456Z");
    private static final OpeningWindow WINDOW = new OpeningWindow(OPENED, OPENED.plusSeconds(30));
    private static final UUID RESPONSE = UUID.fromString("9803e5e4-1d95-4265-a709-c260705281f9");
    private static final ContractVersion CONTRACT = new ContractVersion("test-scoring", 1);

    @ParameterizedTest
    @ValueSource(longs = {0, 1, 999, 1_000, 8_123_456, 29_999_999})
    void correctAnswersEarnOnePointAndUseExactElapsedTime(long elapsedMicros) {
        var score = score(BigDecimal.ONE, OPENED.plusNanos(elapsedMicros * 1_000));

        assertThat(score.earnedPoints()).isOne();
        assertThat(score.possiblePoints()).isOne();
        assertThat(score.tieMicros()).isEqualTo(elapsedMicros);
        assertThat(score.fullWindowMicros()).isEqualTo(30_000_000);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 3_000_000, 29_999_999})
    void incorrectAnswersUseTheSameFullWindowAsAnEligibleUnansweredRound(long elapsedMicros) {
        var score = score(BigDecimal.ZERO, OPENED.plusNanos(elapsedMicros * 1_000));

        assertThat(score.earnedPoints()).isZero();
        assertThat(score.tieMicros()).isEqualTo(WINDOW.fullDurationMicros()).isEqualTo(30_000_000);
    }

    @ParameterizedTest
    @ValueSource(longs = {-1_000, 1, 30_000_000_000L, 30_000_001_000L})
    void rejectsReceiptOutsideTheWindowOrWithoutStoredPrecision(long elapsedNanos) {
        assertThatThrownBy(() -> score(BigDecimal.ZERO, OPENED.plusNanos(elapsedNanos)))
                .isInstanceOfSatisfying(LiveRoundScoringException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(INVALID_EVIDENCE));
    }

    @Test void refusesAnUnsupportedPointsContractWithoutRounding() {
        var fractional = new ContractScore(new BigDecimal("0.5"), BigDecimal.ONE);

        assertThatThrownBy(() -> LiveRoundScore.v1(RESPONSE, 1, CONTRACT, fractional, WINDOW, OPENED))
                .isInstanceOfSatisfying(LiveRoundScoringException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(UNSUPPORTED_VERSION));
    }

    @ParameterizedTest
    @ValueSource(longs = {5_000_000, 300_000_000})
    void acceptsBothInclusiveV1WindowLimits(long windowMicros) {
        var stored = new LiveRoundScore(RESPONSE, 1, 1, CONTRACT, 0, 1, windowMicros, windowMicros);

        assertThat(stored.fullWindowMicros()).isEqualTo(windowMicros);
        assertThat(stored.tieMicros()).isEqualTo(windowMicros);
    }

    private static LiveRoundScore score(BigDecimal earned, Instant receivedAt) {
        return LiveRoundScore.v1(RESPONSE, 1, CONTRACT, new ContractScore(earned, BigDecimal.ONE), WINDOW, receivedAt);
    }
}
