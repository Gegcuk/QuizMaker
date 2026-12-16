package uk.gegc.quizmaker.features.attempt.application.impl;

import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.*;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.OptionOrderException;
import uk.gegc.quizmaker.features.attempt.domain.model.snapshot.PolicySnapshotException;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionCommandException;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException;
import uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;

import static uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.Reason.*;

final class AttemptReadFailures {
    private AttemptReadFailures() { }

    static AttemptDeliveryException translate(RuntimeException failure) {
        AttemptTransactionException.preserve(failure);
        if (failure instanceof uk.gegc.quizmaker.features.attempt.domain.model.form.BranchingException branch)
            return new AttemptDeliveryException(switch (branch.reason()) {
                case DENIED -> NOT_FOUND;
                case UNSUPPORTED -> UNSUPPORTED;
                case RETRYABLE, UNAVAILABLE, UNKNOWN_OUTCOME -> UNAVAILABLE;
                default -> CORRUPT;
            });
        if (failure instanceof AttemptDeliveryException delivery) return new AttemptDeliveryException(delivery.reason());
        if (failure instanceof SectionCommandException section) return new AttemptDeliveryException(switch (section.reason()) {
            case NOT_FOUND -> NOT_FOUND;
            case UNAUTHENTICATED -> UNAUTHENTICATED;
            case UNSUPPORTED -> UNSUPPORTED;
            case IN_PROGRESS -> BUSY;
            case UNAVAILABLE, RETRYABLE, UNKNOWN_OUTCOME -> UNAVAILABLE;
            case INACTIVE, EXPIRED -> INACTIVE;
            default -> CORRUPT;
        });
        if (failure instanceof CaseContentException content) return new AttemptDeliveryException(switch (content.reason()) {
            case PERSISTENCE_UNAVAILABLE, UNKNOWN_OUTCOME -> UNAVAILABLE;
            default -> CORRUPT;
        });
        if (failure instanceof ResultReleaseException result && result.reason() == ResultReleaseException.Reason.RETRYABLE)
            return new AttemptDeliveryException(UNAVAILABLE);
        if (failure instanceof AttemptAccessException denied) return new AttemptDeliveryException(switch (denied.reason()) {
            case UNAUTHENTICATED -> UNAUTHENTICATED;
            case DENIED -> NOT_FOUND;
            case IN_PROGRESS -> BUSY;
            case RETRYABLE, UNAVAILABLE -> UNAVAILABLE;
        });
        if (failure instanceof uk.gegc.quizmaker.features.attempt.domain.model.subject.SubjectResolutionException subject)
            return new AttemptDeliveryException(switch (subject.reason()) {
                case UNAUTHENTICATED -> UNAUTHENTICATED;
                case UNAVAILABLE -> UNAVAILABLE;
                default -> NOT_FOUND;
            });
        if (failure instanceof uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTimingException timed)
            return new AttemptDeliveryException(switch (timed.reason()) {
                case UNAVAILABLE -> UNAVAILABLE; case UNSUPPORTED -> UNSUPPORTED; case CLOSED -> INACTIVE;
                default -> CORRUPT;
            });
        if (failure instanceof ResponseAcceptanceException feedback)
            return new AttemptDeliveryException(feedback.reason() == ResponseAcceptanceException.Reason.UNSUPPORTED
                    ? UNSUPPORTED : CORRUPT);
        if (failure instanceof PolicySnapshotException snapshot) return new AttemptDeliveryException(switch (snapshot.reason()) {
            case PERSISTENCE_UNAVAILABLE -> UNAVAILABLE;
            case UNSUPPORTED_VERSION, UNSUPPORTED_HASH_ALGORITHM -> UNSUPPORTED;
            default -> CORRUPT;
        });
        if (failure instanceof ContractResolutionException contract) return new AttemptDeliveryException(
                contract.reason() == ContractResolutionException.Reason.PERSISTENCE_UNAVAILABLE ? UNAVAILABLE : UNSUPPORTED);
        if (failure instanceof FixedFormException form && form.reason() == FixedFormException.Reason.PERSISTENCE_UNAVAILABLE
                || failure instanceof OptionOrderException order && order.reason() == OptionOrderException.Reason.PERSISTENCE_UNAVAILABLE)
            return new AttemptDeliveryException(UNAVAILABLE);
        if (failure instanceof DataAccessException || failure instanceof TransactionException || failure instanceof DatabaseConflictException) {
            var conflict = DatabaseConflictException.from(failure);
            return new AttemptDeliveryException(conflict.isPresent()
                    && conflict.get().kind() == DatabaseConflictException.Kind.LOCK_TIMEOUT ? BUSY : UNAVAILABLE);
        }
        return new AttemptDeliveryException(CORRUPT);
    }
}
