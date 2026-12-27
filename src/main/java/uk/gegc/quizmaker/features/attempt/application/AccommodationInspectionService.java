package uk.gegc.quizmaker.features.attempt.application;

import java.time.Instant;
import java.util.UUID;

public interface AccommodationInspectionService {
    String ENABLED = "quizmaker.attempts.accommodation-api-enabled";

    Inspection inspect(UUID attemptId);

    enum Source { FORMAL_EXAM, ACCOMMODATION }

    record Inspection(Source source, Integer overlayVersion, long nominalSeconds, Instant effectiveDeadline) {
        @Override public String toString() { return "AccommodationInspection[redacted]"; }
    }
}
