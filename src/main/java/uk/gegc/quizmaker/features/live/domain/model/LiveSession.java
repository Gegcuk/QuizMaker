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

    public enum Mode { INDIVIDUAL }

    public enum StandingsPolicy { CONTINUOUS, END_OF_ROUND, END_OF_SESSION, HOST_RELEASE, NEVER }

    public record Settings(int capacity, int roundSeconds, StandingsPolicy standingsPolicy) {
        public Settings(int capacity, int roundSeconds) {
            this(capacity, roundSeconds, StandingsPolicy.CONTINUOUS);
        }

        public static final Settings DEFAULT = new Settings(100, 30);
        public static final int VERSION = 1;

        public Settings {
            if (capacity < 2 || capacity > 500 || roundSeconds < 5 || roundSeconds > 300 || standingsPolicy == null) {
                throw new LiveSessionException(INVALID);
            }
        }

        public Mode mode() { return Mode.INDIVIDUAL; }
    }
}
