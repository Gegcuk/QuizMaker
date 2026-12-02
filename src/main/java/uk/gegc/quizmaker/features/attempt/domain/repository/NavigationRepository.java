package uk.gegc.quizmaker.features.attempt.domain.repository;

import java.util.*;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.FlatNavigation.Cursor;

/** Transactional metadata only. The application boundary owns authorization and serialization. */
public interface NavigationRepository {
    void initialize(UUID attemptId, Cursor cursor);
    Optional<Cursor> read(UUID attemptId);
    boolean move(UUID attemptId, long expectedVersion, UUID target);
    boolean wasDelivered(UUID attemptId, UUID formId, UUID itemId);
    boolean hasDeliveryEvent(UUID attemptId, UUID formId, UUID itemId, UUID eventId);
    Set<UUID> acceptedInSection(UUID attemptId, UUID formId, UUID revisionId, UUID sectionId);
    void record(Result result);
    Optional<Result> result(UUID commandId, UUID authorizedFormId);

    enum SectionView { UNRECORDED, ACTIVE, CLOSED_READBACK, WHOLE_SECTION }

    record Result(UUID commandId, UUID attemptId, UUID targetFormItemId, Cursor cursor, SectionView sectionView) {
        public Result(UUID commandId, UUID attemptId, UUID targetFormItemId, Cursor cursor) {
            this(commandId, attemptId, targetFormItemId, cursor, SectionView.UNRECORDED);
        }
    }
}
