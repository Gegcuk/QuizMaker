package uk.gegc.quizmaker.features.attempt.application;

import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Request;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Result;

/** Resolves an overall timing adjustment from trusted facts before a proposed start. */
public interface AccommodationOverlayResolver {
    Result resolve(Request request);
}
