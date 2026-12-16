package uk.gegc.quizmaker.features.attempt.application;

import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;

public interface PracticeHintService {
    Result request(Command command);

    record Command(UUID attemptId, UUID formItemId, long expectedStateVersion, CommandReceipt.Key key) {
        @Override public String toString() { return "PracticeHintCommand"; }
    }

    record Result(UUID attemptId, UUID formItemId, long stateVersion, boolean replayed, String hint) {
        @Override public String toString() { return "PracticeHintResult"; }
    }
}
