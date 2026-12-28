package uk.gegc.quizmaker.features.attempt.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Entry;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Grant;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential.Fingerprint;

public interface GuestCapabilityRepository {
    record EntryRow(Entry entry, Fingerprint fingerprint, Instant revokedAt, Instant exchangedAt) {
        @Override public String toString() { return "GuestEntryRow[redacted]"; }
    }

    record AccessRow(Grant grant, Fingerprint fingerprint, Instant revokedAt, Instant firstUsedAt,
                     UUID rootId, Instant withdrawnAt) {
        @Override public String toString() { return "GuestAccessRow[redacted]"; }
    }

    void insertEntry(Entry entry, Fingerprint fingerprint, Instant now);
    void insertLegacyEntryIfMissing(Entry entry, Instant now);
    Optional<EntryRow> shareEntry(UUID id);
    Optional<EntryRow> lockEntry(UUID id);
    Optional<EntryRow> findLegacyEntry(UUID linkId);
    Optional<EntryRow> lockLegacyEntry(UUID linkId);
    Optional<EntryRow> lockEntry(Fingerprint fingerprint);
    void closeEntry(UUID id, Instant now);
    void markExchanged(UUID id, Instant now);

    Optional<AccessRow> findAccess(Fingerprint fingerprint);
    Optional<AccessRow> findAccess(UUID id);
    Optional<AccessRow> lockAccess(UUID id);
    Optional<AccessRow> findExchange(UUID entry, UUID exchangeId);
    Optional<AccessRow> findSuccessor(UUID predecessor);
    void insertAccess(Grant grant, Fingerprint fingerprint, Instant now, UUID exchangeId, UUID predecessor, UUID root);
    void closeAccess(UUID id, Instant now);
    void withdrawAccess(UUID rootId, Instant now);
    void markRootUsed(UUID root, Instant now);
}
