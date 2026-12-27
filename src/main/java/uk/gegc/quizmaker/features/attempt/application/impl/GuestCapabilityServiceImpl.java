package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityService;
import uk.gegc.quizmaker.features.attempt.application.GuestCredentialTransport;
import uk.gegc.quizmaker.features.attempt.application.LegacyGuestPracticeLink;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.*;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential.Fingerprint;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.ReceiptException;
import uk.gegc.quizmaker.features.attempt.domain.repository.GuestCapabilityRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.GuestCapabilityRepository.AccessRow;
import uk.gegc.quizmaker.features.attempt.domain.repository.GuestCapabilityRepository.EntryRow;

import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.require;
import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential.Kind.*;

@Service
public class GuestCapabilityServiceImpl implements GuestCapabilityService {
    private final GuestCapabilityRepository repository;
    private final LegacyGuestPracticeLink legacy;
    private final Clock clock;
    private final TransactionTemplate transaction;
    private final MeterRegistry metrics;

    public GuestCapabilityServiceImpl(GuestCapabilityRepository repository, LegacyGuestPracticeLink legacy, Clock clock,
                                      PlatformTransactionManager manager, MeterRegistry metrics) {
        this.repository = repository;
        this.legacy = legacy;
        this.clock = clock;
        this.transaction = AttemptTransactions.readCommitted(manager);
        this.metrics = metrics;
    }

    @Override public Entry issueEntry(Resource resource, EntryMode mode, Instant expiresAt, Instant accessDeadline,
                                      GuestCredential preparedEntry) {
        return execute("issue_entry", () -> storeEntry(resource, mode, expiresAt, accessDeadline, preparedEntry, null));
    }

    @Override public Entry issueLegacyEntry(Resource practice, UUID trustedLinkId, Instant expiresAt,
                                             GuestCredential preparedEntry) {
        return execute("issue_legacy", () -> {
            require(trustedLinkId != null, DENIED);
            return storeEntry(practice, null, expiresAt, null, preparedEntry, trustedLinkId);
        });
    }

    private Entry storeEntry(Resource resource, EntryMode mode, Instant expiresAt, Instant accessDeadline,
                             GuestCredential prepared, UUID legacyId) {
        var fingerprint = fingerprint(prepared, ENTRY);
        var old = repository.lockEntry(fingerprint).orElse(null);
        if (legacyId != null) {
            var evidence = legacy.lock(legacyId, resource);
            mode = evidence.mode();
            accessDeadline = evidence.legacyExpiresAt();
        }
        require(resource != null && mode != null && resource.family() == mode.family(), DENIED);
        var expires = time(expiresAt);
        var now = now();
        require(now.isBefore(expires), DENIED);
        require(accessDeadline == null ? mode.family() != Family.EXAM : !expires.isAfter(time(accessDeadline)), DENIED);
        require(!mode.singleExchange() || !expires.isAfter(now.plus(Duration.ofDays(30))), DENIED);
        if (old != null) {
            require(fingerprint.matches(old.fingerprint()), DENIED);
            require(old.entry().mode() == mode && old.entry().expiresAt().equals(expires)
                    && Objects.equals(legacyId, old.entry().legacyLinkId()), CONFLICT);
            activeEntry(old, resource);
            return old.entry();
        }
        var entry = new Entry(UUID.randomUUID(), resource, mode, expires, legacyId);
        repository.insertEntry(entry, fingerprint, now);
        return entry;
    }

    @Override public Grant exchange(Resource resource, GuestCredential entry, UUID exchangeId,
                                    GuestCredential replacement) {
        return execute("exchange", () -> {
            require(exchangeId != null, DENIED);
            var presented = fingerprint(entry, ENTRY);
            var next = fingerprint(replacement, ACCESS);
            var row = repository.lockEntry(presented).orElseThrow(GuestCapabilityServiceImpl::denied);
            require(presented.matches(row.fingerprint()), DENIED);
            var now = activeEntry(row, resource);
            var receipt = repository.findExchange(row.entry().id(), exchangeId).orElse(null);
            if (receipt != null) {
                // A known exchange ID alone cannot disclose the historical grant.
                require(next.matches(receipt.fingerprint()), DENIED);
                replay("exchange");
                return receipt.grant();
            }
            require(row.exchangedAt() == null, DENIED);
            var grant = new Grant(UUID.randomUUID(), row.entry().id(), new Subject(UUID.randomUUID()),
                    Target.start(resource), row.entry().expiresAt());
            repository.insertAccess(grant, next, now, exchangeId, null, grant.id());
            if (row.entry().mode().singleExchange()) repository.markExchanged(row.entry().id(), now);
            return grant;
        });
    }

