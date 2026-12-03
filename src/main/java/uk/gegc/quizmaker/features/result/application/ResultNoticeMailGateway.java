package uk.gegc.quizmaker.features.result.application;

import java.util.UUID;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.Outcome;

/** External provider port. A lookup miss must return UNKNOWN unless non-acceptance is proven. */
public interface ResultNoticeMailGateway {
    record Message(String address, String subject, String body) {
        @Override public String toString() { return "ResultNoticeMailMessage[redacted]"; }
    }

    /** Perform the provider handoff synchronously and within the adapter's bounded call deadline. */
    Outcome send(UUID claimId, Message message);
    /**
     * A definitive non-acceptance must also exclude a concurrent or late handoff of this claim.
     * Provider timeouts, lookup misses and ambiguous outcomes remain UNKNOWN.
     */
    Outcome reconcile(UUID claimId);
}
