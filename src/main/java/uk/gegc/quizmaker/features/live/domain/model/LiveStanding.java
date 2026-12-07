package uk.gegc.quizmaker.features.live.domain.model;

/** Version 1's privacy-minimal standings row, also used for retained manual publications. */
public record LiveStanding(int rank, String pseudonym, int points, long tieTimeMicros) {
    public LiveStanding {
        if (rank < 1 || rank > 500 || pseudonym == null || !pseudonym.matches("Player [0-9a-f]{20}")
                || points < 0 || tieTimeMicros < 0) {
            throw new LiveStandingsException(LiveStandingsException.Reason.UNAVAILABLE);
        }
    }
}
