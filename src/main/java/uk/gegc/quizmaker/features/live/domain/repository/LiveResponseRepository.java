package uk.gegc.quizmaker.features.live.domain.repository;

import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.live.application.LiveResponseService.Acknowledgement;
import uk.gegc.quizmaker.features.question.domain.model.contract.QuestionContractBinding;

public interface LiveResponseRepository {
    Optional<Receipt> receipt(UUID sessionId, UUID membershipId, UUID commandId);
    boolean hasResponse(UUID sessionId, UUID membershipId, int roundNumber);
    void append(UUID sessionId, UUID membershipId, UUID commandId, Receipt receipt,
                QuestionContractBinding binding, String normalizedResponse);

    record Receipt(String commandHash, Acknowledgement acknowledgement) { }
}
