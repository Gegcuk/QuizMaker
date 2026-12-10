package uk.gegc.quizmaker.features.live.application.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.StableResponseNormalizer;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException;
import uk.gegc.quizmaker.features.live.application.LiveRoundScoringService;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundScore;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundScore.OpeningWindow;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundScoringException;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundScoreRepository;
import uk.gegc.quizmaker.features.question.application.QuestionContractException;
import uk.gegc.quizmaker.features.question.application.QuestionContractRegistry;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.quiz.application.QuizLiveSourceService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionIntegrityException;
import uk.gegc.quizmaker.shared.transaction.EnlistedJdbcConnection;

import java.sql.SQLException;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.live.domain.model.LiveRoundScoringException.Reason.*;

@Service
public class LiveRoundScoringServiceImpl implements LiveRoundScoringService {
    private static final ObjectReader JSON = new ObjectMapper().reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final LiveRoundScoreRepository scores;
    private final QuizLiveSourceService source;
    private final QuestionContractRegistry contracts;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public LiveRoundScoringServiceImpl(LiveRoundScoreRepository scores, QuizLiveSourceService source,
                                       QuestionContractRegistry contracts, MeterRegistry metrics,
                                       PlatformTransactionManager transactions) {
        this.scores = scores;
        this.source = source;
        this.contracts = contracts;
        this.metrics = metrics;
        this.transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public Optional<LiveRoundScore> score(UUID acceptedResponseId) {
        var sample = Timer.start();
        try {
            if (acceptedResponseId == null) throw new LiveRoundScoringException(INVALID);
            requireWritableReadCommitted();
            return transaction.execute(status -> {
                try {
                    var outcome = scoreInTransaction(acceptedResponseId);
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCommit() { record(sample, outcome.metric()); }
                    });
                    return outcome.score();
                } catch (LiveRoundScoringException failure) {
                    throw new LiveRoundScoringException(failure.reason());
                } catch (RuntimeException failure) {
                    // This callback may roll back a joined transaction before the worker sees the failure.
                    throw new LiveRoundScoringException(UNAVAILABLE);
                }
            });
        } catch (LiveRoundScoringException failure) {
            record(sample, failure.reason().name().toLowerCase(Locale.ROOT));
            throw failure;
        } catch (DataAccessException | TransactionException failure) {
            record(sample, "unavailable");
            throw new LiveRoundScoringException(UNAVAILABLE);
        }
    }

    private Outcome scoreInTransaction(UUID responseId) {
        try {
            if (!scores.lockAcceptedResponse(responseId)) return new Outcome(Optional.empty(), "skipped");
            var saved = scores.find(responseId);
            if (saved.isPresent()) return new Outcome(saved, "replayed");

            var evidence = scores.acceptedEvidence(responseId).orElseThrow(() -> new LiveRoundScoringException(INVALID_EVIDENCE));
            var window = new OpeningWindow(evidence.openedAt(), evidence.deadline());
            if (window.fullDurationMicros() != evidence.roundSeconds() * 1_000_000L) {
                throw new LiveRoundScoringException(INVALID_EVIDENCE);
            }
            var bound = source.responseQuestion(evidence.revisionId(), evidence.itemId())
                    .orElseThrow(() -> new LiveRoundScoringException(INVALID_EVIDENCE));
            if (!bound.question().id().equals(evidence.questionRevisionId())
                    || !bound.binding().fingerprint().equals(evidence.bindingHash())) {
                throw new LiveRoundScoringException(INVALID_EVIDENCE);
            }
            var resolved = contracts.resolve(bound.binding());
            var response = JSON.readTree(evidence.normalizedResponse());
            resolved.response().validate(bound.question(), response);
            StableResponseNormalizer.validateAcceptedBinding(bound.question(), resolved, response);
            var points = resolved.scoring().score(bound.question(), response);
            var score = LiveRoundScore.v1(responseId, evidence.configurationVersion(), bound.binding().scoring(),
                    points, window, evidence.receivedAt());
            scores.append(score);
            return new Outcome(Optional.of(score), "scored");
        } catch (ContractResolutionException failure) {
            throw new LiveRoundScoringException(failure.reason() == ContractResolutionException.Reason.UNSUPPORTED_CONTRACT
                    ? UNSUPPORTED_VERSION : INVALID_EVIDENCE);
        } catch (JsonProcessingException | RevisionIntegrityException | QuestionContractException
                 | ResponseAcceptanceException failure) {
            throw new LiveRoundScoringException(INVALID_EVIDENCE);
        }
    }

    private void requireWritableReadCommitted() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) return;
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly() || !readCommitted()) {
            throw new LiveRoundScoringException(UNSUPPORTED_TRANSACTION);
        }
    }

    private boolean readCommitted() {
        Integer isolation = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
        if (isolation != null) return isolation == TransactionDefinition.ISOLATION_READ_COMMITTED;
        try {
            var connection = EnlistedJdbcConnection.find(transaction.getTransactionManager()).orElse(null);
            return connection != null && connection.getConnection().getTransactionIsolation() == TransactionDefinition.ISOLATION_READ_COMMITTED;
        } catch (SQLException | RuntimeException unavailable) {
            return false;
        }
    }

    private void record(Timer.Sample sample, String outcome) {
        try {
            sample.stop(metrics.timer("quizmaker.live.round.scoring", "outcome", outcome, "algorithm", "1"));
        } catch (RuntimeException ignored) {
            // Metrics must not change the scoring outcome.
        }
    }

    private record Outcome(Optional<LiveRoundScore> score, String metric) { }
}
