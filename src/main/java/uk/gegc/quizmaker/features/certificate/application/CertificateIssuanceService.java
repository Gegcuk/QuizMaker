package uk.gegc.quizmaker.features.certificate.application;

import java.time.Instant;
import java.util.UUID;

/** Internal processing of committed formal-result release evidence. */
public interface CertificateIssuanceService {
    Cursor runBatch(int limit, Cursor after);

    record Cursor(Instant dueAt, UUID releaseId) {
        @Override public String toString() { return "CertificateWorkCursor[redacted]"; }
    }
}
