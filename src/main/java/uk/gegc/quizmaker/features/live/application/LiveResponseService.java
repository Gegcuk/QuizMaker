package uk.gegc.quizmaker.features.live.application;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.UUID;

public interface LiveResponseService {
    String HTTP_ENABLED = "quizmaker.live.response.enabled";
    int MAX_REQUEST_BYTES = 65_536 + 1024;

    Acknowledgement submit(UUID sessionId, Command command, String credential);

    record Command(UUID commandId, int roundNumber, long expectedRoundVersion, UUID itemId, JsonNode response) {
        @Override public String toString() { return "LiveResponseCommand[redacted]"; }
    }

    record Acknowledgement(UUID responseId, int roundNumber, long roundVersion, UUID itemId, Instant receivedAt) { }
}
