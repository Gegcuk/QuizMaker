package uk.gegc.quizmaker.features.result.domain.repository;

import java.util.List;
import uk.gegc.quizmaker.features.result.application.PublicPracticeResultWork.Cursor;

public interface PublicPracticeResultWorkRepository {
    List<Pending> pending(int limit, Cursor after);

    record Pending(Cursor cursor, boolean needsGrade) { }
}
