package uk.gegc.quizmaker.features.learning.application;

import uk.gegc.quizmaker.features.learning.domain.model.LearningHistorySelection.Mode;
import uk.gegc.quizmaker.features.learning.domain.model.LearningSession;

import java.util.UUID;

/** Recheck the disclosure authority for a saved selection without selecting from current history again. */
public interface LearningHistoryAccess {
    void requireAccess(LearningSession session, UUID formId, Mode mode, Integer resultCount);
}
