package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.AttemptPolicyResolver;
import uk.gegc.quizmaker.features.attempt.application.SectionExecutionPolicyService;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StratifiedQuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.repository.SectionExecutionPolicyRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.SectionExecutionPolicyRepository.Receipt;
import uk.gegc.quizmaker.features.attempt.domain.repository.SectionExecutionPolicyRepository.RevisionLayout;
import uk.gegc.quizmaker.features.attempt.domain.repository.SectionExecutionPolicyRepository.Stored;
import uk.gegc.quizmaker.features.attempt.infra.policy.SectionExecutionPolicyFormat;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy.VERSION;
import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException.require;

@Service
public final class SectionExecutionPolicyServiceImpl implements SectionExecutionPolicyService {
    private final QuizPublicationRepository quizzes;
    private final QuizRevisionRepository revisions;
    private final SectionExecutionPolicyRepository policies;
    private final AttemptPolicyResolver resolver;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate reads;
    private final TransactionTemplate writes;
    private final SectionExecutionPolicyFormat format = new SectionExecutionPolicyFormat();
    private final AuthenticationTrustResolverImpl trust = new AuthenticationTrustResolverImpl();

    public SectionExecutionPolicyServiceImpl(QuizPublicationRepository quizzes, QuizRevisionRepository revisions,
                                             SectionExecutionPolicyRepository policies, AttemptPolicyResolver resolver,
                                             Clock clock, MeterRegistry metrics, PlatformTransactionManager manager) {
        this.quizzes = quizzes;
        this.revisions = revisions;
        this.policies = policies;
        this.resolver = resolver;
        this.clock = clock;
        this.metrics = metrics;
        reads = AttemptTransactions.readCommitted(manager);
        reads.setReadOnly(true);
        writes = AttemptTransactions.readCommitted(manager);
    }

    @Override
    public SectionExecutionPolicy preview(UUID quizId, UUID revisionId, Settings settings) {
        require(settings != null, INVALID_INPUT);
        return run("preview", reads, () -> resolve(revisionId, authorize(quizId, revisionId, false), settings));
    }

    @Override
    public Publication publish(Command command) {
        require(command != null, INVALID_INPUT);
        return run("publish", writes, () -> {
            UUID revisionId = command.revisionId();
            // Establish the write lock before any receipt or evidence lookup. Concurrent quiz
            // publications use the same order. Immutable quiz/question rows need no write lock.
            var source = authorize(command.quizId(), revisionId, true);
            require(source.layout().format() == 2 || source.layout().format() == 3, INVALID_POLICY);
            String requestHash = format.commandHash(revisionId, command.settings());
            var receipt = policies.receipt(revisionId, source.actorId(), command.commandId());
            if (receipt.isPresent()) {
                var savedReceipt = receipt.get();
                require(savedReceipt.requestHash().equals(requestHash), COMMAND_CONFLICT);
                var stored = policies.find(revisionId, savedReceipt.policyId())
                        .orElseThrow(() -> new SectionExecutionPolicyException(CORRUPT_POLICY));
                return restore(revisionId, source.layout(), stored, true);
            }

            var policy = resolve(revisionId, source, command.settings());
            var encoded = format.encode(policy);
            var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
            var existing = policies.findByHash(revisionId, encoded.hash());
            Publication publication;
            if (existing.isPresent()) {
                var stored = existing.get();
                require(stored.version() == VERSION && stored.canonical().equals(encoded.canonical()), CORRUPT_POLICY);
                publication = new Publication(stored.id(), stored.publishedAt(), policy, false);
            } else {
                var stored = new Stored(UUID.randomUUID(), VERSION, encoded.canonical(), encoded.hash(), now);
                policies.insert(revisionId, stored);
                publication = new Publication(stored.id(), stored.publishedAt(), policy, false);
            }
            policies.record(revisionId, source.actorId(), command.commandId(), new Receipt(requestHash, publication.id()), now);
            return publication;
        });
    }

    @Override
    public Publication read(UUID quizId, UUID revisionId, UUID policyId) {
        require(policyId != null, INVALID_INPUT);
        return run("read", reads, () -> {
            var source = authorize(quizId, revisionId, false);
            var stored = policies.find(revisionId, policyId)
                    .orElseThrow(() -> new SectionExecutionPolicyException(NOT_FOUND));
            return restore(revisionId, source.layout(), stored, false);
        });
    }

    private Authority authorize(UUID quizId, UUID revisionId, boolean writing) {
        require(quizId != null && revisionId != null, INVALID_INPUT);
        var auth = SecurityContextHolder.getContext().getAuthentication();
        require(auth != null && auth.isAuthenticated() && !trust.isAnonymous(auth), UNAUTHENTICATED);
        var actor = quizzes.actor(auth.getName()).orElseThrow(() -> new SectionExecutionPolicyException(NOT_FOUND));
        require(actor.elevated() || actor.permissions().contains("QUIZ_UPDATE"), NOT_FOUND);
        var draft = quizzes.draft(quizId, writing).orElseThrow(() -> new SectionExecutionPolicyException(NOT_FOUND));
        require(actor.elevated() || actor.id().equals(draft.ownerId()), NOT_FOUND);
        require(!writing || !"PUBLIC".equals(draft.visibility()) || actor.elevated(), NOT_FOUND);
        var layout = policies.revision(quizId, revisionId, draft.ownerId())
                .orElseThrow(() -> new SectionExecutionPolicyException(NOT_FOUND));
        return new Authority(actor.id(), draft.ownerId(), layout);
    }

