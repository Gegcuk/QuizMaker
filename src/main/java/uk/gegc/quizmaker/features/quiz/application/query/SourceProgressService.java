package uk.gegc.quizmaker.features.quiz.application.query;

import uk.gegc.quizmaker.features.quiz.api.dto.QuizGenerationStatus;

import java.util.UUID;

/**
 * Internal reads for the current authenticated owner. Resource IDs come from the
 * corresponding workflow. Do not infer a related job from an offer or transcript ID.
 */
public interface SourceProgressService {
    SourceProgress.Fetch fetch(UUID fetchId);
    SourceProgress.Recording recording(UUID recordingId);

    /** Project an already authorized single or paged status from QuizQueryService without rereading the job. */
    SourceProgress.Generation generation(QuizGenerationStatus authorizedJob);

    enum Failure { INVALID_ID, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, UNAVAILABLE }

    final class ReadFailure extends RuntimeException {
        private final Failure reason;

        public ReadFailure(Failure reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Failure reason() { return reason; }
    }
}
