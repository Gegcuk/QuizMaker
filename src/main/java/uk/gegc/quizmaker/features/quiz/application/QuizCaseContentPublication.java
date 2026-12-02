package uk.gegc.quizmaker.features.quiz.application;

import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.Command;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.Receipt;

/** Authenticated, internal structured publication. The caller prepares the revision server-side. */
public interface QuizCaseContentPublication {
    /** The new revision ID is the stable publication identity; exact retries return its receipt. */
    Receipt publish(Command command);
}
