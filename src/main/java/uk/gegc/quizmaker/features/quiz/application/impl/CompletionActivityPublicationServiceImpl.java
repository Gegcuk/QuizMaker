package uk.gegc.quizmaker.features.quiz.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CompletionActivityNotice;
import org.springframework.transaction.TransactionDefinition;
import uk.gegc.quizmaker.features.question.application.PublishedQuestionContractService;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.quiz.application.CompletionActivityPublicationService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.Actor;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.repository.CompletionActivityPublicationRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuestionSourceScopeRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.quiz.application.impl.QuizPublicationAccess.*;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.*;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.require;

@Service
public class CompletionActivityPublicationServiceImpl implements CompletionActivityPublicationService {
    private final QuizPublicationRepository quizzes;
    private final QuizRevisionRepository revisions;
    private final QuestionSourceScopeRepository sources;
    private final CompletionActivityPublicationRepository activities;
    private final PublishedQuestionContractService contracts;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public CompletionActivityPublicationServiceImpl(QuizPublicationRepository quizzes, QuizRevisionRepository revisions,
            QuestionSourceScopeRepository sources, CompletionActivityPublicationRepository activities,
            PublishedQuestionContractService contracts, Clock clock, MeterRegistry metrics,
            PlatformTransactionManager manager) {
        this.quizzes = quizzes;
        this.revisions = revisions;
        this.sources = sources;
        this.activities = activities;
        this.contracts = contracts;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override public Published publish(UUID quizId, Command command) {
        require(!TransactionSynchronizationManager.isActualTransactionActive(), TRANSACTION_NOT_ALLOWED);
        require(quizId != null && command != null && command.commandId() != null
                && command.quizRevisionId() != null && command.quizPublicationVersion() > 0
                && command.expectedActivityVersion() >= 0 && command.requiredQuestionRevisionIds() != null
                && command.requiredQuestionRevisionIds().stream().allMatch(Objects::nonNull), INVALID_INPUT);
        require(command.policyVersion() == VERSION, UNSUPPORTED_VERSION);
        require(new HashSet<>(command.requiredQuestionRevisionIds()).size()
                == command.requiredQuestionRevisionIds().size(), INVALID_CONTENT);
        var timer = Timer.start();
        String outcome = "unknown_outcome";
        try {
            var result = transaction.execute(status -> {
                try { return publishLocked(quizId, command); }
                catch (PublicationException failure) { throw failure; }
                catch (ContractResolutionException failure) {
                    throw new PublicationException(failure.reason() == ContractResolutionException.Reason.PERSISTENCE_UNAVAILABLE
                            ? PERSISTENCE_UNAVAILABLE : INVALID_CONTENT);
                } catch (RuntimeException failure) { throw PublicationException.persistenceUnavailable(failure); }
            });
            outcome = result.replayed() ? "replayed" : "committed";
            return result;
        } catch (PublicationException failure) {
            outcome = failure.reason().name().toLowerCase(Locale.ROOT);
            throw failure;
        } catch (RuntimeException failure) {
            throw new PublicationException(UNKNOWN_OUTCOME);
        } finally {
            try { timer.stop(metrics.timer("quiz.activity.publication", "version", "1", "outcome", outcome)); }
            catch (RuntimeException ignored) { /* Telemetry cannot change the command outcome. */ }
        }
    }

    private Published publishLocked(UUID quizId, Command command) {
        var actor = quizzes.actor(principal()).orElseThrow(() -> new PublicationException(UNAVAILABLE));
        var draft = authorized(quizzes, actor, quizId, true);
        var previous = activities.receipt(quizId, actor.id(), command.commandId());
        if (previous.isPresent()) {
            var saved = previous.orElseThrow();
            require(saved.quizRevisionId().equals(command.quizRevisionId())
                    && saved.quizPublicationVersion() == command.quizPublicationVersion()
                    && saved.activityVersion() - 1 == command.expectedActivityVersion()
                    && saved.policyVersion() == command.policyVersion()
                    && saved.requiredQuestionRevisionIds().equals(command.requiredQuestionRevisionIds()), COMMAND_CONFLICT);
            verifySources(actor, revision(draft.ownerId(), quizId, saved.quizRevisionId()));
            return new Published(saved, true);
        }

        var head = quizzes.current(quizId).orElseThrow(() -> new PublicationException(UNAVAILABLE));
        require(head.version() == command.quizPublicationVersion() && head.revision().id().equals(command.quizRevisionId())
                && activities.currentVersion(quizId) == command.expectedActivityVersion(), STALE_PUBLICATION);
        var revision = revision(draft.ownerId(), quizId, command.quizRevisionId());
        require(revision.schemaVersion() == 1 && revision.flat() && !revision.items().isEmpty(), INVALID_CONTENT);
        verifySources(actor, revision);
        var occurrences = new HashMap<UUID, UUID>();
        var ambiguous = new HashSet<UUID>();
        for (var item : revision.items()) {
            if (occurrences.putIfAbsent(item.question().id(), item.id()) != null) ambiguous.add(item.question().id());
        }
        var required = command.requiredQuestionRevisionIds().stream().map(id -> {
            var occurrence = occurrences.get(id);
            require(occurrence != null && !ambiguous.contains(id), INVALID_CONTENT);
            return new Requirement(id, occurrence);
        }).toList();
        contracts.bind(quizId, revision.id());

        var publication = new Publication(UUID.randomUUID(), quizId, revision.id(), head.version(),
                Math.incrementExact(command.expectedActivityVersion()), VERSION, CompletionActivityNotice.VERSION, revision.items().size(), required);
        activities.insert(publication, actor.id(), command.commandId(), clock.instant().truncatedTo(ChronoUnit.MICROS));
        return new Published(publication, false);
    }

    private QuizRevision revision(UUID ownerId, UUID quizId, UUID revisionId) {
        return revisions.findById(ownerId, revisionId).filter(revision -> revision.quizId().equals(quizId))
                .orElseThrow(() -> new PublicationException(INVALID_RETAINED_REVISION));
    }

    private void verifySources(Actor actor, QuizRevision revision) {
        requireQuestionSources(sources, actor,
                revision.items().stream().map(item -> item.question().questionId()).distinct().toList());
    }

    @Override @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Publication> read(UUID quizId, UUID publicationId) {
        return activities.read(quizId, publicationId);
    }

    @Override @Transactional(propagation = Propagation.MANDATORY)
    public boolean validAssignmentSource(UUID publicationId, UUID revisionId) {
        try {
            return activities.lockForAssignment(publicationId, revisionId)
                    .filter(p -> p.policyVersion() == VERSION && CompletionActivityNotice.supports(p.noticeVersion()))
                    .isPresent();
        } catch (PublicationException failure) {
            if (failure.reason() == INVALID_RETAINED_REVISION) return false;
            throw failure;
        }
    }

    @Override @Transactional(propagation = Propagation.MANDATORY)
    public long currentVersion(UUID quizId) { return activities.currentVersion(quizId); }
}
