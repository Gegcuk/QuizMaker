package uk.gegc.quizmaker.features.live.application.impl;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.StableResponseNormalizer;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.ReceiptException;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import uk.gegc.quizmaker.features.live.application.LiveMembershipAuthority;
import uk.gegc.quizmaker.features.live.application.LiveResponseService;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveResponseException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress.Phase;
import uk.gegc.quizmaker.features.live.domain.repository.LiveResponseRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveResponseRepository.Receipt;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveScoringWorkRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveSessionRepository;
import uk.gegc.quizmaker.features.question.application.QuestionContractException;
import uk.gegc.quizmaker.features.question.application.QuestionContractRegistry;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.quiz.application.QuizLiveSourceService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionIntegrityException;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository.BoundQuestion;
import uk.gegc.quizmaker.shared.transaction.EnlistedJdbcConnection;

import static uk.gegc.quizmaker.features.live.domain.model.LiveResponseException.Reason.*;

@Service
public class LiveResponseServiceImpl implements LiveResponseService {
    private final LiveMembershipAuthority authority;
    private final LiveSessionRepository sessions;
    private final LiveRoundRepository rounds;
    private final LiveResponseRepository responses;
    private final LiveScoringWorkRepository scoringWork;
    private final QuizLiveSourceService source;
    private final QuestionContractRegistry contracts;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public LiveResponseServiceImpl(LiveMembershipAuthority authority, LiveSessionRepository sessions,
                                   LiveRoundRepository rounds, LiveResponseRepository responses,
                                   LiveScoringWorkRepository scoringWork,
                                   QuizLiveSourceService source, QuestionContractRegistry contracts,
                                   MeterRegistry metrics, PlatformTransactionManager manager) {
        this.authority = authority;
        this.sessions = sessions;
        this.rounds = rounds;
        this.responses = responses;
        this.scoringWork = scoringWork;
        this.source = source;
        this.contracts = contracts;
        this.metrics = metrics;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public Acknowledgement submit(UUID sessionId, Command command, String credential) {
        var sample = Timer.start();
        try {
            requireWritableReadCommitted();
            return transaction.execute(status -> {
                var outcome = submitInTransaction(sessionId, command, credential);
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCommit() { record(sample, outcome.metric()); }
                });
                return outcome.ack();
            });
        } catch (LiveResponseException failure) {
            record(sample, failure.reason().name().toLowerCase(Locale.ROOT));
            throw failure;
        } catch (DataAccessException | TransactionException | LiveRoundException
                 | RevisionIntegrityException | ContractResolutionException failure) {
            record(sample, "unavailable");
            throw new LiveResponseException(UNAVAILABLE);
        }
    }

    private Outcome submitInTransaction(UUID sessionId, Command command, String credential) {
        if (sessionId == null || command == null || command.commandId() == null || command.itemId() == null
                || command.roundNumber() < 1 || command.expectedRoundVersion() < 0
                || command.response() == null || !command.response().isObject()) {
            throw new LiveResponseException(INVALID);
        }

        // Sample the same MySQL clock as round opening, before any account, session or member lock.
        Instant receivedAt = sessions.currentTime();
        var member = activeMember(sessionId, credential);
        QuestionType type = questionType(command);
        var stable = validateShape(command, type);
        String hash = fingerprint(command);
        var saved = responses.receipt(sessionId, member.id(), command.commandId()).orElse(null);
        if (saved != null) {
            if (!saved.commandHash().equals(hash)) throw new LiveResponseException(COMMAND_CONFLICT);
            return new Outcome(saved.acknowledgement(), "replayed");
        }

        var transition = rounds.latest(sessionId).orElseThrow(() -> new LiveResponseException(WINDOW_CLOSED));
        var progress = transition.progress();
        if (!progress.includes(member.eligibility())) throw new LiveResponseException(WINDOW_CLOSED);
        var round = progress.round();
        if (round.number() != command.roundNumber() || !round.itemId().equals(command.itemId())) {
            throw new LiveResponseException(ROUND_CONFLICT);
        }
        if (responses.hasResponse(sessionId, member.id(), round.number())) {
            throw new LiveResponseException(COMMAND_CONFLICT);
        }
        if (progress.phase() != Phase.OPEN || receivedAt.isBefore(round.openedAt())
                || !receivedAt.isBefore(round.deadline())) {
            throw new LiveResponseException(WINDOW_CLOSED);
        }
        if (progress.version() != command.expectedRoundVersion()) throw new LiveResponseException(ROUND_CONFLICT);

        var bound = source.responseQuestion(transition.revisionId(), round.itemId())
                .orElseThrow(() -> new LiveResponseException(UNAVAILABLE));
        String normalized = normalize(type, stable, bound);
        var ack = new Acknowledgement(UUID.randomUUID(), round.number(), progress.version(), round.itemId(), receivedAt);
        responses.append(sessionId, member.id(), command.commandId(), new Receipt(hash, ack), bound.binding(), normalized);
        scoringWork.enqueue(ack.responseId());
        return new Outcome(ack, "accepted");
    }

    private LiveMembershipAuthority.ActiveMember activeMember(UUID sessionId, String credential) {
        try {
            return authority.lockForResponse(sessionId, credential);
        } catch (LiveAdmissionException failure) {
            throw new LiveResponseException(switch (failure.reason()) {
                case UNAUTHENTICATED -> UNAUTHENTICATED;
                case NOT_FOUND -> NOT_FOUND;
                default -> UNAVAILABLE;
            });
        }
    }

    private static QuestionType questionType(Command command) {
        try {
            return QuestionType.valueOf(command.response().path("type").asText());
        } catch (IllegalArgumentException invalid) {
            throw new LiveResponseException(INVALID);
        }
    }

    private static ObjectNode validateShape(Command command, QuestionType type) {
        try {
            return StableResponseNormalizer.canonical(type, command.response());
        } catch (ResponseAcceptanceException invalid) {
            throw new LiveResponseException(INVALID);
        }
    }

    private static String fingerprint(Command command) {
        try {
            var input = JsonNodeFactory.instance.objectNode()
                    .put("roundNumber", command.roundNumber())
                    .put("roundVersion", command.expectedRoundVersion())
                    .put("itemId", command.itemId().toString());
            input.set("response", command.response());
            return CanonicalCommandInput.fingerprint(1, input).digest();
        } catch (ReceiptException invalid) {
            throw new LiveResponseException(INVALID);
        }
    }

    private String normalize(QuestionType submittedType, ObjectNode stable, BoundQuestion bound) {
        var resolved = contracts.resolve(bound.binding());
        try {
            // Establish stored question integrity before attributing validation errors to the caller.
            resolved.response().optionLayout(bound.question());
        } catch (QuestionContractException invalidQuestion) {
            throw new LiveResponseException(UNAVAILABLE);
        }
        if (bound.question().type() != submittedType) throw new LiveResponseException(INVALID);
        try {
            return StableResponseNormalizer.bind(bound.question(), resolved, stable).toString();
        } catch (QuestionContractException invalid) {
            throw new LiveResponseException(INVALID);
        } catch (ResponseAcceptanceException failure) {
            throw new LiveResponseException(failure.reason() == ResponseAcceptanceException.Reason.INVALID_INPUT
                    ? INVALID : UNAVAILABLE);
        }
    }

    private void requireWritableReadCommitted() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) return;
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly() || !readCommitted()) {
            throw new LiveResponseException(UNAVAILABLE);
        }
    }

    private boolean readCommitted() {
        Integer isolation = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
        if (isolation != null) return isolation == TransactionDefinition.ISOLATION_READ_COMMITTED;
        try {
            var connection = EnlistedJdbcConnection.find(transaction.getTransactionManager()).orElse(null);
            return connection != null && connection.getConnection().getTransactionIsolation()
                    == TransactionDefinition.ISOLATION_READ_COMMITTED;
        } catch (SQLException | RuntimeException unavailable) {
            return false;
        }
    }

    private void record(Timer.Sample sample, String outcome) {
        try {
            sample.stop(metrics.timer("quizmaker.live.response", "outcome", outcome, "format", "1"));
        } catch (RuntimeException ignored) {
            // Telemetry is independent of the accepted response.
        }
    }

    private record Outcome(Acknowledgement ack, String metric) { }
}
