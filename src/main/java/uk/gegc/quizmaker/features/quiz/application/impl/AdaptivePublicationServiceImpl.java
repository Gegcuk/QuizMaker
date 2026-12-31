package uk.gegc.quizmaker.features.quiz.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.question.application.PublishedQuestionContractService;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.quiz.application.AdaptivePublicationService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.*;
import uk.gegc.quizmaker.features.quiz.domain.repository.*;
import uk.gegc.quizmaker.features.quiz.domain.repository.AdaptiveConfigurationRepository.Receipt;
import uk.gegc.quizmaker.features.quiz.domain.repository.AdaptiveConfigurationRepository.Saved;
import uk.gegc.quizmaker.features.tag.application.TopicAccess;
import uk.gegc.quizmaker.features.tag.application.TopicScopeAuthority;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag;
import uk.gegc.quizmaker.features.tag.domain.repository.TopicRepository;

import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static uk.gegc.quizmaker.features.quiz.application.impl.QuizPublicationAccess.*;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.*;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.require;

@Slf4j
@Service
public class AdaptivePublicationServiceImpl implements AdaptivePublicationService {
    private final QuizPublicationRepository quizzes;
    private final QuizRevisionRepository revisions;
    private final QuestionSourceScopeRepository sources;
    private final AdaptiveConfigurationRepository configurations;
    private final PublishedQuestionContractService contracts;
    private final TopicRepository topics;
    private final List<TopicScopeAuthority> authorities;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final MeterRegistry metrics;

    public AdaptivePublicationServiceImpl(QuizPublicationRepository quizzes, QuizRevisionRepository revisions,
            QuestionSourceScopeRepository sources, AdaptiveConfigurationRepository configurations,
            PublishedQuestionContractService contracts, TopicRepository topics, List<TopicScopeAuthority> authorities,
            PlatformTransactionManager manager, Clock clock, MeterRegistry metrics) {
        this.quizzes = quizzes;
        this.revisions = revisions;
        this.sources = sources;
        this.configurations = configurations;
        this.contracts = contracts;
        this.topics = topics;
        this.authorities = List.copyOf(authorities);
        this.transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.clock = clock;
        this.metrics = metrics;
    }

    @Override public Preview preview(Draft draft, String previousFingerprint) {
        require(draft != null, INVALID_INPUT);
        return run("preview", draft, () -> {
            var actor = actor();
            var quiz = authorized(quizzes, actor, draft.quizId(), false);
            var revision = source(actor, quiz.ownerId(), draft, false);
            var coverage = AdaptiveCoverage.evaluate(revision, draft.configuration(), Set.of());
            var hash = draft.fingerprint();
            return new Preview(hash, clock.instant(), !current(draft)
                    || previousFingerprint != null && !hash.equals(previousFingerprint), coverage);
        });
    }

    @Override public Published publish(Draft draft, UUID commandId, String expectedFingerprint) {
        require(draft != null && commandId != null && expectedFingerprint != null, INVALID_INPUT);
        return run("publish", draft, () -> {
            var actor = actor();
            var quiz = authorized(quizzes, actor, draft.quizId(), true);
            var prior = configurations.receipt(quiz.id(), actor.id(), commandId);
            var revision = source(actor, quiz.ownerId(), draft, prior.isPresent());
            String hash = draft.fingerprint();
            if (prior.isPresent()) {
                var receipt = prior.get();
                require(receipt.publicationVersion() == draft.publicationVersion()
                        && receipt.saved().revisionId().equals(draft.revisionId())
                        && receipt.saved().configuration().equals(draft.configuration())
                        && receipt.saved().fingerprint().equals(expectedFingerprint), COMMAND_CONFLICT);
                return new Published(receipt.saved().id(), hash, true);
            }
            require(current(draft) && hash.equals(expectedFingerprint), STALE_PUBLICATION);
            AdaptiveCoverage.evaluate(revision, draft.configuration(), Set.of()).requireSufficient();
            contracts.bind(quiz.id(), revision.id());
            var saved = configurations.find(quiz.id(), revision.id(), hash).orElseGet(() -> {
                var created = new Saved(UUID.randomUUID(), quiz.id(), revision.id(), hash, draft.configuration());
                configurations.insert(created, actor.id(), clock.instant());
                return created;
            });
            require(saved.configuration().equals(draft.configuration()), INVALID_RETAINED_REVISION);
            configurations.record(new Receipt(saved, draft.publicationVersion()), actor.id(), commandId);
            return new Published(saved.id(), hash, false);
        });
    }

