package uk.gegc.quizmaker.features.live.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.live.application.LiveAdmissionService;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.State;
import uk.gegc.quizmaker.features.live.domain.repository.LiveAdmissionRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveAdmissionRepository.Receipt;
import uk.gegc.quizmaker.features.live.domain.repository.LiveSessionRepository;
import uk.gegc.quizmaker.features.quiz.application.QuizLiveSourceService;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import uk.gegc.quizmaker.shared.transaction.EnlistedJdbcConnection;

import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.*;

@Service
public class LiveAdmissionServiceImpl implements LiveAdmissionService {
    private static final Pattern CREDENTIAL = Pattern.compile("[A-Za-z0-9_-]{43}");
    private final SecureRandom random = new SecureRandom();
    private final LiveAdmissionRepository admissions;
    private final LiveSessionRepository sessions;
    private final QuizLiveSourceService source;
    private final AuthenticatedUserLookup users;
    private final ObjectProvider<LiveJoinQuota> quota;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public LiveAdmissionServiceImpl(LiveAdmissionRepository admissions, LiveSessionRepository sessions,
                                    QuizLiveSourceService source, AuthenticatedUserLookup users,
                                    ObjectProvider<LiveJoinQuota> quota, MeterRegistry metrics,
                                    PlatformTransactionManager manager, Clock clock) {
        this.admissions = admissions;
        this.sessions = sessions;
        this.source = source;
        this.users = users;
        this.quota = quota;
        this.metrics = metrics;
        this.clock = clock;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public IssuedGrant issue(UUID quizId, UUID sessionId, String participantUsername, Instant expiresAt) {
        if (quizId == null || sessionId == null || !validUsername(participantUsername) || expiresAt == null) {
            throw new LiveAdmissionException(INVALID);
        }
        return execute("issue", () -> {
            if (lockHostLobby(quizId, sessionId) != State.CREATED) throw new LiveAdmissionException(CLOSED);
            Instant expiry = expiresAt.truncatedTo(ChronoUnit.MICROS);
            if (!expiry.isAfter(now())) throw new LiveAdmissionException(INVALID);
            UUID participant = users.findActiveUserId(participantUsername)
                    .orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            String credential = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            UUID id = UUID.randomUUID();
            admissions.insertGrant(id, sessionId, participant, digest(credential), expiry);
            recordAfterCommit("issue", "issued");
            return new IssuedGrant(id, credential, expiry);
        });
    }

    @Override
    public void revoke(UUID quizId, UUID sessionId, UUID grantId) {
        if (quizId == null || sessionId == null || grantId == null) throw new LiveAdmissionException(INVALID);
        execute("revoke", () -> {
            lockHostLobby(quizId, sessionId);
            if (!admissions.revokeGrant(sessionId, grantId, now())) throw new LiveAdmissionException(NOT_FOUND);
            recordAfterCommit("revoke", "revoked");
            return null;
        });
    }

    @Override
    public Membership join(UUID sessionId, UUID commandId, String credential) {
        if (sessionId == null || commandId == null) throw new LiveAdmissionException(INVALID);
        return execute("join", () -> {
            String username = participantUsername();
            // The HTTP quota store accounts independently; admit before acquiring participant/session locks.
            var limiter = quota.getIfAvailable();
            UUID meteredParticipant = null;
            if (limiter != null) {
                meteredParticipant = users.findActiveUserId(username)
                        .orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
                limiter.admit(meteredParticipant);
            }
            if (credential == null || credential.length() != 43 || !CREDENTIAL.matcher(credential).matches()) {
                throw new LiveAdmissionException(NOT_FOUND);
            }
            UUID participant = users.lockActiveUserId(username)
                    .orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
            if (meteredParticipant != null && !meteredParticipant.equals(participant)) {
                throw new LiveAdmissionException(NOT_FOUND);
            }
            var lobby = admissions.lockLobby(sessionId).orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
            var grant = admissions.grant(sessionId, participant, digest(credential))
                    .orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
            Instant admittedAt = now();
            if (grant.revokedAt() != null || !grant.expiresAt().isAfter(admittedAt)) {
                throw new LiveAdmissionException(NOT_FOUND);
            }

            var existing = admissions.receipt(sessionId, participant).orElse(null);
            if (existing != null) {
                if (!existing.commandId().equals(commandId) || !existing.grantId().equals(grant.id())) {
                    throw new LiveAdmissionException(COMMAND_CONFLICT);
                }
                recordAfterCommit("join", "replayed");
                return new Membership(existing.id(), existing.admittedAt());
            }
            if (lobby.state() != State.CREATED) throw new LiveAdmissionException(CLOSED);
            if (admissions.occupiedSeats(sessionId) >= lobby.capacity()) throw new LiveAdmissionException(FULL);
            var receipt = new Receipt(UUID.randomUUID(), grant.id(), commandId, admittedAt);
            admissions.insertMembership(sessionId, participant, receipt);
            recordAfterCommit("join", "admitted");
            return new Membership(receipt.id(), receipt.admittedAt());
        });
    }

    private State lockHostLobby(UUID quizId, UUID sessionId) {
        UUID host = source.lockHost(quizId).orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
        return sessions.lockForStart(quizId, sessionId, host).orElseThrow(() -> new LiveAdmissionException(NOT_FOUND))
                .session().state();
    }

    private static String participantUsername() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof UsernamePasswordAuthenticationToken token) || !token.isAuthenticated()
                || !(token.getPrincipal() instanceof UserDetails principal)) {
            throw new LiveAdmissionException(UNAUTHENTICATED);
        }
        String name = principal.getUsername();
        if (!validUsername(name) || !name.equals(token.getName()) || !principal.isEnabled()
                || !principal.isAccountNonLocked() || !principal.isAccountNonExpired()
                || !principal.isCredentialsNonExpired()) {
            throw new LiveAdmissionException(NOT_FOUND);
        }
        return name;
    }

    private static boolean validUsername(String name) {
        return name != null && !name.isBlank() && name.length() <= 50;
    }

    private <T> T execute(String operation, Supplier<T> work) {
        try {
            if (TransactionSynchronizationManager.isActualTransactionActive()
                    && (TransactionSynchronizationManager.isCurrentTransactionReadOnly() || !isReadCommitted())) {
                throw new LiveAdmissionException(UNSUPPORTED_TRANSACTION);
            }
            return transaction.execute(status -> work.get());
        } catch (LiveAdmissionException failure) {
            record(operation, failure.reason().name().toLowerCase(Locale.ROOT));
            throw failure;
        } catch (DataAccessException | TransactionException failure) {
            record(operation, "unavailable");
            throw new LiveAdmissionException(UNAVAILABLE);
        }
    }

    private boolean isReadCommitted() {
        Integer isolation = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
        if (isolation != null) return isolation == TransactionDefinition.ISOLATION_READ_COMMITTED;
        try {
            var holder = EnlistedJdbcConnection.find(transaction.getTransactionManager()).orElse(null);
            return holder != null && holder.getConnection().getTransactionIsolation()
                    == TransactionDefinition.ISOLATION_READ_COMMITTED;
        } catch (SQLException | RuntimeException unavailable) {
            return false;
        }
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private void recordAfterCommit(String operation, String outcome) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { record(operation, outcome); }
        });
    }

    private void record(String operation, String outcome) {
        try {
            metrics.counter("quizmaker.live.admission", "operation", operation, "outcome", outcome).increment();
        } catch (RuntimeException ignored) {
            // A failed metric cannot replace the domain outcome.
        }
    }

    private static byte[] digest(String credential) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(credential.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new LiveAdmissionException(UNAVAILABLE);
        }
    }
}
