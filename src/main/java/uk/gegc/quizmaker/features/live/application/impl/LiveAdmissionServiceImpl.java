package uk.gegc.quizmaker.features.live.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.live.application.LiveAdmissionService;
import uk.gegc.quizmaker.features.live.application.LiveMembershipAuthority;
import uk.gegc.quizmaker.features.live.application.LiveMembershipService;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveMembershipEnd;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundEligibility;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress.Phase;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.Mode;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.State;
import uk.gegc.quizmaker.features.live.domain.repository.LiveAdmissionRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveAdmissionRepository.Lobby;
import uk.gegc.quizmaker.features.live.domain.repository.LiveAdmissionRepository.LobbyLock;
import uk.gegc.quizmaker.features.live.domain.repository.LiveAdmissionRepository.Receipt;
import uk.gegc.quizmaker.features.live.domain.repository.LiveAdmissionRepository.Termination;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveSessionRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveTeamRepository;
import uk.gegc.quizmaker.features.quiz.application.QuizLiveSourceService;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import uk.gegc.quizmaker.shared.transaction.EnlistedJdbcConnection;

import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.*;

@Service
public class LiveAdmissionServiceImpl implements LiveAdmissionService, LiveMembershipService, LiveMembershipAuthority {
    private static final Pattern CREDENTIAL = Pattern.compile("[A-Za-z0-9_-]{43}");
    private final SecureRandom random = new SecureRandom();
    private final LiveAdmissionRepository admissions;
    private final LiveSessionRepository sessions;
    private final LiveTeamRepository teams;
    private final LiveRoundRepository rounds;
    private final QuizLiveSourceService source;
    private final AuthenticatedUserLookup users;
    private final ObjectProvider<LiveJoinQuota> quota;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public LiveAdmissionServiceImpl(LiveAdmissionRepository admissions, LiveSessionRepository sessions,
                                    LiveRoundRepository rounds, QuizLiveSourceService source, AuthenticatedUserLookup users,
                                    ObjectProvider<LiveJoinQuota> quota, MeterRegistry metrics,
                                    PlatformTransactionManager manager, LiveTeamRepository teams) {
        this.admissions = admissions;
        this.sessions = sessions;
        this.teams = teams;
        this.rounds = rounds;
        this.source = source;
        this.users = users;
        this.quota = quota;
        this.metrics = metrics;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public IssuedGrant issue(UUID quizId, UUID sessionId, String participantUsername, Instant expiresAt) {
        if (quizId == null || sessionId == null || !validUsername(participantUsername) || expiresAt == null) {
            throw new LiveAdmissionException(INVALID);
        }
        return execute("issue", () -> {
            if (lockHostSession(quizId, sessionId).state() != State.CREATED) throw new LiveAdmissionException(CLOSED);
            Instant expiry = expiresAt.truncatedTo(ChronoUnit.MICROS);
            UUID participant = users.findActiveUserId(participantUsername)
                    .orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            String credential = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            UUID id = UUID.randomUUID();
            if (!admissions.insertGrantIfUnexpired(id, sessionId, participant, digest(credential), expiry)) {
                throw new LiveAdmissionException(INVALID);
            }
            recordAfterCommit("issue", "issued");
            return new IssuedGrant(id, credential, expiry);
        });
    }

    @Override
    public void revoke(UUID quizId, UUID sessionId, UUID grantId) {
        if (quizId == null || sessionId == null || grantId == null) throw new LiveAdmissionException(INVALID);
        execute("revoke", () -> {
            lockHostSession(quizId, sessionId);
            if (!admissions.revokeGrant(sessionId, grantId)) throw new LiveAdmissionException(NOT_FOUND);
            recordAfterCommit("revoke", "revoked");
            return null;
        });
    }

    @Override
    public Membership join(UUID sessionId, UUID commandId, String credential) {
        return join(sessionId, commandId, credential, Mode.INDIVIDUAL);
    }

    @Override
    public Membership joinTeam(UUID sessionId, UUID commandId, String credential) {
        return join(sessionId, commandId, credential, Mode.TEAM);
    }

    private Membership join(UUID sessionId, UUID commandId, String credential, Mode mode) {
        if (sessionId == null || commandId == null) throw new LiveAdmissionException(INVALID);
        return observe("join", () -> {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                // Participate before validation so a caught denial marks the caller's transaction rollback-only.
                return transaction.execute(status -> joinLocked(sessionId, commandId, prepareJoin(credential), mode));
            }
            // A standalone request releases its account lookup and quota connections before locking the lobby.
            var prepared = prepareJoin(credential);
            return transaction.execute(status -> joinLocked(sessionId, commandId, prepared, mode));
        });
    }