    @Override public Grant issueAccess(UUID startGrant, Subject admittedGuest, Target target, Instant accessDeadline,
                                      GuestCredential preparedAccess) {
        return execute("issue_access", () -> {
            require(startGrant != null && admittedGuest != null && target != null && target.scope() != Scope.START, DENIED);
            var source = repository.lockAccess(startGrant).orElseThrow(GuestCapabilityServiceImpl::denied);
            var parent = source.grant();
            require(parent.target().equals(Target.start(target.resource())) && parent.subject().equals(admittedGuest)
                    && source.firstUsedAt() != null, DENIED);
            var next = fingerprint(preparedAccess, ACCESS);
            var expires = time(accessDeadline);
            var now = now();
            require(now.isBefore(expires), DENIED);
            if (target.resource().family() == Family.PRACTICE && target.scope() == Scope.EXECUTE) {
                require(!expires.isAfter(source.firstUsedAt().plus(Duration.ofDays(7))), DENIED);
            }
            var existing = repository.findAccess(next).orElse(null);
            if (existing != null) {
                var grant = existing.grant();
                require(next.matches(existing.fingerprint()) && grant.id().equals(existing.rootId())
                        && grant.entryId().equals(parent.entryId())
                        && grant.subject().equals(admittedGuest) && grant.target().equals(target)
                        && grant.expiresAt().equals(expires), CONFLICT);
                // The same issuance input can acknowledge its commit without renewing authority.
                return grant;
            }
            var grant = new Grant(UUID.randomUUID(), parent.entryId(), admittedGuest, target, expires);
            repository.insertAccess(grant, next, now, null, null, grant.id());
            return grant;
        });
    }

    @Override public Grant rotate(Target target, GuestCredentialTransport transport, GuestCredential replacement) {
        return execute("rotate", () -> {
            var next = fingerprint(replacement, ACCESS);
            var row = lock(target, transport);
            var now = currentTime(row);
            var previous = row.access().grant();
            var receipt = repository.findSuccessor(previous.id()).orElse(null);
            if (receipt != null) {
                require(next.matches(receipt.fingerprint()), DENIED);
                replay("rotate");
                return receipt.grant();
            }
            require(row.access().revokedAt() == null, DENIED);
            var grant = new Grant(UUID.randomUUID(), previous.entryId(), previous.subject(), previous.target(),
                    previous.expiresAt());
            repository.insertAccess(grant, next, now, null, previous.id(), row.root().rootId());
            repository.closeAccess(previous.id(), now);
            return grant;
        });
    }

    @Override public void revokeEntry(Resource resource, UUID entryId) {
        execute("revoke_entry", () -> {
            require(entryId != null, DENIED);
            var row = repository.lockEntry(entryId).orElseThrow(GuestCapabilityServiceImpl::denied);
            require(row.entry().resource().equals(resource), DENIED);
            if (row.revokedAt() == null) repository.closeEntry(entryId, now());
            return null;
        });
    }

    @Override public void revokeAccess(Target target, UUID grantId) {
        execute("revoke_access", () -> {
            require(grantId != null, DENIED);
            var row = repository.findAccess(grantId).orElseThrow(GuestCapabilityServiceImpl::denied);
            require(row.grant().target().equals(target), DENIED);
            var root = root(row);
            if (root.withdrawnAt() == null) repository.withdrawAccess(root.rootId(), now());
            return null;
        });
    }

    @Override public Grant resolve(Target target, GuestCredentialTransport transport) {
        return execute("resolve", () -> {
            var locked = lock(target, transport);
            activeAccess(locked);
            return locked.access().grant();
        });
    }

    @Override public <T> T withAccess(Target target, GuestCredentialTransport transport, AuthorizedWork<T> work) {
        return execute("use", () -> {
            require(work != null, DENIED);
            var locked = lock(target, transport);
            var time = activeAccess(locked);
            var row = locked.access();
            if (row.firstUsedAt() == null) repository.markUsed(row.grant().id(), time);
            return work.run(row.grant());
        });
    }

    private record Locked(AccessRow access, EntryRow entry, AccessRow root) { }

