package uk.gegc.quizmaker.features.quiz.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.contract.QuestionContractBinding;
import uk.gegc.quizmaker.features.question.domain.model.contract.RubricContract;
import uk.gegc.quizmaker.features.question.domain.model.contract.RubricValidationException;
import uk.gegc.quizmaker.features.question.infra.contract.RubricContractJson;
import uk.gegc.quizmaker.features.quiz.application.QuizRubricAuthoring;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuestionSourceScopeRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRubricRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.*;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.require;

@Service
public class QuizRubricAuthoringImpl implements QuizRubricAuthoring {
    private static final Set<String> PERMISSIONS = Set.of("QUIZ_UPDATE", "QUESTION_UPDATE");
    private final QuizRubricRepository rubrics;
    private final QuizPublicationRepository quizzes;
    private final QuizRevisionRepository revisions;
    private final QuestionSourceScopeRepository sources;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public QuizRubricAuthoringImpl(QuizRubricRepository rubrics, QuizPublicationRepository quizzes,
                                   QuizRevisionRepository revisions, QuestionSourceScopeRepository sources,
                                   Clock clock, MeterRegistry metrics, PlatformTransactionManager transactions) {
        this.rubrics = rubrics;
        this.quizzes = quizzes;
        this.revisions = revisions;
        this.sources = sources;
        this.clock = clock;
        this.metrics = metrics;
        transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public Draft save(UUID quizId, UUID questionId, Save command) {
        return run("save", quizId, questionId, true, actor -> {
            require(command != null && command.commandId() != null && command.expectedVersion() >= 0
                    && command.expectedVersion() < Long.MAX_VALUE && command.sourceQuizRevisionId() != null
                    && command.sourceQuestionRevisionId() != null && command.scoringContract() != null
                    && command.rubric() != null, INVALID_INPUT);
            var replay = rubrics.saveReceipt(quizId, questionId, command.commandId());
            if (replay.isPresent()) {
                Draft saved = replay.get();
                require(saved.version() == command.expectedVersion() + 1
                        && saved.sourceQuizRevisionId().equals(command.sourceQuizRevisionId())
                        && saved.sourceQuestionRevisionId().equals(command.sourceQuestionRevisionId())
                        && saved.scoringContract().equals(command.scoringContract())
                        && saved.rubric().equals(command.rubric()), COMMAND_CONFLICT);
                return saved;
            }
            require(rubrics.containsSource(quizId, questionId, command.sourceQuizRevisionId(),
                    command.sourceQuestionRevisionId()), UNAVAILABLE);
            long current = rubrics.current(quizId, questionId).map(Draft::version).orElse(0L);
            require(current == command.expectedVersion(), STALE_PUBLICATION);
            Draft draft = new Draft(current + 1, command.sourceQuizRevisionId(), command.sourceQuestionRevisionId(),
                    command.scoringContract(), command.rubric(), RubricContractJson.fingerprint(command.rubric()), now());
            rubrics.insertDraft(quizId, questionId, command.commandId(), actor, draft);
            return draft;
        });
    }

    @Override
    public Draft current(UUID quizId, UUID questionId) {
        return run("current", quizId, questionId, false, actor -> currentDraft(quizId, questionId));
    }

    @Override
    public Published publish(UUID quizId, UUID questionId, Publish command) {
        return run("publish", quizId, questionId, true, actor -> {
            require(command != null && command.commandId() != null && command.draftVersion() > 0, INVALID_INPUT);
            var replay = rubrics.publicationReceipt(quizId, questionId, command.commandId());
            if (replay.isPresent()) {
                Published saved = replay.get();
                require(saved.draft().version() == command.draftVersion(), COMMAND_CONFLICT);
                return saved;
            }
            Draft draft = currentDraft(quizId, questionId);
            require(draft.version() == command.draftVersion()
                    && !rubrics.alreadyPublished(quizId, questionId, draft.version()), STALE_PUBLICATION);
            require(rubrics.containsSource(quizId, questionId, draft.sourceQuizRevisionId(),
                    draft.sourceQuestionRevisionId()), UNAVAILABLE);
            QuestionRevision source = revisions.findPublishedQuestion(questionId, draft.sourceQuestionRevisionId())
                    .orElseThrow(() -> new PublicationException(UNAVAILABLE));
            UUID newRevisionId = UUID.randomUUID();
            var supported = SupportedQuestionContracts.response(source.type());
            var response = rubrics.boundResponse(source.id()).orElse(supported);
            require(response.equals(supported), INVALID_CONTENT);
            try {
                RubricContract.validateBinding(new QuestionContractBinding(newRevisionId, response, draft.scoringContract()),
                        Optional.of(draft.rubric()));
            } catch (RubricValidationException failure) {
                throw new PublicationException(INVALID_CONTENT);
            }
            Instant at = now();
            var options = source.options().stream().map(option -> new QuestionRevision.Option(UUID.randomUUID(),
                    option.sourceKey(), option.authoredPosition())).toList();
            revisions.insertRubricQuestion(new QuestionRevision(newRevisionId, source.questionId(), source.schemaVersion(),
                    source.type(), source.difficulty(), source.questionText(), source.content(), source.hint(),
                    source.explanation(), source.attachmentUrl(), source.attachmentAssetId(), at, options, source.difficultyLevel(), source.topicIds()));
            Published publication = new Published(UUID.randomUUID(), newRevisionId, draft, at);
            rubrics.insertPublication(quizId, questionId, command.commandId(), actor, publication);
            return publication;
        });
    }

    @Override
    public Published read(UUID quizId, UUID questionId, UUID rubricVersionId) {
        return run("read", quizId, questionId, false, actor -> {
            require(rubricVersionId != null, INVALID_INPUT);
            return rubrics.published(quizId, questionId, rubricVersionId)
                    .orElseThrow(() -> new PublicationException(UNAVAILABLE));
        });
    }

    private Draft currentDraft(UUID quizId, UUID questionId) {
        return rubrics.current(quizId, questionId).orElseThrow(() -> new PublicationException(UNAVAILABLE));
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private UUID authorize(UUID quizId, UUID questionId, boolean write) {
        require(quizId != null && questionId != null, INVALID_INPUT);
        var actor = quizzes.actor(QuizPublicationAccess.principal())
                .orElseThrow(() -> new PublicationException(UNAVAILABLE));
        require(actor.permissions().containsAll(PERMISSIONS), UNAVAILABLE);
        // Writers use the same quiz lock order as ordinary publication. Readers take shared locks.
        var quiz = quizzes.draft(quizId, write).orElseThrow(() -> new PublicationException(UNAVAILABLE));
        require(actor.id().equals(quiz.ownerId()) && sources.lockSources(List.of(questionId)).stream()
                .anyMatch(source -> source.ownedBy(actor.id())), UNAVAILABLE);
        return actor.id();
    }

    private <T> T run(String operation, UUID quizId, UUID questionId, boolean write, Function<UUID, T> action) {
        require(!TransactionSynchronizationManager.isActualTransactionActive(), TRANSACTION_NOT_ALLOWED);
        var bodyFailure = new AtomicReference<PublicationException>();
        Consumer<String> count = outcome -> {
            try {
                metrics.counter("quiz.rubric.authoring", "operation", operation, "version", "1", "outcome", outcome)
                        .increment();
            } catch (RuntimeException ignored) {
                // Metrics cannot turn a committed command into a failure.
            }
        };
        try {
            T result = transaction.execute(status -> {
                try {
                    return action.apply(authorize(quizId, questionId, write));
                } catch (PublicationException failure) {
                    bodyFailure.set(failure);
                    throw failure;
                } catch (RuntimeException failure) {
                    var safe = PublicationException.persistenceUnavailable(failure);
                    bodyFailure.set(safe);
                    throw safe;
                }
            });
            count.accept("success");
            return result;
        } catch (RuntimeException failure) {
            PublicationException safe = failure == bodyFailure.get() ? bodyFailure.get()
                    : new PublicationException(write ? UNKNOWN_OUTCOME : PERSISTENCE_UNAVAILABLE);
            count.accept(safe.reason().name().toLowerCase(java.util.Locale.ROOT));
            throw safe;
        }
    }
}
