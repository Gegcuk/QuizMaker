package uk.gegc.quizmaker.features.attempt.application;

import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Key;
import uk.gegc.quizmaker.features.quiz.application.CompletionActivityPublicationService.Publication;

import java.util.UUID;

public interface CompletionActivityStartService {
    record Preview(Publication publication, UUID noticeId, String notice) { }

    record Command(UUID quizId, UUID publicationId, UUID noticeId, int noticeVersion, Key key) {
        @Override public String toString() { return "CompletionActivityStartCommand[redacted]"; }
    }

    Preview preview(UUID quizId, UUID publicationId);
    AttemptStartService.Result start(Command command);
}
