package uk.gegc.quizmaker.features.attempt.application;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * Batched reader of exact published image bindings and current display authority. No mutable/external
 * fallback. #818/#831 own runtime integration. No storage network I/O may run under the caller's locks.
 */
public interface ParticipantViewMediaReader {
    /** Resolves the saved bindings without a storage request. */
    Map<Reference, Image> read(UUID attemptId, UUID quizRevisionId, List<Reference> references);

    /** An authorized read may run again after checking object availability outside its transaction. */
    interface Checked extends ParticipantViewMediaReader {
        <T> T withVerifiedImages(Function<ParticipantViewMediaReader, T> authorizedRead);
    }

    static <T> T withCurrentImages(ParticipantViewMediaReader media, Function<ParticipantViewMediaReader, T> authorizedRead) {
        return media instanceof Checked checked ? checked.withVerifiedImages(authorizedRead) : authorizedRead.apply(media);
    }

    /** Null optionId identifies the top-level attachment; inline occurrences retain their own scope. */
    record Reference(UUID formItemId, UUID questionRevisionId, UUID assetId, UUID optionId, boolean hotspot) {
        public Reference(UUID formItemId, UUID questionRevisionId, UUID assetId, UUID optionId) {
            this(formItemId, questionRevisionId, assetId, optionId, false);
        }
        public Reference(UUID formItemId, UUID questionRevisionId, UUID assetId) {
            this(formItemId, questionRevisionId, assetId, null, false);
        }
        public Reference {
            if (formItemId == null || questionRevisionId == null || assetId == null || hotspot && optionId != null)
                throw new IllegalArgumentException("Invalid image reference");
        }
    }
    enum Availability { AVAILABLE, UNAVAILABLE, RESTRICTED }
    record Image(Availability availability, String url) {
        public Image {
            if (availability == null || availability != Availability.AVAILABLE && url != null)
                throw new IllegalArgumentException("Invalid image projection");
            if (availability == Availability.AVAILABLE) {
                try {
                    var uri = URI.create(url);
                    if (!("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))
                            || uri.getHost() == null || uri.getRawUserInfo() != null)
                        throw new IllegalArgumentException();
                } catch (RuntimeException invalid) { throw new IllegalArgumentException("Invalid image projection"); }
            }
        }
        @Override public String toString() { return "ParticipantImage[availability=" + availability + "]"; }
    }
}
