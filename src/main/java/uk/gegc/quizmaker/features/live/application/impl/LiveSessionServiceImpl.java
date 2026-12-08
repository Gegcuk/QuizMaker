package uk.gegc.quizmaker.features.live.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.live.application.LiveSessionService;
import uk.gegc.quizmaker.features.live.application.LiveTeamService;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession;
import uk.gegc.quizmaker.features.live.domain.model.LiveSessionException;
import uk.gegc.quizmaker.features.live.domain.repository.LiveSessionRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveTeamRepository;
import uk.gegc.quizmaker.features.question.application.QuestionContractException;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.quiz.application.QuizLiveSourceService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.shared.transaction.EnlistedJdbcConnection;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;

import static uk.gegc.quizmaker.features.live.domain.model.LiveSession.CREATED_VERSION;
import static uk.gegc.quizmaker.features.live.domain.model.LiveSessionException.Reason.*;

@Service
public class LiveSessionServiceImpl implements LiveSessionService {
    private final QuizLiveSourceService source;
    private final LiveSessionRepository sessions;
    private final LiveTeamRepository teams;
    private final boolean teamCreationEnabled;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final MeterRegistry metrics;

    public LiveSessionServiceImpl(QuizLiveSourceService source, LiveSessionRepository sessions,
                                  PlatformTransactionManager manager, Clock clock, MeterRegistry metrics,
                                  LiveTeamRepository teams,
                                  @Value("${" + LiveTeamService.INTERNAL_ENABLED + ":false}") boolean teamCreationEnabled) {
        this.source = source;
        this.sessions = sessions;
        this.teams = teams;
        this.teamCreationEnabled = teamCreationEnabled;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.clock = clock;
        this.metrics = metrics;
    }

    @Override
    public LiveSession create(Create command) {
        if (command == null || command.quizId() == null || command.revisionId() == null
                || command.commandId() == null || command.settings() == null) {
            throw new LiveSessionException(INVALID);
        }
        return execute("create", true, () -> {
            UUID host = host(command.quizId());
            var saved = sessions.findCreated(host, command.commandId()).orElse(null);
            if (saved != null) return created(saved, command, "replayed");
            if (command.settings().mode() == LiveSession.Mode.TEAM && !teamCreationEnabled) {
                throw new LiveSessionException(NOT_FOUND);
            }
            if (!source.hasPublishedFlatContent(command.quizId(), command.revisionId())) {
                throw new LiveSessionException(UNSUPPORTED_CONTENT);
            }
            try {
                source.prepareResponseContracts(command.quizId(), command.revisionId());
            } catch (ContractResolutionException failure) {
                throw new LiveSessionException(failure.reason() == ContractResolutionException.Reason.PERSISTENCE_UNAVAILABLE
                        ? UNAVAILABLE : UNSUPPORTED_CONTENT);
            } catch (PublicationException | QuestionContractException failure) {
                throw new LiveSessionException(UNAVAILABLE);
            }
            var candidate = new LiveSession(UUID.randomUUID(), host, command.quizId(), command.revisionId(),
                    command.settings(), CREATED_VERSION, sessions.currentTime(), null);
            saved = sessions.insertOrFindCreated(candidate, command.commandId());
            return created(saved, command, saved.id().equals(candidate.id()) ? "created" : "replayed");
        });
    }

    @Override
    public LiveSession start(Start command) {
        if (command == null || command.quizId() == null || command.sessionId() == null
                || command.commandId() == null || command.expectedVersion() < CREATED_VERSION) {
            throw new LiveSessionException(INVALID);
        }
        return execute("start", true, () -> {
            var saved = sessions.lockForStart(command.quizId(), command.sessionId(), host(command.quizId()))
                    .orElseThrow(() -> new LiveSessionException(NOT_FOUND));
            var session = saved.session();
            if (command.expectedVersion() != CREATED_VERSION) throw new LiveSessionException(CONFLICT);
            if (session.state() == LiveSession.State.STARTED) {
                if (!command.commandId().equals(saved.commandId())) throw new LiveSessionException(CONFLICT);
                return new Outcome(session, "replayed");
            }
            if (session.settings().mode() == LiveSession.Mode.TEAM) {
                var roster = teams.roster(session.id());
                if (!roster.locked() || !roster.covers(teams.activeMembers(session.id()), session.settings().teamCount())) {
                    throw new LiveSessionException(TEAM_ROSTER_NOT_READY);
                }
            }
            return new Outcome(sessions.start(session, command.commandId()), "started");
        });
    }

