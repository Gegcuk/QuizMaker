package uk.gegc.quizmaker.features.result.application;

import java.util.UUID;

/** Published within the transaction that advances the current version of an existing result. */
public record ResultSelectionVersionApplied(UUID resultId) {
    @Override public String toString() { return "ResultSelectionVersionApplied[redacted]"; }
}
