package uk.gegc.quizmaker.features.result.application;

import uk.gegc.quizmaker.features.result.domain.model.ResultRelease;

/** Published in the transaction that first records official formal-exam release. */
public record FormalResultReleased(ResultRelease release) {
    @Override public String toString() { return "FormalResultReleased[redacted]"; }
}