    private Locked lock(Target target, GuestCredentialTransport transport) {
        require(target != null && transport != null, DENIED);
        GuestCredentialTransport.Presentation presentation;
        try {
            presentation = transport.current();
        } catch (RuntimeException failure) {
            throw new GuestAccessException(UNAVAILABLE);
        }
        require(presentation != null, DENIED);
        var fingerprint = presentation.access().fingerprint(ACCESS);
        // Locate immutable metadata before locking entry, then root grant, then credential.
        var located = repository.findAccess(fingerprint).orElseThrow(GuestCapabilityServiceImpl::denied);
        require(fingerprint.matches(located.fingerprint()) && located.grant().target().equals(target), DENIED);
        var entry = target.scope() == Scope.START
                ? repository.lockEntry(located.grant().entryId()).orElseThrow(GuestCapabilityServiceImpl::denied)
                : null;
        if (entry != null) activeEntry(entry, target.resource());
        var root = root(located);
        var row = root.grant().id().equals(located.grant().id()) ? root
                : repository.lockAccess(located.grant().id()).orElseThrow(GuestCapabilityServiceImpl::denied);
        require(row.grant().equals(located.grant()) && fingerprint.matches(row.fingerprint()), DENIED);
        return new Locked(row, entry, root);
    }

    private AccessRow root(AccessRow row) {
        var root = repository.lockAccess(row.rootId()).orElseThrow(GuestCapabilityServiceImpl::denied);
        var grant = row.grant();
        require(root.grant().id().equals(root.rootId()) && root.grant().target().equals(grant.target())
                && root.grant().subject().equals(grant.subject()) && root.grant().entryId().equals(grant.entryId())
                && root.grant().expiresAt().equals(grant.expiresAt()), DENIED);
        return root;
    }

    private Instant activeAccess(Locked row) {
        require(row.access().revokedAt() == null, DENIED);
        return currentTime(row);
    }

    private Instant currentTime(Locked row) {
        var grant = row.access().grant();
        var now = now();
        require(row.root().withdrawnAt() == null && now.isBefore(grant.expiresAt()), DENIED);
        if (row.entry() != null) require(now.isBefore(row.entry().entry().expiresAt()), DENIED);
        return now;
    }

    private Instant activeEntry(EntryRow row, Resource resource) {
        require(row.entry().resource().equals(resource) && row.revokedAt() == null, DENIED);
        if (row.entry().legacyLinkId() != null) {
            var evidence = legacy.lock(row.entry().legacyLinkId(), resource);
            require(evidence.mode() == row.entry().mode() && (evidence.legacyExpiresAt() == null
                    || !row.entry().expiresAt().isAfter(evidence.legacyExpiresAt())), DENIED);
        }
        var now = now();
        require(now.isBefore(row.entry().expiresAt()), DENIED);
        return now;
    }

    private static Fingerprint fingerprint(GuestCredential credential, GuestCredential.Kind kind) {
        require(credential != null, DENIED);
        return credential.fingerprint(kind);
    }

    private Instant now() {
        return time(clock.instant());
    }

    private static Instant time(Instant instant) {
        try {
            return CommandReceipt.time(instant);
        } catch (ReceiptException failure) {
            throw denied();
        }
    }

    private static GuestAccessException denied() {
        return new GuestAccessException(DENIED);
    }

    private void replay(String operation) {
        try {
            metrics.counter("quizmaker.attempt.guest.receipt.replays", "operation", operation).increment();
        } catch (RuntimeException ignored) { /* Optional metrics cannot alter a replay. */ }
    }

    private <T> T execute(String operation, Supplier<T> work) {
        String outcome = "unavailable";
        try {
            AttemptTransactions.requireCompatible(transaction.getTransactionManager(), true);
            T result = transaction.execute(status -> work.get());
            outcome = "accepted";
            return result;
        } catch (GuestAccessException failure) {
            outcome = failure.reason().name().toLowerCase(Locale.ROOT);
            throw failure;
        } catch (DuplicateKeyException failure) {
            outcome = "conflict";
            throw new GuestAccessException(CONFLICT);
        } catch (DataAccessException | TransactionException | AttemptTransactionException failure) {
            throw new GuestAccessException(UNAVAILABLE);
        } finally {
            try {
                metrics.counter("quizmaker.attempt.guest.capabilities", "operation", operation, "outcome", outcome).increment();
            } catch (RuntimeException ignored) { /* Optional metrics cannot alter the outcome. */ }
        }
    }
}
