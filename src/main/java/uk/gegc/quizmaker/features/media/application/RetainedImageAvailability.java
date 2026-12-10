package uk.gegc.quizmaker.features.media.application;

import java.util.UUID;

/** Checks the current storage metadata for the exact retained object, outside database transactions. */
public interface RetainedImageAvailability {
    void verify(Reference reference);

    record Reference(UUID versionId, String objectKey, String mimeType, long sizeBytes) {
        @Override public String toString() { return "RetainedImageReference[redacted]"; }
    }
}
