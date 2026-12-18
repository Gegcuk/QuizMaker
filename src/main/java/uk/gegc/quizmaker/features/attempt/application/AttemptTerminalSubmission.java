package uk.gegc.quizmaker.features.attempt.application;

import java.util.UUID;
import java.time.Instant;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;

/**
 * Trusted internal terminal writer, never a participant authorization boundary. Caller must
 * authorize the subject/scope, hold the root lock, validate its command and own a receipt transaction.
 * Completion scopes come from the real server writer, never HTTP. System expiry additionally
 * proves captured subject/scope bindings and the authoritative deadline under the same root lock.
 */
public interface AttemptTerminalSubmission {
    CommandReceipt.Acknowledgement finish(AttemptReadFactsService.Facts facts, long expectedVersion,
                                         UUID commandId, SubmissionResponseFinalizer.Prepared responses);

    /** Caller owns the system receipt and proves the saved overall deadline under the root lock. */
    CommandReceipt.Acknowledgement expire(AttemptReadFactsService.Facts facts, long expectedVersion,
            UUID commandId, SubmissionResponseFinalizer.Prepared responses, Instant deadline);

    /** The section caller proves the locked layout and chooses one consistent submission instant. */
    CommandReceipt.Acknowledgement finishSectioned(AttemptAccessService.Access access, StructuredFormLayout layout,
            UUID commandId, SubmissionResponseFinalizer.Prepared responses, Instant submittedAt, boolean expiry);
}
