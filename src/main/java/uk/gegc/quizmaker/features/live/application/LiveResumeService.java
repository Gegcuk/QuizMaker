package uk.gegc.quizmaker.features.live.application;

import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress.Phase;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface LiveResumeService {
    String HTTP_ENABLED = "quizmaker.live.resume.enabled";
    int MAX_EVENTS = 64;

    Result participant(UUID sessionId, String grant, String cursor);

    Result host(UUID quizId, UUID sessionId, String cursor);

    enum Mode { SNAPSHOT, REPLAY }

    record Snapshot(int formatVersion, long roundVersion, Phase phase, Round round) { }

    /** Only participants receive their own answered flag. Only an open item can have an item ID. */
    record Round(int number, UUID openItemId, Instant openedAt, Instant deadline, Instant closedAt,
                 Boolean answered) { }

    record Cursor(String token, Instant expiresAt) {
        @Override public String toString() { return "Cursor[redacted]"; }
    }

    record Result(Mode mode, Snapshot snapshot, Cursor cursor, List<LiveEventTransport.Event> events) {
        public Result {
            events = List.copyOf(events);
        }

        @Override public String toString() { return "LiveResumeResult[" + mode + "]"; }
    }
}
