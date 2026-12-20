package uk.gegc.quizmaker.features.attempt.application;

import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Context;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubject;
import uk.gegc.quizmaker.features.quiz.application.CompletionActivityPublicationService.Publication;
import uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService.PublishedRevision;

import java.time.Instant;
import java.util.UUID;

public interface AssignedCompletionActivityService {
    record Preview(Publication publication, String title, Instant closesAt, UUID noticeId, String notice) {
        @Override public String toString() { return "AssignedCompletionActivityPreview[redacted]"; }
    }
    record Launch(Context assignment, PublishedRevision source, Publication publication) { }

    Preview preview(Reference reference, UUID activityId);

    /** Called by the canonical writer inside the start receipt transaction. */
    Launch lockForStart(Reference reference, UUID activityId, AttemptSubject subject);

    boolean enabled();
}
