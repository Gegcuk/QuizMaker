package uk.gegc.quizmaker.features.question.application;

import java.util.UUID;

public interface QuestionCopyService {
    void grant(Scope scope, UUID recipientId, UUID commandId);

    void revoke(Scope scope, UUID recipientId, UUID commandId);

    CopyReceipt copy(Scope scope, UUID commandId);

    record Scope(UUID quizId, UUID questionId) { }

    record CopyReceipt(UUID questionId, UUID sourceQuestionRevisionId) { }
}
