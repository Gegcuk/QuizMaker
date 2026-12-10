package uk.gegc.quizmaker.features.live.application;

import java.util.UUID;

/** A transport adapter must enforce current audience authorization and durably deduplicate event IDs. */
public interface LiveEventTransport {
    int CLAIM_LEASE_SECONDS = 30;

    /**
     * Acknowledge only after durable acceptance. Repeated or overlapping calls for the same ID must
     * acknowledge the same acceptance without delivering it again, including after adapter restart.
     * Return a failure result only when non-acceptance of that ID is known. Throw on an uncertain handoff.
     * The session is private routing metadata. Adapters must finish within the claim lease.
     */
    Result publish(UUID sessionId, Event event);

    enum Result { ACCEPTED, RETRYABLE_FAILURE, PERMANENT_FAILURE }

    enum Type { ROUND_STATE_CHANGED }

    record Event(UUID eventId, long sequence, int formatVersion, Type type) { }
}
