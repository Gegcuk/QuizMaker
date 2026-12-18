package uk.gegc.quizmaker.features.result.domain.repository;

import java.util.List;
import java.util.Optional;
import uk.gegc.quizmaker.features.result.application.PublicPracticeResultWork.Cursor;

public interface PublicPracticeResultWorkRepository {
    Optional<Cursor> endOfPass();
    List<Pending> pending(int limit, Cursor after, Cursor through);

    record Pending(Cursor cursor, boolean needsGrade) { }
}
