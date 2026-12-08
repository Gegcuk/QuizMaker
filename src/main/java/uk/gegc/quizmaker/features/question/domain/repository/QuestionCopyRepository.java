package uk.gegc.quizmaker.features.question.domain.repository;

import uk.gegc.quizmaker.features.question.application.QuestionCopyService.CopyReceipt;
import uk.gegc.quizmaker.features.question.application.QuestionCopyService.Scope;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface QuestionCopyRepository {
    boolean lockMembership(Scope scope);

    boolean isEditableDraft(UUID quizId);

    Optional<String> lockActiveUsername(UUID userId);

    boolean activeGrant(Scope scope, UUID ownerId, UUID recipientId);

    void setGrant(Scope scope, UUID ownerId, UUID recipientId, boolean active);

    SourceContent sourceContent(UUID questionId);

    CopyReceipt insertCopy(Command command, Instant now);

    Optional<CommandReceipt> publishedCommandReceipt(Command command);

    CommandReceipt reserve(Command command, Instant now);

    void complete(Command command, CopyReceipt copy);

    enum Operation { GRANT, REVOKE, COPY }

    record Command(UUID actorId, UUID commandId, Scope scope, UUID recipientId, Operation operation) { }

    record SourceContent(String type, String json, UUID attachmentId, String attachmentUrl) {
        @Override public String toString() { return "SourceContent[redacted]"; }
    }

    record CommandReceipt(Command command, boolean completed, CopyReceipt copy) { }
}
