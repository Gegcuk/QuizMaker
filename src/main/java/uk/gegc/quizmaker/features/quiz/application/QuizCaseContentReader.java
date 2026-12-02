package uk.gegc.quizmaker.features.quiz.application;

import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.Binding;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.ReadScope;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.Snapshot;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Internal lookup for a caller that has already authorized each exact case in the revision. */
public interface QuizCaseContentReader {
    /** Resolves the complete requested set, or fails closed. Keep transport-supplied values out of the scope. */
    Map<Binding, Snapshot> read(ReadScope verifiedScope, Set<Binding> authorizedBindings);

    /** Verifies exact captured case bindings before delivery is recorded, without loading passages. */
    void requireAvailable(ReadScope verifiedScope, Set<UUID> authorizedCaseIds);
}
