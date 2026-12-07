package uk.gegc.quizmaker.features.live.domain.model;

import uk.gegc.quizmaker.features.question.domain.model.contract.ContractScore;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static uk.gegc.quizmaker.features.live.domain.model.LiveRoundScoringException.Reason.INVALID_EVIDENCE;
import static uk.gegc.quizmaker.features.live.domain.model.LiveRoundScoringException.Reason.UNSUPPORTED_VERSION;

/** Provisional evidence tied to an immutable accepted response. Time values use exact microseconds. */
public record LiveRoundScore(UUID responseId, int algorithmVersion, int configurationVersion,
                             ContractVersion scoringContract, int earnedPoints, int possiblePoints,
                             long fullWindowMicros, long tieMicros) {
    public static final int V1 = 1;

    public LiveRoundScore {
        if (algorithmVersion != V1 || configurationVersion != LiveSession.Settings.VERSION) {
            throw new LiveRoundScoringException(UNSUPPORTED_VERSION);
        }
        if (responseId == null || scoringContract == null || possiblePoints != 1 || earnedPoints < 0 || earnedPoints > 1
                || fullWindowMicros <= 0 || tieMicros < 0 || tieMicros > fullWindowMicros
                || (earnedPoints == 0 && tieMicros != fullWindowMicros)
                || (earnedPoints == 1 && tieMicros == fullWindowMicros)) {
            throw new LiveRoundScoringException(INVALID_EVIDENCE);
        }
    }

    public static LiveRoundScore v1(UUID responseId, int configurationVersion, ContractVersion scoringContract,
                                    ContractScore points, OpeningWindow window, Instant receivedAt) {
        if (points.possible().compareTo(BigDecimal.ONE) != 0
                || (points.earned().compareTo(BigDecimal.ONE) != 0 && points.earned().signum() != 0)) {
            throw new LiveRoundScoringException(UNSUPPORTED_VERSION);
        }
        long elapsedMicros = window.elapsedAtReceipt(receivedAt);
        long fullWindowMicros = window.fullDurationMicros();
        boolean correct = points.earned().signum() > 0;
        return new LiveRoundScore(responseId, V1, configurationVersion, scoringContract, correct ? 1 : 0, 1,
                fullWindowMicros, correct ? elapsedMicros : fullWindowMicros);
    }

    /** The window fixed when the round opened. Its full duration also applies to eligible unanswered rounds. */
    public record OpeningWindow(Instant openedAt, Instant deadline) {
        public OpeningWindow {
            if (openedAt == null || deadline == null || !deadline.isAfter(openedAt)
                    || Duration.between(openedAt, deadline).compareTo(Duration.ofSeconds(300)) > 0
                    || !hasMicrosecondPrecision(openedAt) || !hasMicrosecondPrecision(deadline)) {
                throw new LiveRoundScoringException(INVALID_EVIDENCE);
            }
        }

        public long fullDurationMicros() {
            return microsBetween(openedAt, deadline);
        }

        long elapsedAtReceipt(Instant receivedAt) {
            if (receivedAt == null || receivedAt.isBefore(openedAt) || !receivedAt.isBefore(deadline)
                    || !hasMicrosecondPrecision(receivedAt)) {
                throw new LiveRoundScoringException(INVALID_EVIDENCE);
            }
            return microsBetween(openedAt, receivedAt);
        }

        private static boolean hasMicrosecondPrecision(Instant time) {
            return time.getNano() % 1_000 == 0;
        }

        private static long microsBetween(Instant start, Instant end) {
            return Duration.between(start, end).toNanos() / 1_000;
        }
    }
}
