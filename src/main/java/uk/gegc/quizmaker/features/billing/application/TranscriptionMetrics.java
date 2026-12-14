package uk.gegc.quizmaker.features.billing.application;

import org.springframework.lang.Nullable;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Result;

import java.time.Duration;

/**
 * Synchronous observations from the recording stage. Emit committed facts after commit.
 * The producer identifies known replays. Observations can be lost or repeated and never
 * authorize work, establish delivery or replace a ledger receipt.
 */
public interface TranscriptionMetrics {

    enum Occurrence { FIRST, REPLAY }

    enum Attempt { INITIAL, PLATFORM_RETRY }

    enum StageOutcome { DELIVERED, CANCELLED, DEFINITIVE_FAILURE }

    enum BillingOutcome { INSUFFICIENT_FUNDS, EXPIRED, RESERVED, PENDING, UNKNOWN, RELEASED }

    /** One attempt's elapsed time and optional provider-reported usage, independent of the user price. */
    void provider(Occurrence occurrence, Attempt attempt, Result result, Duration elapsed,
                  @Nullable Long reportedProviderTokens);

    /** Elapsed time from the original execution start, including waits and retries. */
    void stageFinished(Occurrence occurrence, StageOutcome outcome, Duration elapsed);

    /** Observe the stored offer once it is available to the owner. */
    void offered(Occurrence occurrence, TranscriptionQuote quote);

    /** An outcome without a committed debit, including an unresolved settlement. */
    void billing(Occurrence occurrence, BillingOutcome outcome);

    /** Only the ledger's committed debit supplies this amount. */
    void settled(Occurrence occurrence, long committedBillingTokens);
}
