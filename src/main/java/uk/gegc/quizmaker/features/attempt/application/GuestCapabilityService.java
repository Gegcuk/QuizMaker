package uk.gegc.quizmaker.features.attempt.application;

import java.time.Instant;
import java.util.UUID;

import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.*;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential;

public interface GuestCapabilityService {
    /** Issuers must establish current ownership and publication/link authority before calling. */
    Entry issueEntry(Resource resource, EntryMode mode, Instant expiresAt, Instant accessDeadline,
                     GuestCredential preparedEntry);

    /**
     * Attach or recover the mapping for a validated legacy link and authorized quiz revision.
     * May be followed by exchangeLegacy in the same writable READ COMMITTED transaction.
     */
    Entry issueLegacyEntry(Resource practice, UUID trustedLinkId, Instant expiresAt);

    /** The trusted adapter validates the original legacy bearer again before every exchange or replay. */
    Grant exchangeLegacy(Resource practice, UUID trustedLinkId, UUID exchangeId, GuestCredential replacement);

    /**
     * Replacement is generated with secure randomness by the trusted adapter. Retain it privately
     * with the exchange ID until the commit is known. The receipt never includes a bearer value.
     */
    Grant exchange(Resource resource, GuestCredential entry, UUID exchangeId, GuestCredential replacement);

    /** The trusted issuer must independently verify the admitted guest and target's current authority. */
    Grant issueAccess(UUID startGrant, Subject admittedGuest, Target target, Instant accessDeadline,
                      GuestCredential preparedAccess);

    Grant rotate(Target target, GuestCredentialTransport transport, GuestCredential replacement);

    void revokeEntry(Resource resource, UUID entryId);
    void revokeAccess(Target target, UUID grantId);

    /** A snapshot check. Use withAccess for an operation whose authority must survive to commit. */
    Grant resolve(Target target, GuestCredentialTransport transport);

    /** Work stays inside the owning transaction and must only use local transactional resources. */
    <T> T withAccess(Target target, GuestCredentialTransport transport, AuthorizedWork<T> work);

    @FunctionalInterface
    interface AuthorizedWork<T> {
        T run(Grant grant);
    }
}
