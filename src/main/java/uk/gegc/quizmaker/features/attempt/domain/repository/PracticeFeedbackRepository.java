package uk.gegc.quizmaker.features.attempt.domain.repository;

import java.util.*;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;

/** Only inside the authorized caller's lifecycle lock. Acceptance remains authoritative. */
public interface PracticeFeedbackRepository {
    boolean personal(UUID attemptId, UUID revisionId);
    boolean recordedHint(UUID attemptId, UUID itemId, UUID commandId);
    Set<UUID> hintedItems(UUID attemptId);
    void insert(Grade grade);
    List<Accepted> accepted(UUID attemptId, Set<UUID> itemIds);

    record Grade(UUID responseId, UUID policyId, ContractVersion scoring, int earned) {
        @Override public String toString() { return "PracticeGrade[redacted]"; }
    }
    record Accepted(UUID id, UUID commandId, UUID formId, UUID itemId, UUID questionId,
                    ContractVersion response, Grade grade) { }
}
