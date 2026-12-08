package uk.gegc.quizmaker.features.live.domain.model;

import java.time.Instant;
import java.util.UUID;

import static uk.gegc.quizmaker.features.live.domain.model.LiveSessionException.Reason.INVALID;

public record LiveSession(UUID id, UUID hostId, UUID quizId, UUID revisionId, Settings settings,
                          long version, Instant createdAt, Instant startedAt) {
    public static final long CREATED_VERSION = 0;
    public static final long STARTED_VERSION = 1;

    public State state() {
        return startedAt == null ? State.CREATED : State.STARTED;
    }

    public enum State { CREATED, STARTED }

    public enum Mode { INDIVIDUAL, TEAM }

    public enum StandingsPolicy { CONTINUOUS, END_OF_ROUND, END_OF_SESSION, HOST_RELEASE, NEVER }

    public record Settings(int capacity, int roundSeconds, StandingsPolicy standingsPolicy, Integer teamCount) {
        public Settings(int capacity, int roundSeconds) {
            this(capacity, roundSeconds, StandingsPolicy.CONTINUOUS);
        }

        public Settings(int capacity, int roundSeconds, StandingsPolicy standingsPolicy) {
            this(capacity, roundSeconds, standingsPolicy, null);
        }

        public static Settings teams(int capacity, int roundSeconds) {
            return new Settings(capacity, roundSeconds, StandingsPolicy.CONTINUOUS, 2);
        }

        public static final Settings DEFAULT = new Settings(100, 30);
        public static final int VERSION = 1;

        public Settings {
            if (capacity < 2 || capacity > 500 || roundSeconds < 5 || roundSeconds > 300 || standingsPolicy == null
                    || (teamCount != null && (teamCount < 2 || teamCount > capacity))) {
                throw new LiveSessionException(INVALID);
            }
        }

        public Mode mode() { return teamCount == null ? Mode.INDIVIDUAL : Mode.TEAM; }
    }
}
