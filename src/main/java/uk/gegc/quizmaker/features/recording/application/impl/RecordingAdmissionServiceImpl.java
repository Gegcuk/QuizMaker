package uk.gegc.quizmaker.features.recording.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;
import uk.gegc.quizmaker.features.recording.application.*;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Scope;
import uk.gegc.quizmaker.features.recording.config.RecordingAdmissionProperties;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Key;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Row;
import uk.gegc.quizmaker.features.user.application.TranscriptionAccess;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.*;
import static uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Outcome.*;

@Service
@RequiredArgsConstructor
@EnableConfigurationProperties(RecordingAdmissionProperties.class)
public class RecordingAdmissionServiceImpl implements RecordingAdmissionService {
    private final TranscriptionAccess access;
    private final Optional<RecordingScopeAuthority> scopes;
    private final Optional<RecordingStorage> storage;
    private final RecordingSourceRepository rows;
    private final RecordingTransactions transactions;
    private final RecordingAdmissionProperties settings;
    private final RecordingLimitsProperties limits;
    private final Clock clock;
    private final MeterRegistry metrics;

    @Override public Receipt admit(UUID command, InputStream input) {
        try {
            if (command == null || input == null) throw new Rejected(INVALID_INPUT);
            Start start = transactions.run(() -> {
                Owner owner = current();
                Key proposed = new Key(owner.id(), owner.scope(), UUID.randomUUID(), UUID.randomUUID());
                return previous(proposed, command).map(row -> new Start(row.key(), true))
                        .orElseGet(() -> new Start(proposed, false));
            });
            Key key = start.key();
            if (start.replay()) return retry(key, input);
            try (var guard = storage.orElseThrow().tryAcquire(key.revision()).orElseThrow(() -> new Rejected(BUSY))) {
                Optional<Row> existing = transactions.run(() -> reserve(key, command));
                if (existing.isPresent()) return retry(existing.get().key(), input);
                return write(key, guard, input);
            } catch (Rejected failure) {
                throw new Rejected(failure.reason());
            } catch (IOException | RuntimeException failure) {
                throw new Rejected(UNAVAILABLE);
            }
        } catch (Rejected failure) {
            record(failure.reason().name());
            throw failure;
        } catch (RuntimeException failure) {
            record("UNAVAILABLE");
            throw new Rejected(UNAVAILABLE);
        }
    }

    private Optional<Row> reserve(Key key, UUID command) {
        requireOwner(key);
        rows.lockOwner(key.owner());
        Optional<Row> prior = previous(key, command);
        if (prior.isPresent()) return prior;
        int limit = settings.maxUnconfirmed();
        int occupied = rows.occupied(key.owner(), clock.instant(), limit);
        metrics.summary("recording.admission.occupied").record(occupied);
        if (occupied >= limit) throw new Rejected(LIMIT);
        rows.claim(key, command);
        return Optional.empty();
    }

    private Optional<Row> previous(Key key, UUID command) {
        Optional<Row> prior = rows.command(key.owner(), command);
        if (prior.isPresent()) {
            if (!prior.get().key().scope().equals(key.scope())) throw new Rejected(DENIED);
            if (prior.get().writing()) throw new Rejected(BUSY);
        }
        return prior;
    }

    private Receipt write(Key key, RecordingStorage.Guard guard, InputStream input) throws IOException {
        try {
            Content content;
            try (OutputStream out = guard.create()) {
                content = copy(input, out);
            }
            Receipt receipt = transactions.run(() -> {
                requireOwner(key);
                if (!transactions.lock(key).writing()) throw new Rejected(CONFLICT);
                Instant uploaded = clock.instant();
                rows.publish(key, uploaded, content.bytes(), content.digest());
                return new Receipt(key.source(uploaded), uploaded.plusSeconds(86400), content.bytes());
            });
            metrics.summary("recording.admission.bytes").record(receipt.bytes());
            record("ACCEPTED");
            return receipt;
        } catch (IOException | RuntimeException failure) {
            // Observe the actual commit under the same owner lock before compensating a lost acknowledgement.
            try {
                boolean aborted = transactions.run(() -> {
                    if (!transactions.lock(key).writing()) return false;
                    rows.abort(key);
                    return true;
                });
                if (aborted) {
                    guard.delete();
                    transactions.run(() -> { rows.deleted(key); return null; });
                    record("COMPENSATED");
                }
            } catch (IOException | RuntimeException deferred) {
                record("RECOVERY_PENDING");
            }
            throw failure;
        }
    }

