package uk.gegc.quizmaker.features.learning.application;

import uk.gegc.quizmaker.features.learning.domain.model.LearningHistorySelection;
import uk.gegc.quizmaker.features.learning.domain.model.LearningHistorySelection.*;
import uk.gegc.quizmaker.features.learning.domain.model.LearningSession.Source;
import java.util.List;
import java.util.UUID;

/** Internal self-scoped online read. Does not activate new public session modes. */
public interface LearningHistorySelectionService {
    LearningHistorySelection select(Select request);
    CapturedSelection selectForSession(Select request);

    record CapturedSelection(LearningHistorySelection selection, List<UUID> resultIds) {
        public CapturedSelection { resultIds = List.copyOf(resultIds); }
        @Override public String toString() { return "CapturedLearningHistory[redacted]"; }
    }

    record Select(int version, Source source, Mode mode, int limit, Cursor after) {
        @Override public String toString() { return "SelectLearningHistory[redacted]"; }
    }
}
