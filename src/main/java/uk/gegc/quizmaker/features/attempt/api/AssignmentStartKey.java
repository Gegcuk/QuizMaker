package uk.gegc.quizmaker.features.attempt.api;

import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Key;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.INVALID_INPUT;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.require;

final class AssignmentStartKey {
    private AssignmentStartKey() { }

    static Key parse(String[] keys) {
        require(keys != null && keys.length == 1 && keys[0].length() == 36, INVALID_INPUT);
        try {
            var uuid = UUID.fromString(keys[0]);
            require(uuid.toString().equalsIgnoreCase(keys[0]), INVALID_INPUT);
            return Key.from(uuid.toString());
        } catch (IllegalArgumentException invalid) {
            throw new AttemptStartException(INVALID_INPUT);
        }
    }
}