    @Override
    public LiveSession read(UUID quizId, UUID sessionId) {
        if (quizId == null || sessionId == null) throw new LiveSessionException(INVALID);
        return execute("read", false, () -> new Outcome(sessions.read(quizId, sessionId, host(quizId))
                .orElseThrow(() -> new LiveSessionException(NOT_FOUND)), "read"));
    }

    private UUID host(UUID quizId) {
        return source.lockHost(quizId).orElseThrow(() -> new LiveSessionException(NOT_FOUND));
    }

    private static Outcome created(LiveSession saved, Create command, String outcome) {
        if (!saved.quizId().equals(command.quizId()) || !saved.revisionId().equals(command.revisionId())
                || !saved.settings().equals(command.settings())) {
            throw new LiveSessionException(CONFLICT);
        }
        // The create acknowledgement is fixed even if the session has started since it was saved.
        return new Outcome(new LiveSession(saved.id(), saved.hostId(), saved.quizId(), saved.revisionId(),
                saved.settings(), CREATED_VERSION, saved.createdAt(), null), outcome);
    }

    private LiveSession execute(String operation, boolean write, Supplier<Outcome> work) {
        try {
            requireCompatibleTransaction(write);
            Outcome result = transaction.execute(status -> {
                var outcome = work.get();
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCommit() {
                        record(operation, outcome.metric(), outcome.session());
                    }
                });
                return outcome;
            });
            return result.session();
        } catch (LiveSessionException failure) {
            record(operation, failure.reason().name().toLowerCase(Locale.ROOT), null);
            throw failure;
        } catch (DataAccessException | TransactionException failure) {
            record(operation, "unavailable", null);
            throw new LiveSessionException(UNAVAILABLE);
        }
    }

    private void requireCompatibleTransaction(boolean write) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) return;
        if ((write && TransactionSynchronizationManager.isCurrentTransactionReadOnly()) || !isReadCommitted()) {
            throw new LiveSessionException(UNSUPPORTED_TRANSACTION);
        }
    }

    private boolean isReadCommitted() {
        Integer declared = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
        if (declared != null) return declared == TransactionDefinition.ISOLATION_READ_COMMITTED;
        // DEFAULT inherits the enlisted connection's isolation. A second connection
        // cannot establish the characteristics of the caller's snapshot.
        try {
            var connection = EnlistedJdbcConnection.find(transaction.getTransactionManager()).orElse(null);
            return connection != null
                    && connection.getConnection().getTransactionIsolation() == TransactionDefinition.ISOLATION_READ_COMMITTED;
        } catch (SQLException | RuntimeException unavailable) {
            return false;
        }
    }

    private void record(String operation, String outcome, LiveSession session) {
        try {
            metrics.counter("quizmaker.live.session", "operation", operation, "outcome", outcome,
                    "format", Integer.toString(LiveSession.Settings.VERSION)).increment();
            if (session != null && operation.equals("read")) {
                Instant enteredAt = session.startedAt() == null ? session.createdAt() : session.startedAt();
                long ageSeconds = Math.max(0, Duration.between(enteredAt, clock.instant()).getSeconds());
                metrics.summary("quizmaker.live.session.state.age.seconds", "state",
                        session.state().name().toLowerCase(Locale.ROOT)).record(ageSeconds);
            }
        } catch (RuntimeException ignored) {
            // Metrics cannot change a committed outcome or obscure a domain rejection.
        }
    }

    private record Outcome(LiveSession session, String metric) { }
}
