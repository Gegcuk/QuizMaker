package uk.gegc.quizmaker.features.attempt.domain.repository;

import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubject;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectLookup;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.GuestAttemptSubject;

import java.util.UUID;

public interface AttemptSubjectRepository {
    AttemptSubject bindOrReplay(UUID trustedUserId, AttemptSubject subject);

    /** The caller holds the verified START grant's root lock in a READ COMMITTED transaction. */
    GuestBindResult bindOrReplay(GuestAttemptSubject verifiedGuest);

    AttemptSubjectLookup read(UUID attemptId);

    record GuestBindResult(GuestAttemptSubject subject, boolean replayed) { }
}
