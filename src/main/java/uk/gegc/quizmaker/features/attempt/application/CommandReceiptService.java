package uk.gegc.quizmaker.features.attempt.application;

import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.*;

import java.util.UUID;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * Dark authenticated commands only; no current route is wired here. Consuming handlers resolve
 * identity and current permission/ownership/visibility before EVERY lookup, including replay.
 * The callbacks must use the same database/transaction manager, never REQUIRES_NEW, external I/O,
 * autonomous commits or after-commit business writes. #600/#543/#529 own actual handler composition.
 *
 * <p>V2 composition requires actual READ_COMMITTED; standalone owners set it explicitly.
 * See {@link uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions}
 * for ownership, rejection and JPA caller obligations. Legacy contracts are separate.
 */
public interface CommandReceiptService {
    /**
     * REQUIRED READ_COMMITTED transaction: authorize, reserve, execute once, persist acknowledgement together.
     * Returned is not committed when joining an outer transaction. Publish success only after
     * its commit. Unknown commit outcome requires a fresh call with EXACTLY the same request.
     * No automatic retry/takeover. Concurrent duplicates wait on MySQL; timeout is IN_PROGRESS,
     * deadlock is RETRYABLE, connection/commit uncertainty is UNKNOWN_OUTCOME.
     * Business denials use bounded ReceiptException reasons; unexpected callback errors are sanitized.
     * Runtime failures in transaction completion (including after-commit observers) are UNKNOWN_OUTCOME.
     * Synchronizations registered by the time this call exits are protected before Spring logs them,
     * including on later outer completion. Synchronizations the outer owner registers after return
     * and global transaction-manager listeners remain outside this local diagnostic boundary.
     */
    Result execute(Request request, Authorization authorization, Work work);

    /**
     * Applies a command-specific read-only check to a committed receipt after authorization,
     * identity, context and expiry checks, inside the same transaction and before returning replay.
     */
    Result execute(Request request, Authorization authorization, Work work, ReplayCheck replayCheck);

    /** A fresh command may defer during admission or the tentative JDBC work. Either path
     * rolls back its changes, including any receipt and guards. Authorization must serialize
     * competing attempts for the same operation and scope before inspecting the key.
     * Work may use transaction-scoped readers that clean up on rollback. It must not flush
     * JPA mutations or register effects that can survive a savepoint rollback. */
    Optional<Result> executeIf(Request request, Authorization authorization, BooleanSupplier ready,
            ConditionalWork work, ReplayCheck replayCheck);

    @FunctionalInterface interface Authorization { void check(); }
    @FunctionalInterface interface Work { Acknowledgement execute(UUID commandId); }
    @FunctionalInterface interface ConditionalWork { Optional<Acknowledgement> execute(UUID commandId); }
    @FunctionalInterface interface ReplayCheck { void check(Stored receipt); }

    /**
     * D08 primitive for #699, NOT a scheduler or a hold/erasure authorization service. Requires an
     * existing writable READ_COMMITTED transaction in which the caller has locked/verified purpose, current cleanup authority
     * and absence of holds. Unknown classification/hold state must never call this method.
     * Checks authoritative terminal state/version and terminal+30d; deletes at most limit receipts,
     * never attempt/answer/result/trace facts. After deletion the retry guarantee has ended; consumer
     * natural uniqueness remains mandatory. No fabricated legacy receipts or age-based history purge.
     */
    int purgeExpired(UUID attemptId, long expectedStateVersion, int limit);
}