    private SectionExecutionPolicy resolve(UUID revisionId, Authority source, Settings settings) {
        require(settings.version() == VERSION, UNSUPPORTED_VERSION);
        require(source.layout().format() >= 1 && source.layout().format() <= 3, UNSUPPORTED_VERSION);
        var revision = revisions.findById(source.revisionOwnerId(), revisionId)
                .orElseThrow(() -> new SectionExecutionPolicyException(NOT_FOUND));
        var request = new SectionPolicyResolution.Request(SectionPolicyResolution.VERSION, revision, revisionId,
                settings.global(), settings.overrides());
        try {
            var resolution = resolver.resolveSections(request);
            var base = resolution.global().base();
            var selection = base.questionSelection().configuration();
            if (selection.strategy() == QuestionSelection.Strategy.STRATIFIED) {
                StratifiedQuestionSelection.requireFeasible(QuestionSelection.Input.fromRevision(base.content(), revision,
                        selection, List.of(), new QuestionSelection.SelectionContext(1, revision.id())));
            }
            return new SectionExecutionPolicy(resolution, settings.completionMode());
        } catch (QuestionSelectionException invalid) {
            throw new SectionExecutionPolicyException(invalid.reason() == QuestionSelectionException.Reason.SEARCH_LIMIT
                    ? UNAVAILABLE : INVALID_POLICY);
        } catch (PolicyResolutionException invalid) {
            throw new SectionExecutionPolicyException(INVALID_POLICY);
        }
    }

    private Publication restore(UUID revisionId, RevisionLayout layout, Stored stored, boolean replayed) {
        var policy = format.decode(stored.version(), stored.canonical(), stored.hash());
        var resolution = policy.resolution();
        var sections = policy.orderedSectionIds();
        require(!policy.implicitFlat() && resolution.revisionId().equals(revisionId)
                && resolution.revisionVersion() == layout.format() && sections.size() == layout.sectionCount()
                && sections.equals(policies.orderedSectionIds(revisionId)), CORRUPT_POLICY);
        return new Publication(stored.id(), stored.publishedAt(), policy, replayed);
    }

    private <T> T run(String operation, TransactionTemplate tx, Supplier<T> action) {
        AttemptTransactions.requireCompatible(tx.getTransactionManager(), !tx.isReadOnly());
        boolean joinedWrite = !tx.isReadOnly() && TransactionSynchronizationManager.isActualTransactionActive();
        class Callback {
            boolean entered;
            SectionExecutionPolicyException failure;
        }
        var callback = new Callback();
        String outcome = "unavailable";
        try {
            T result = tx.execute(status -> {
                callback.entered = true;
                try {
                    return action.get();
                } catch (RuntimeException failure) {
                    AttemptTransactionException.preserve(failure);
                    callback.failure = failure instanceof SectionExecutionPolicyException known
                            ? known : new SectionExecutionPolicyException(UNAVAILABLE);
                    throw callback.failure;
                }
            });
            outcome = result instanceof Publication publication && publication.replayed() ? "replayed" : "success";
            if (joinedWrite) {
                recordJoinedOutcome(operation, outcome);
                outcome = null;
            }
            return result;
        } catch (RuntimeException failure) {
            AttemptTransactionException.preserve(failure);
            var safe = failure == callback.failure ? callback.failure
                    : new SectionExecutionPolicyException(!tx.isReadOnly() && callback.entered ? UNKNOWN_OUTCOME : UNAVAILABLE);
            outcome = safe.reason().name().toLowerCase(Locale.ROOT);
            throw safe;
        } finally {
            if (outcome != null) recordOutcome(operation, outcome);
        }
    }

    private void recordJoinedOutcome(String operation, String committedOutcome) {
        try {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        recordOutcome(operation, switch (status) {
                            case STATUS_COMMITTED -> committedOutcome;
                            case STATUS_ROLLED_BACK -> "rolled_back";
                            default -> "unknown_outcome";
                        });
                    }
                });
                return;
            }
        } catch (RuntimeException ignored) {
            // A missed synchronization cannot change the command outcome.
        }
        recordOutcome(operation, "unknown_outcome");
    }

    private void recordOutcome(String operation, String outcome) {
        try {
            metrics.counter("attempt.section.policy.publications", "operation", operation,
                    "version", Integer.toString(VERSION), "outcome", outcome).increment();
        } catch (RuntimeException ignored) {
            // Telemetry does not change the operation result.
        }
    }

    private record Authority(UUID actorId, UUID revisionOwnerId, RevisionLayout layout) {}
}
