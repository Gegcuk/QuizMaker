package uk.gegc.quizmaker.features.live.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.live.application.LiveRetentionService.*;

public interface LiveRetentionRepository {
    record Row(Source source, boolean protectedReference) { }
    record Progress(String binding, long position, boolean verified) {
        @Override public String toString() { return "LiveProgress[redacted]"; }
    }
    List<Row> page(UUID session, Kind kind, UUID after, int limit);
    Optional<Row> lock(UUID session, Kind kind, UUID id);
    void retire(UUID session, Source source);
    Optional<Change> receipt(UUID command);
    void record(Change change);
    Optional<Progress> progress(UUID session, UUID restore);
    void save(UUID session, UUID restore, Progress progress);
}
