package uk.gegc.quizmaker.features.question.domain.repository;

import uk.gegc.quizmaker.features.question.domain.model.contract.QuestionContractBinding;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractScopeIntent;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Internal owner-scoped persistence port. The caller must already authorize publication/access. */
public interface QuestionContractBindingRepository {
    record Snapshot(Set<UUID> questionRevisionIds, Map<UUID, QuestionContractBinding> bindings) {
        public Snapshot {
            questionRevisionIds = Set.copyOf(questionRevisionIds);
            bindings = Map.copyOf(bindings);
        }
    }

    /** Immutable membership only: no binding-row locks before the ordered inserts. */
    Optional<Set<UUID>> findQuestionRevisionIds(UUID ownerId, UUID quizRevisionId);

    Map<UUID, Set<UUID>> findQuestionRevisionIds(UUID ownerId, Set<UUID> quizRevisionIds);

    /** Locks existing immutable question identities in canonical order for the whole transaction. */
    void lockQuestionRevisions(Set<UUID> questionRevisionIds, ContractScopeIntent intent);

    /**
     * Reads current binding rows, including a winner absent from an older transaction snapshot.
     * The declared transaction scope coordinates writers before this shared current read.
     */
    Optional<Snapshot> findForRevision(UUID ownerId, UUID quizRevisionId);

    /**
     * Non-locking metadata hint for an already owner-validated question set. A positive
     * result is provisional until shared identity protection and current revalidation.
     * Missing/stale data can only select the normal write path, never authorize replay.
     */
    Map<UUID, QuestionContractBinding> findSnapshotBindings(Set<UUID> questionRevisionIds);

    /** Requires the caller's transaction; exposes no replace/delete operation. */
    void insert(UUID ownerId, UUID quizRevisionId, QuestionContractBinding binding);

    /** Insert or verify a whole authorized revision under the caller's exclusive question identity locks. */
    void insertAll(UUID ownerId, UUID quizRevisionId, List<QuestionContractBinding> bindings);
}
