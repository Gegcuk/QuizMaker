package uk.gegc.quizmaker.features.attempt.domain.model.subject;

import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Subject;

import java.time.Instant;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectException.Reason.INVALID_SUBJECT;
import static uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectException.Reason.UNSUPPORTED_VERSION;

/** Retained identity and admission facts, with no user ID or credential authority. */
public record GuestAttemptSubject(UUID attemptId, int schemaVersion, Subject guest, UUID entryId,
                                  Resource resource, Instant admissionExpiresAt) {
    public GuestAttemptSubject {
        if (schemaVersion != 1) throw new AttemptSubjectException(UNSUPPORTED_VERSION);
        if (attemptId == null || guest == null || entryId == null || resource == null || admissionExpiresAt == null) {
            throw new AttemptSubjectException(INVALID_SUBJECT);
        }
    }

    @Override public String toString() {
        return "GuestAttemptSubject[redacted]";
    }
}