    @Override
    public ActiveMembership reconnect(UUID sessionId, String credential) {
        return reconnect(sessionId, credential, Mode.INDIVIDUAL);
    }

    @Override
    public ActiveMembership reconnectTeam(UUID sessionId, String credential) {
        return reconnect(sessionId, credential, Mode.TEAM);
    }

    private ActiveMembership reconnect(UUID sessionId, String credential, Mode mode) {
        if (sessionId == null) throw new LiveAdmissionException(INVALID);
        return execute("reconnect", () -> {
            var membership = lockParticipantMembership(sessionId, credential, LobbyLock.SHARED, mode, false).receipt();
            if (membership.termination() != null) throw new LiveAdmissionException(NOT_FOUND);
            requireOngoingSession(sessionId);
            recordAfterCommit("reconnect", "resumed");
            return new ActiveMembership(membership.id(), membership.admittedAt(), membership.version());
        });
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ActiveMember lockForResponse(UUID sessionId, String credential) {
        var membership = lockParticipantMembership(sessionId, credential, LobbyLock.SHARED, Mode.INDIVIDUAL, true).receipt();
        if (membership.termination() != null) throw new LiveAdmissionException(NOT_FOUND);
        return new ActiveMember(membership.id(), membership.eligibility());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public SnapshotMember lockForSnapshot(UUID sessionId, String credential) {
        return observe("snapshot", () -> {
            var membership = lockParticipantMembership(sessionId, credential, LobbyLock.SHARED, Mode.INDIVIDUAL, false);
            if (membership.receipt().termination() != null) throw new LiveAdmissionException(NOT_FOUND);
            return new SnapshotMember(membership.receipt().id(), membership.lobby().state(),
                    membership.receipt().eligibility());
        });
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public RosterMember lockForRoster(UUID sessionId, String credential) {
        // Authenticate the grant and membership before reporting corrupt session settings.
        var member = lockParticipantMembership(sessionId, credential, LobbyLock.SHARED, lobby -> true, false);
        if (member.receipt().termination() != null) throw new LiveAdmissionException(NOT_FOUND);
        var lobby = member.lobby();
        if (lobby.configVersion() != LiveSession.Settings.VERSION) throw new LiveAdmissionException(UNAVAILABLE);
        if (lobby.state() == State.STARTED) requireOngoingSession(sessionId);
        return new RosterMember(member.receipt().id(), lobby.state(), requireMode(lobby), lobby.capacity(), lobby.teamCount());
    }

    @Override
    public EndedMembership leave(UUID sessionId, Command command, String credential) {
        return leave(sessionId, command, credential, Mode.INDIVIDUAL);
    }

    @Override
    public EndedMembership leaveTeam(UUID sessionId, Command command, String credential) {
        return leave(sessionId, command, credential, Mode.TEAM);
    }

    private EndedMembership leave(UUID sessionId, Command command, String credential, Mode mode) {
        validateMembershipCommand(sessionId, command);
        return execute("leave", () -> {
            var membership = lockParticipantMembership(sessionId, credential, LobbyLock.EXCLUSIVE, mode, false);
            return end(sessionId, membership.receipt(), command, membership.participantId(), LiveMembershipEnd.LEFT);
        });
    }

    @Override
    public EndedMembership remove(UUID quizId, UUID sessionId, UUID membershipId, Command command) {
        return remove(quizId, sessionId, membershipId, command, Mode.INDIVIDUAL);
    }

    @Override
    public EndedMembership removeFromTeam(UUID quizId, UUID sessionId, UUID membershipId, Command command) {
        return remove(quizId, sessionId, membershipId, command, Mode.TEAM);
    }

    private EndedMembership remove(UUID quizId, UUID sessionId, UUID membershipId, Command command, Mode mode) {
        validateMembershipCommand(sessionId, command);
        if (quizId == null || membershipId == null) throw new LiveAdmissionException(INVALID);
        return execute("remove", () -> {
            var session = lockHostSession(quizId, sessionId);
            if (session.settings().mode() != mode) throw new LiveAdmissionException(NOT_FOUND);
            var membership = admissions.receiptByMembership(sessionId, membershipId)
                    .orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
            return end(sessionId, membership, command, session.hostId(), LiveMembershipEnd.REMOVED);
        });
    }

    private ParticipantMembership lockParticipantMembership(UUID sessionId, String credential, LobbyLock lock,
                                                            Mode mode, boolean lockMember) {
        return lockParticipantMembership(sessionId, credential, lock, lobby -> requireMode(lobby) == mode, lockMember);
    }

    private ParticipantMembership lockParticipantMembership(UUID sessionId, String credential, LobbyLock lock,
                                                            Predicate<Lobby> allowedLobby, boolean lockMember) {
        String username = participantUsername();
        byte[] credentialDigest = checkedDigest(credential);
        UUID participant = users.lockActiveUserId(username).orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
        var lobby = lockLobby(sessionId, lock, allowedLobby);
        var grant = currentGrant(sessionId, participant, credentialDigest);
        var candidate = lockMember ? admissions.lockReceipt(sessionId, participant)
                : admissions.receipt(sessionId, participant);
        var receipt = candidate.filter(member -> member.grantId().equals(grant.id()))
                .orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
        // The shared session lock prevents revocation, but the grant can expire while waiting for the member.
        if (lockMember && !grant.expiresAt().isAfter(sessions.currentTime())) {
            throw new LiveAdmissionException(NOT_FOUND);
        }
        return new ParticipantMembership(participant, receipt, lobby);
    }

    private EndedMembership end(UUID sessionId, Receipt membership, Command command, UUID actor,
                               LiveMembershipEnd reason) {
        String operation = reason == LiveMembershipEnd.LEFT ? "leave" : "remove";
        var terminal = membership.termination();
        if (terminal != null) {
            if (reason == LiveMembershipEnd.LEFT && terminal.reason() != LiveMembershipEnd.LEFT) {
                throw new LiveAdmissionException(NOT_FOUND);
            }
            if (!terminal.commandId().equals(command.commandId()) || !terminal.actorId().equals(actor)
                    || terminal.reason() != reason || command.expectedVersion() != Receipt.ADMITTED_VERSION) {
                throw new LiveAdmissionException(COMMAND_CONFLICT);
            }
            recordAfterCommit(operation, "replayed");
            return new EndedMembership(membership.id(), membership.version(), terminal.reason(), terminal.endedAt());
        }
        long roundVersion = requireOngoingSession(sessionId);
        if (command.expectedVersion() != membership.version()) throw new LiveAdmissionException(COMMAND_CONFLICT);
        Instant now = sessions.currentTime();
        Instant endedAt = now.isBefore(membership.admittedAt()) ? membership.admittedAt() : now;
        var termination = new Termination(command.commandId(), actor, reason, endedAt);
        if (!admissions.endMembership(sessionId, membership.id(), termination, roundVersion)) {
            throw new LiveAdmissionException(COMMAND_CONFLICT);
        }
        recordAfterCommit(operation, "committed");
        return new EndedMembership(membership.id(), Receipt.ENDED_VERSION, reason, endedAt);
    }

    private long requireOngoingSession(UUID sessionId) {
        var progress = latestRoundProgress(sessionId).orElse(null);
        if (progress == null) return LiveSession.CREATED_VERSION;
        if (progress.phase() == Phase.FINISHED) throw new LiveAdmissionException(NOT_FOUND);
        return progress.version();
    }

    private Optional<LiveRoundProgress> latestRoundProgress(UUID sessionId) {
        try {
            return rounds.latest(sessionId).map(LiveRoundRepository.Transition::progress);
        } catch (LiveRoundException failure) {
            throw new LiveAdmissionException(UNAVAILABLE);
        }
    }

    private static void validateMembershipCommand(UUID sessionId, Command command) {
        if (sessionId == null || command == null || command.commandId() == null || command.expectedVersion() < 0) {
            throw new LiveAdmissionException(INVALID);
        }
    }

    private PreparedJoin prepareJoin(String credential) {
        String username = participantUsername();
        UUID participant = admitQuota(username);
        return new PreparedJoin(username, participant, checkedDigest(credential));
    }

    private static byte[] checkedDigest(String credential) {
        if (credential == null || credential.length() != 43 || !CREDENTIAL.matcher(credential).matches()) {
            throw new LiveAdmissionException(NOT_FOUND);
        }
        return digest(credential);
    }

    private UUID admitQuota(String username) {
        var limiter = quota.getIfAvailable();
        if (limiter == null) return null;
        UUID participant = users.findActiveUserId(username)
                .orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
        limiter.admit(participant);
        return participant;
    }

    private Membership joinLocked(UUID sessionId, UUID commandId, PreparedJoin prepared, Mode mode) {
        UUID participant = users.lockActiveUserId(prepared.username())
                .orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
        if (prepared.meteredParticipant() != null && !prepared.meteredParticipant().equals(participant)) {
            throw new LiveAdmissionException(NOT_FOUND);
        }
        var lobby = lockLobby(sessionId, LobbyLock.EXCLUSIVE, candidate -> requireMode(candidate) == mode);
        // Read the MySQL clock after taking the lobby lock, including after any wait.
        var grant = currentGrant(sessionId, participant, prepared.credentialDigest());

        var existing = admissions.receipt(sessionId, participant).orElse(null);
        if (existing != null) {
            if (existing.termination() != null) throw new LiveAdmissionException(NOT_FOUND);
            if (!existing.commandId().equals(commandId) || !existing.grantId().equals(grant.id())) {
                throw new LiveAdmissionException(COMMAND_CONFLICT);
            }
            recordAfterCommit("join", "replayed");
            return new Membership(existing.id(), existing.admittedAt());
        }
        Instant admittedAt = grant.checkedAt().isBefore(lobby.createdAt()) ? lobby.createdAt() : grant.checkedAt();
        // Older lobbies may have creation timestamps from a JVM clock ahead of MySQL.
        if (!grant.expiresAt().isAfter(admittedAt)) throw new LiveAdmissionException(NOT_FOUND);
        Long admittedRoundVersion = admissionRoundVersion(sessionId, lobby, mode);
        int occupied = admissions.occupiedSeats(sessionId);
        if (occupied >= lobby.capacity()) throw new LiveAdmissionException(FULL);
        var eligibility = new LiveRoundEligibility(admittedAt, admittedRoundVersion);
        var receipt = new Receipt(UUID.randomUUID(), grant.id(), commandId, eligibility, Receipt.ADMITTED_VERSION, null);
        admissions.insertMembership(sessionId, participant, receipt);
        afterCommit(() -> {
            record("join", "admitted");
            recordOccupancy((occupied + 1.0) / lobby.capacity());
        });
        return new Membership(receipt.id(), receipt.admittedAt());
    }

    private Long admissionRoundVersion(UUID sessionId, Lobby lobby, Mode mode) {
        if (mode == Mode.TEAM) {
            if (lobby.state() != State.CREATED || teams.locked(sessionId)) throw new LiveAdmissionException(CLOSED);
            return null;
        }
        if (lobby.state() == State.CREATED) return LiveSession.CREATED_VERSION;

        // The exclusive session lock serializes this observation with round opening and close.
        var progress = latestRoundProgress(sessionId).orElse(null);
        if (progress == null) return LiveSession.STARTED_VERSION;
        if (progress.phase() == Phase.FINISHED) throw new LiveAdmissionException(CLOSED);
        return progress.version();
    }

    private LiveAdmissionRepository.Grant currentGrant(UUID sessionId, UUID participant, byte[] credentialDigest) {
        return admissions.grant(sessionId, participant, credentialDigest)
                .filter(grant -> grant.revokedAt() == null && grant.expiresAt().isAfter(grant.checkedAt()))
                .orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
    }

    private Lobby lockLobby(UUID sessionId, LobbyLock lock, Predicate<Lobby> allowedLobby) {
        return admissions.lockLobby(sessionId, lock).filter(allowedLobby)
                .orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
    }

    private static Mode requireMode(Lobby lobby) {
        return lobby.mode().orElseThrow(() -> new LiveAdmissionException(UNAVAILABLE));
    }

    private LiveSession lockHostSession(UUID quizId, UUID sessionId) {
        UUID host = source.lockHost(quizId).orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
        return sessions.lockForStart(quizId, sessionId, host).orElseThrow(() -> new LiveAdmissionException(NOT_FOUND))
                .session();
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
        return observe(operation, () -> transaction.execute(status -> work.get()));
    }

    private <T> T observe(String operation, Supplier<T> work) {
        try {
            if (TransactionSynchronizationManager.isActualTransactionActive()
                    && (TransactionSynchronizationManager.isCurrentTransactionReadOnly() || !isReadCommitted())) {
                throw new LiveAdmissionException(UNSUPPORTED_TRANSACTION);
            }
            return work.get();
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

    private void recordAfterCommit(String operation, String outcome) {
        afterCommit(() -> record(operation, outcome));
    }

    private void afterCommit(Runnable action) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { action.run(); }
        });
    }

    private void recordOccupancy(double ratio) {
        try {
            metrics.summary("quizmaker.live.lobby.occupancy.ratio").record(ratio);
        } catch (RuntimeException ignored) {
            // Observation cannot change a committed admission.
        }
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

    private record PreparedJoin(String username, UUID meteredParticipant, byte[] credentialDigest) { }

    private record ParticipantMembership(UUID participantId, Receipt receipt, Lobby lobby) { }
}
