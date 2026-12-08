package uk.gegc.quizmaker.features.live.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.live.application.LiveTeamService;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession;
import uk.gegc.quizmaker.features.live.domain.model.LiveSessionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveTeamRoster;
import uk.gegc.quizmaker.features.live.domain.repository.LiveSessionRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveTeamRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveTeamRepository.Intent;
import uk.gegc.quizmaker.features.live.domain.repository.LiveTeamRepository.Operation;
import uk.gegc.quizmaker.features.live.domain.repository.LiveTeamRepository.SavedCommand;
import uk.gegc.quizmaker.features.quiz.application.QuizLiveSourceService;
import uk.gegc.quizmaker.shared.transaction.EnlistedJdbcConnection;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.Supplier;

import static uk.gegc.quizmaker.features.live.domain.model.LiveSessionException.Reason.*;

@Service
public class LiveTeamServiceImpl implements LiveTeamService {
    private final SecureRandom random = new SecureRandom();
    private final QuizLiveSourceService quizzes;
    private final LiveSessionRepository sessions;
    private final LiveTeamRepository teams;
    private final TransactionTemplate transaction;
    private final MeterRegistry metrics;

    public LiveTeamServiceImpl(QuizLiveSourceService quizzes, LiveSessionRepository sessions, LiveTeamRepository teams,
                               PlatformTransactionManager manager, MeterRegistry metrics) {
        this.quizzes = quizzes;
        this.sessions = sessions;
        this.teams = teams;
        this.metrics = metrics;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public View read(UUID quizId, UUID sessionId) {
        validateScope(quizId, sessionId);
        return execute("read", false, () -> {
            var lobby = hostLobby(quizId, sessionId, false);
            var roster = checkedRoster(lobby);
            if (!roster.locked() && !roster.assignments().isEmpty()) {
                roster = new LiveTeamRoster(roster.version(), false, activeAssignments(roster, teams.activeMembers(sessionId)));
            }
            return new View(lobby.settings().teamCount(), roster);
        });
    }

    @Override
    public Receipt assign(Command command, UUID membershipId, int teamNumber) {
        if (membershipId == null || teamNumber < 1 || teamNumber > 500) throw new LiveSessionException(INVALID);
        return mutate(command, Operation.ASSIGN, membershipId, teamNumber);
    }

    @Override
    public Receipt allocateRandomly(Command command) {
        return mutate(command, Operation.ALLOCATE, null, null);
    }

    @Override
    public Receipt lock(Command command) {
        return mutate(command, Operation.LOCK, null, null);
    }

    private Receipt mutate(Command command, Operation operation, UUID member, Integer team) {
        if (command == null || command.commandId() == null || command.expectedVersion() < 0
                || command.expectedVersion() == Long.MAX_VALUE) throw new LiveSessionException(INVALID);
        validateScope(command.quizId(), command.sessionId());
        String label = operation.name().toLowerCase(Locale.ROOT);
        return execute(label, true, () -> {
            var lobby = hostLobby(command.quizId(), command.sessionId(), true);
            var intent = new Intent(lobby.hostId(), operation, command.expectedVersion(), member, team);
            var saved = teams.receipt(lobby.id(), command.commandId()).orElse(null);
            if (saved != null) {
                if (!saved.intent().equals(intent)) throw new LiveSessionException(CONFLICT);
                validateAllocation(saved.allocation(), lobby.settings().teamCount());
                observeCommit(label, "replayed");
                return receipt(saved);
            }
            var roster = checkedRoster(lobby);
            if (lobby.state() != LiveSession.State.CREATED || roster.locked() || roster.version() != command.expectedVersion()) {
                throw new LiveSessionException(CONFLICT);
            }
            var active = teams.activeMembers(lobby.id());
            int teamCount = lobby.settings().teamCount();
            long version = roster.version() + 1;
            Map<UUID, Integer> allocation = Map.of();
            switch (operation) {
                case ASSIGN -> {
                    if (team > teamCount) throw new LiveSessionException(INVALID);
                    if (!active.contains(member)) throw new LiveSessionException(NOT_FOUND);
                    teams.advance(lobby.id(), version, false);
                    teams.assign(lobby.id(), member, team);
                }
                case ALLOCATE -> {
                    allocation = allocate(active, teamCount, random);
                    teams.advance(lobby.id(), version, false);
                    teams.replaceAssignments(lobby.id(), allocation);
                }
                case LOCK -> {
                    if (!roster.covers(active, teamCount)) throw new LiveSessionException(TEAM_ROSTER_NOT_READY);
                    teams.advance(lobby.id(), version, true);
                    if (roster.assignments().size() != active.size()) {
                        teams.replaceAssignments(lobby.id(), activeAssignments(roster, active));
                    }
                }
            }
            var committed = new SavedCommand(intent, allocation);
            teams.saveReceipt(lobby.id(), command.commandId(), committed);
            observeCommit(label, "committed");
            return receipt(committed);
        });
    }

    static Map<UUID, Integer> allocate(List<UUID> active, int teamCount, Random random) {
        if (active.size() < teamCount) throw new LiveSessionException(TEAM_ROSTER_NOT_READY);
        var shuffled = new ArrayList<>(active);
        Collections.shuffle(shuffled, random);
        Map<UUID, Integer> assignment = new HashMap<>();
        for (int index = 0; index < shuffled.size(); index++) {
            assignment.put(shuffled.get(index), index % teamCount + 1);
        }
        return assignment;
    }

    private LiveSession hostLobby(UUID quizId, UUID sessionId, boolean write) {
        UUID host = quizzes.lockHost(quizId).orElseThrow(() -> new LiveSessionException(NOT_FOUND));
        var lobby = write ? sessions.lockForStart(quizId, sessionId, host).map(LiveSessionRepository.StartState::session)
                : sessions.lockForHostSnapshot(quizId, sessionId, host);
        return lobby.filter(session -> session.settings().mode() == LiveSession.Mode.TEAM)
                .orElseThrow(() -> new LiveSessionException(NOT_FOUND));
    }

    private LiveTeamRoster checkedRoster(LiveSession lobby) {
        var roster = teams.roster(lobby.id());
        validateAllocation(roster.assignments(), lobby.settings().teamCount());
        return roster;
    }

    private static void validateAllocation(Map<UUID, Integer> allocation, int count) {
        if (allocation.size() > 500 || allocation.values().stream().anyMatch(team -> team < 1 || team > count)) {
            throw new LiveSessionException(UNAVAILABLE);
        }
    }

    private static Map<UUID, Integer> activeAssignments(LiveTeamRoster roster, List<UUID> active) {
        Map<UUID, Integer> result = new HashMap<>();
        for (UUID member : active) {
            Integer team = roster.assignments().get(member);
            if (team != null) result.put(member, team);
        }
        return result;
    }

    private static Receipt receipt(SavedCommand saved) {
        return new Receipt(saved.intent().expectedVersion() + 1, saved.intent().operation() == Operation.LOCK, saved.allocation());
    }

    private static void validateScope(UUID quizId, UUID sessionId) {
        if (quizId == null || sessionId == null) throw new LiveSessionException(INVALID);
    }

    private <T> T execute(String operation, boolean write, Supplier<T> work) {
        try {
            if (TransactionSynchronizationManager.isActualTransactionActive()
                    && ((write && TransactionSynchronizationManager.isCurrentTransactionReadOnly()) || !isReadCommitted())) {
                throw new LiveSessionException(UNSUPPORTED_TRANSACTION);
            }
            return transaction.execute(status -> work.get());
        } catch (LiveSessionException failure) {
            record(operation, failure.reason().name().toLowerCase(Locale.ROOT));
            throw failure;
        } catch (DataAccessException | TransactionException failure) {
            record(operation, "unavailable");
            throw new LiveSessionException(UNAVAILABLE);
        }
    }

    private boolean isReadCommitted() {
        Integer isolation = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
        if (isolation != null) return isolation == TransactionDefinition.ISOLATION_READ_COMMITTED;
        try {
            var enlisted = EnlistedJdbcConnection.find(transaction.getTransactionManager()).orElse(null);
            return enlisted != null && enlisted.getConnection().getTransactionIsolation() == Connection.TRANSACTION_READ_COMMITTED;
        } catch (SQLException | RuntimeException unavailable) {
            return false;
        }
    }

    private void observeCommit(String operation, String outcome) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { record(operation, outcome); }
        });
    }

    private void record(String operation, String outcome) {
        try {
            metrics.counter("quizmaker.live.team.roster", "operation", operation, "outcome", outcome).increment();
        } catch (RuntimeException ignored) {
            // Observation cannot replace the command outcome.
        }
    }
}
