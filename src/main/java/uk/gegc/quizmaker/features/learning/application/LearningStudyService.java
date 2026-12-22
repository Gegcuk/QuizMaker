package uk.gegc.quizmaker.features.learning.application;

import uk.gegc.quizmaker.features.learning.domain.model.LearningSession.Source;
import uk.gegc.quizmaker.features.learning.domain.model.LearningReview;
import uk.gegc.quizmaker.features.learning.domain.model.LearningHistorySelection;
import java.util.List;
import java.util.UUID;

/** Authenticated online study commands. Server time, source access and quiz-local cycles are authoritative. */
public interface LearningStudyService {
    record Enroll(UUID commandId, Source source, List<UUID> questions) { }
    record Start(UUID commandId, Source source, int limit, LearningReview.Mode mode, UUID questionRevisionId,
                 UUID setId, Source selectedPublication, LearningHistorySelection.Mode historySelection) {
        public Start(UUID commandId, Source source, int limit, LearningReview.Mode mode, UUID questionRevisionId) {
            this(commandId, source, limit, mode, questionRevisionId, null, null, null);
        }

        public Start(UUID commandId, Source source, int limit) {
            this(commandId, source, limit, LearningReview.Mode.DUE, null);
        }
    }
    record EnrolledItem(UUID questionRevisionId, UUID cycleId, long cycleVersion) { }
    record Enrollment(Source source, List<EnrolledItem> items) {
        public Enrollment { items = List.copyOf(items); }
    }

    Enrollment enroll(Enroll command);
    LearningFormService.View start(Start command);
    LearningFormService.View resume(UUID sessionId);
    LearningReview.Acknowledgement respond(LearningReview.Command command);
}
