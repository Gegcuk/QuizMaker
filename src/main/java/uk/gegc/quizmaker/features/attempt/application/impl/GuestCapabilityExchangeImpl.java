package uk.gegc.quizmaker.features.attempt.application.impl;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityExchange;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityService;
import uk.gegc.quizmaker.features.attempt.application.GuestCredentialTransport.Presentation;
import uk.gegc.quizmaker.features.attempt.application.ParticipantSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.ParticipantResolutionException;
import uk.gegc.quizmaker.features.auth.application.AuthRateLimitStore;
import uk.gegc.quizmaker.features.auth.application.AuthRateLimitStore.Quota;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;
import uk.gegc.quizmaker.shared.transaction.TransactionCallbacks;

import static uk.gegc.quizmaker.features.attempt.application.GuestCapabilityExchange.Rejected.Reason.*;

@Service
public class GuestCapabilityExchangeImpl implements GuestCapabilityExchange {
    private static final Duration WINDOW = Duration.ofMinutes(1);
    private static final String HMAC = "HmacSHA256";
    private final GuestCapabilityService capabilities;
    private final ParticipantSubjectResolver subjects;
    private final AuthRateLimitStore limiter;
    private final TransactionTemplate transaction;
    private final MeterRegistry metrics;
    private final SecretKeySpec quotaKey;
    private final SecretKeySpec credentialKey;

    public GuestCapabilityExchangeImpl(GuestCapabilityService capabilities, ParticipantSubjectResolver subjects,
            AuthRateLimitStore limiter, AuthRateLimitProperties settings, PlatformTransactionManager manager,
            MeterRegistry metrics) {
        this.capabilities = capabilities;
        this.subjects = subjects;
        this.limiter = limiter;
        this.transaction = AttemptTransactions.readCommitted(manager);
        this.metrics = metrics;
        var installationKey = new SecretKeySpec(settings.getKeySecret().getBytes(StandardCharsets.UTF_8), HMAC);
        this.quotaKey = new SecretKeySpec(hmac(installationKey, "quizmaker:guest-exchange-quota:v1"), HMAC);
        this.credentialKey = new SecretKeySpec(hmac(installationKey, "quizmaker:guest-exchange-credential:v1"), HMAC);
    }

    @Override
    public Result exchange(Command command) {
        long started = System.nanoTime();
        String outcome = "unavailable";
        try {
            validate(command);
            admit(command);
            if (command.conflictingIdentity()) throw new Rejected(DENIED);
            var entry = GuestCredential.parse(GuestCredential.Kind.ENTRY, command.invitation());
            AttemptTransactions.requireCompatible(transaction.getTransactionManager(), true);
            var result = transaction.execute(status -> {
                var exchanged = exchangeAndResolve(command, entry);
                if (TransactionSynchronizationManager.isSynchronizationActive()) {
                    TransactionCallbacks.afterCommit(() -> observe(started, "exchanged"));
                }
                return exchanged;
            });
            outcome = null; // The owning transaction records success after commit.
            return result;
        } catch (Rejected failure) {
            outcome = failure.reason().name().toLowerCase(Locale.ROOT);
            throw failure;
        } catch (GuestAccessException failure) {
            if (failure.reason() == GuestAccessException.Reason.UNAVAILABLE) throw new Rejected(UNAVAILABLE);
            outcome = "denied";
            throw new Rejected(DENIED);
        } catch (ParticipantResolutionException failure) {
            if (failure.reason() == ParticipantResolutionException.Reason.UNAVAILABLE) throw new Rejected(UNAVAILABLE);
            outcome = "denied";
            throw new Rejected(DENIED);
        } catch (DatabaseConflictException | DataAccessException | TransactionException | AttemptTransactionException failure) {
            throw new Rejected(UNAVAILABLE);
        } finally {
            if (outcome != null) observe(started, outcome);
        }
    }

    private static void validate(Command command) {
        if (command == null || command.resource() == null || command.invitation() == null
                || command.invitation().length() != 47 || command.exchangeId() == null
                || command.exchangeId().version() != 4 || command.exchangeId().variant() != 2
                || command.transport() == null) {
            throw new Rejected(INVALID_REQUEST);
        }
        if (command.clientIp() == null || command.clientIp().isBlank()) throw new Rejected(UNAVAILABLE);
    }

    private void admit(Command command) {
        long wait;
        try {
            wait = limiter.admit(List.of(
                    quota("guest-exchange-ip", command.clientIp(), 30),
                    quota("guest-exchange-invitation", command.invitation(), 5)), true);
        } catch (RuntimeException failure) {
            throw new Rejected(UNAVAILABLE);
        }
        if (wait > 0) throw new Rejected(RATE_LIMITED, wait);
    }

    private Quota quota(String dimension, String value, int maximum) {
        var digest = HexFormat.of().formatHex(hmac(quotaKey, dimension + "\n" + value));
        return new Quota(digest, dimension, maximum, WINDOW, true);
    }

    private Result exchangeAndResolve(Command command, GuestCredential entry) {
        var resource = command.resource();
        // The existing exchange receipt replays only with the original replacement fingerprint.
        // Keep that proof reproducible across process restarts without storing a bearer credential.
        var material = String.join("\n", entry.fingerprint(GuestCredential.Kind.ENTRY).hex(),
                command.exchangeId().toString(), resource.family().name(), resource.id().toString(),
                resource.publication().toString(), command.transport().name());
        var replacement = GuestCredential.fromAccessBytes(hmac(credentialKey, material));
        var grant = capabilities.exchange(resource, entry, command.exchangeId(), replacement);
        var presented = replacement.valueForTransport();
        var presentation = command.transport() == Transport.WEB
                ? new Presentation(presented, null, false) : new Presentation(null, presented, false);
        var current = subjects.resolveGuestStart(resource, () -> presentation);
        if (!grant.subject().equals(current.subject()) || !grant.target().equals(current.target())) {
            throw new Rejected(DENIED);
        }
        return new Result(replacement, grant.expiresAt());
    }

    private static byte[] hmac(SecretKeySpec key, String value) {
        try {
            var mac = Mac.getInstance(HMAC);
            mac.init(key);
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException failure) {
            throw new Rejected(UNAVAILABLE);
        }
    }

    private void observe(long started, String outcome) {
        try {
            metrics.timer("quizmaker.attempt.guest.exchange", "outcome", outcome)
                    .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        } catch (RuntimeException ignored) { /* Metrics must preserve the exchange outcome. */ }
    }
}
