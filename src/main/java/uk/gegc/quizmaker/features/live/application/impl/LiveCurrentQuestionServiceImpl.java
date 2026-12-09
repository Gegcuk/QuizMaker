package uk.gegc.quizmaker.features.live.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.live.application.LiveCurrentQuestionService;
import uk.gegc.quizmaker.features.live.application.LiveMembershipAuthority;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress.Phase;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress.Round;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.State;
import uk.gegc.quizmaker.features.live.domain.model.LiveSessionException;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveSessionRepository;
import uk.gegc.quizmaker.features.question.application.QuestionContractException;
import uk.gegc.quizmaker.features.question.application.QuestionContractRegistry;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;
import uk.gegc.quizmaker.features.quiz.application.QuizLiveSourceService;
import uk.gegc.quizmaker.shared.transaction.EnlistedJdbcConnection;

import java.sql.SQLException;
import java.util.Locale;
import java.util.UUID;

import static org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED;
import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.*;

@Service
public class LiveCurrentQuestionServiceImpl implements LiveCurrentQuestionService {
    private final LiveMembershipAuthority memberships;
    private final LiveSessionRepository sessions;
    private final LiveRoundRepository rounds;
    private final QuizLiveSourceService quizzes;
    private final QuestionContractRegistry contracts;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public LiveCurrentQuestionServiceImpl(LiveMembershipAuthority memberships, LiveSessionRepository sessions,
                                          LiveRoundRepository rounds, QuizLiveSourceService quizzes,
                                          QuestionContractRegistry contracts, MeterRegistry metrics,
                                          PlatformTransactionManager manager) {
        this.memberships = memberships;
        this.sessions = sessions;
        this.rounds = rounds;
        this.quizzes = quizzes;
        this.contracts = contracts;
        this.metrics = metrics;
        this.transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(ISOLATION_READ_COMMITTED);
    }

    @Override
    public Question read(UUID sessionId, long roundVersion, UUID itemId, String credential) {
        try {
            if (sessionId == null || itemId == null || roundVersion < 0) throw new LiveAdmissionException(INVALID);
            requireCompatibleTransaction();
            var question = transaction.execute(status -> project(sessionId, roundVersion, itemId, credential));
            record("read", question.type().name());
            return question;
        } catch (LiveAdmissionException failure) {
            record(failure.reason().name().toLowerCase(Locale.ROOT), "none");
            throw failure;
        } catch (LiveRoundException | LiveSessionException | DataAccessException | TransactionException failure) {
            record("unavailable", "none");
            throw new LiveAdmissionException(UNAVAILABLE);
        }
    }

    private Question project(UUID sessionId, long roundVersion, UUID itemId, String credential) {
        // The shared session lock keeps the grant, membership and round phase stable through this read.
        var member = memberships.lockForSnapshot(sessionId, credential);
        if (member.sessionState() != State.STARTED) throw new LiveAdmissionException(NOT_FOUND);
        var transition = rounds.latest(sessionId).orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
        var progress = transition.progress();
        if (progress.phase() != Phase.OPEN || progress.version() != roundVersion
                || !progress.includes(member.eligibility()) || !itemId.equals(progress.round().itemId())) {
            throw new LiveAdmissionException(NOT_FOUND);
        }
        var round = progress.round();
        requireCurrentWindow(round);
        var question = presentation(transition.revisionId(), round, roundVersion);
        requireCurrentWindow(round);
        return question;
    }

    private void requireCurrentWindow(Round round) {
        var time = sessions.currentTime();
        if (time.isBefore(round.openedAt()) || !time.isBefore(round.deadline())) {
            throw new LiveAdmissionException(NOT_FOUND);
        }
    }

    private Question presentation(UUID revisionId, Round round, long roundVersion) {
        try {
            var bound = quizzes.responseQuestion(revisionId, round.itemId())
                    .orElseThrow(() -> new LiveAdmissionException(UNAVAILABLE));
            var question = bound.question();
            var format = supportedFormat(question.type());
            if (question.attachmentAssetId() != null || question.attachmentUrl() != null) {
                throw new LiveAdmissionException(UNAVAILABLE);
            }
            var content = contracts.resolve(bound.binding()).response().participantContent(question);
            requireTextContent(format, content);
            return new Question(round.number(), roundVersion, round.itemId(), format, question.questionText(), content);
        } catch (ContractResolutionException | QuestionContractException | IllegalArgumentException failure) {
            throw new LiveAdmissionException(UNAVAILABLE);
        }
    }

    private static Format supportedFormat(QuestionType type) {
        return switch (type) {
            case TRUE_FALSE -> Format.TRUE_FALSE;
            case MCQ_SINGLE -> Format.MCQ_SINGLE;
            case MCQ_MULTI -> Format.MCQ_MULTI;
            case FILL_GAP -> Format.FILL_GAP;
            case OPEN -> Format.OPEN;
            case COMPLIANCE -> Format.COMPLIANCE;
            default -> throw new LiveAdmissionException(UNAVAILABLE);
        };
    }

    private static void requireTextContent(Format format, ParticipantContent content) {
        boolean supported = switch (format) {
            case TRUE_FALSE -> content instanceof ParticipantContent.TrueFalse;
            case MCQ_SINGLE, MCQ_MULTI -> content instanceof ParticipantContent.Choices;
            case FILL_GAP -> content instanceof ParticipantContent.FillGap;
            case OPEN -> content instanceof ParticipantContent.Open;
            case COMPLIANCE -> content instanceof ParticipantContent.Compliance compliance
                    && compliance.statements().stream().allMatch(statement -> statement.image() == null);
        };
        if (!supported) throw new LiveAdmissionException(UNAVAILABLE);
    }

    private void requireCompatibleTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) return;
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly() || !readCommitted()) {
            throw new LiveAdmissionException(UNSUPPORTED_TRANSACTION);
        }
    }

    private boolean readCommitted() {
        Integer isolation = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
        if (isolation != null) return isolation == ISOLATION_READ_COMMITTED;
        try {
            var enlisted = EnlistedJdbcConnection.find(transaction.getTransactionManager()).orElse(null);
            return enlisted != null && enlisted.getConnection().getTransactionIsolation() == ISOLATION_READ_COMMITTED;
        } catch (SQLException | RuntimeException unavailable) {
            return false;
        }
    }

    private void record(String outcome, String format) {
        try {
            metrics.counter("quizmaker.live.current.question.read", "outcome", outcome, "format", format).increment();
        } catch (RuntimeException ignored) {
            // Telemetry is independent of the read outcome.
        }
    }
}
