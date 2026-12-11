package uk.gegc.quizmaker.features.result.domain.repository;

import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.result.domain.model.release.ManualRelease.Assignment;
import uk.gegc.quizmaker.features.result.domain.model.release.ManualRelease.Receipt;

/** Immutable assignment binding and insert-only acknowledgements in the caller transaction. */
public interface ManualResultReleaseRepository {
    Optional<Assignment> assignment(UUID submissionId);
    Optional<Receipt> receipt(UUID actorId, UUID commandId);
    void insert(Receipt receipt);
}