    private QuizPublication.Actor actor() {
        return quizzes.actor(principal()).orElseThrow(() -> new PublicationException(UNAVAILABLE));
    }

    private boolean current(Draft draft) {
        return quizzes.current(draft.quizId()).filter(head -> head.version() == draft.publicationVersion()
                && head.revision().id().equals(draft.revisionId())).isPresent();
    }

    private QuizRevision source(QuizPublication.Actor actor, UUID owner, Draft draft, boolean replay) {
        require(quizzes.revision(draft.quizId(), draft.revisionId()).isPresent(), UNAVAILABLE);
        var revision = revisions.findById(owner, draft.revisionId()).filter(r -> r.quizId().equals(draft.quizId()))
                .orElseThrow(() -> new PublicationException(UNAVAILABLE));
        requireQuestionSources(sources, actor, revision.items().stream()
                .map(i -> i.question().questionId()).distinct().toList());
        var selected = draft.configuration().topics();
        var referenced = new HashSet<>(selected);
        revision.items().forEach(item -> referenced.addAll(item.question().topicIds()));
        var tags = topics.lockTags(referenced);
        require(tags.size() == referenced.size() && TopicAccess.allowed(actor,
                tags.stream().map(TopicTag::scope).collect(Collectors.toSet()), TopicTag.Action.USE, authorities), UNAVAILABLE);
        // Q13 preserves frozen bindings, including on excluded questions. Only new selections must be active.
        require(replay || tags.stream().noneMatch(tag -> tag.retired() && selected.contains(tag.id())), INVALID_CONTENT);
        return revision;
    }

    private <T> T run(String operation, Draft draft, Supplier<T> work) {
        require(!TransactionSynchronizationManager.isActualTransactionActive(), TRANSACTION_NOT_ALLOWED);
        var timer = Timer.start();
        String outcome = "unknown";
        try {
            T result = transaction.execute(status -> {
                try { return work.get(); }
                catch (PublicationException | AdaptiveCoverage.Insufficient | AdaptiveCoverage.ProofUnavailable known) { throw known; }
                catch (ContractResolutionException failure) {
                    throw new PublicationException(failure.reason() == ContractResolutionException.Reason.PERSISTENCE_UNAVAILABLE
                            ? PERSISTENCE_UNAVAILABLE : INVALID_CONTENT);
                } catch (RevisionIntegrityException failure) {
                    throw new PublicationException(failure.reason() == RevisionIntegrityException.Reason.PERSISTENCE_UNAVAILABLE
                            ? PERSISTENCE_UNAVAILABLE : INVALID_RETAINED_REVISION);
                } catch (RuntimeException failure) { throw PublicationException.persistenceUnavailable(failure); }
            });
            outcome = result instanceof Published p && p.replayed() ? "replayed" : "success";
            return result;
        } catch (PublicationException failure) {
            outcome = failure.reason().name();
            throw failure;
        } catch (AdaptiveCoverage.ProofUnavailable failure) {
            outcome = "proof_unavailable";
            throw failure;
        } catch (AdaptiveCoverage.Insufficient failure) {
            outcome = "insufficient";
            throw failure;
        } catch (RuntimeException failure) {
            outcome = UNKNOWN_OUTCOME.name();
            throw new PublicationException(UNKNOWN_OUTCOME);
        } finally {
            try {
                String version = Integer.toString(draft.configuration().version());
                timer.stop(metrics.timer("quiz.adaptive.configuration", "operation", operation,
                        "version", version, "outcome", outcome));
                if (outcome.equals("proof_unavailable") || outcome.equals(PERSISTENCE_UNAVAILABLE.name()) || outcome.equals(INVALID_RETAINED_REVISION.name())
                        || outcome.equals(UNKNOWN_OUTCOME.name())) {
                    log.warn("Adaptive publication failure operation={} version={} outcome={}", operation, version, outcome);
                }
            } catch (RuntimeException ignored) { /* Telemetry cannot change a committed receipt. */ }
        }
    }
}
