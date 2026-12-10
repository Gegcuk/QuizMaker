package uk.gegc.quizmaker.features.live.application;

import java.time.Instant;
import java.util.UUID;
import uk.gegc.quizmaker.features.live.domain.model.LiveEventHoldReason;

/** Installation operator commands for a hold on one Live session's raw events. */
public interface LiveEventHoldService {
    /** The placement command ID becomes the hold ID. Keep command IDs and input stable on retry. */
    void place(UUID sessionId, UUID commandId, LiveEventHoldReason reason, Instant endsAt);

    void renew(UUID sessionId, UUID commandId, UUID holdId, Instant endsAt);

    void release(UUID sessionId, UUID commandId, UUID holdId);
}
