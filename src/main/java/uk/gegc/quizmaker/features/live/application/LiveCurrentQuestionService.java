package uk.gegc.quizmaker.features.live.application;

import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;

import java.util.UUID;

public interface LiveCurrentQuestionService {
    Question read(UUID sessionId, long roundVersion, UUID itemId, String credential);

    enum Format { TRUE_FALSE, MCQ_SINGLE, MCQ_MULTI, FILL_GAP, OPEN, COMPLIANCE }

    record Question(int roundNumber, long roundVersion, UUID itemId, Format type,
                    String questionText, ParticipantContent content) {
        @Override public String toString() { return "LiveCurrentQuestion[redacted]"; }
    }
}