    private Receipt retry(Key key, InputStream input) {
        Content retry = copy(input, OutputStream.nullOutputStream());
        Receipt receipt = transactions.run(() -> {
            requireOwner(key);
            Row row = transactions.lock(key);
            if (row.receipt() == null || row.receipt().bytes() != retry.bytes()
                    || !MessageDigest.isEqual(row.digest(), retry.digest())) throw new Rejected(CONFLICT);
            return row.receipt();
        });
        record("REPLAY");
        return receipt;
    }

    @Override public <T> T read(UUID recording, UUID revision, Reader<T> reader) {
        if (revision == null || reader == null) throw new Rejected(INVALID_INPUT);
        Receipt receipt = available(recording);
        if (!receipt.source().revisionId().equals(revision)) throw new Rejected(CONFLICT);
        try (var guard = storage.orElseThrow().tryAcquire(revision).orElseThrow(() -> new Rejected(BUSY))) {
            try (InputStream original = guard.open()) {
                // A slow open can cross expiry or a revocation. No content has been handed off yet.
                if (!available(recording).equals(receipt)) throw new Rejected(CONFLICT);
                return reader.read(original);
            }
        } catch (Rejected failure) {
            throw new Rejected(failure.reason());
        } catch (IOException | RuntimeException failure) {
            throw new Rejected(UNAVAILABLE);
        }
    }

    @Override public Receipt available(UUID recording) {
        if (recording == null) throw new Rejected(INVALID_INPUT);
        return transactions.run(() -> {
            Owner owner = current();
            Row row = rows.lock(owner.id(), recording).orElseThrow(() -> new Rejected(DENIED));
            if (!owner.scope().equals(row.key().scope()) || row.receipt() == null) throw new Rejected(DENIED);
            Instant now = clock.instant();
            if (!now.isBefore(row.receipt().expiresAt())) throw new Rejected(EXPIRED);
            var fact = row.fact();
            if (now.isBefore(fact.source().uploadedAt()) || row.deleting() || row.gone() || fact.recoveryRequired()
                    || (fact.outcome() != PENDING && fact.outcome() != FAILED)) throw new Rejected(DENIED);
            return row.receipt();
        });
    }

    private Owner current() {
        UUID id = access.requireCreator();
        Scope scope = scopes.orElseThrow().lockCurrent(id).orElseThrow(() -> new Rejected(DENIED));
        return new Owner(id, scope);
    }

    private void requireOwner(Key key) {
        Owner owner = current();
        if (!owner.id().equals(key.owner()) || !owner.scope().equals(key.scope())) throw new Rejected(DENIED);
    }

    private Content copy(InputStream input, OutputStream output) {
        try {
            // One pass over incoming bytes only. The digest identifies a retry, never a revision.
            var digest = MessageDigest.getInstance("SHA-256");
            long count = new RecordingCaps(limits).copy(input, new DigestOutputStream(output, digest), () -> {
                if (Thread.currentThread().isInterrupted()) throw new Rejected(UNAVAILABLE);
            });
            return new Content(count, digest.digest());
        } catch (RecordingCaps.Rejected rejected) {
            throw new Rejected(rejected.failure() == RecordingInspector.Failure.BYTE_LIMIT_EXCEEDED ? TOO_LARGE : INVALID_INPUT);
        } catch (NoSuchAlgorithmException | IOException failure) {
            throw new Rejected(UNAVAILABLE);
        }
    }

    private void record(String outcome) {
        metrics.counter("recording.admission", "outcome", outcome).increment();
    }

    private record Start(Key key, boolean replay) {}
    private record Owner(UUID id, Scope scope) {
        @Override public String toString() { return "RecordingOwner[redacted]"; }
    }
    private record Content(long bytes, byte[] digest) {
        @Override public String toString() { return "RecordingContent[redacted]"; }
    }
}
