package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.AttemptLifecycleService;
import uk.gegc.quizmaker.features.attempt.application.AttemptReadFactsService;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService;
import uk.gegc.quizmaker.features.attempt.application.AuthenticatedSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.ParticipantViewDisclosureReader;
import uk.gegc.quizmaker.features.attempt.application.PracticeTranslationService;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.PracticeLanguageRepository;
import uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService;
import uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException;

import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.require;

@Service
public class PracticeTranslationServiceImpl implements PracticeTranslationService {
    private final AuthenticatedSubjectResolver identity;
    private final QuizPracticeSourceService sources;
    private final PracticeLanguageCapture capture;
    private final PracticeLanguageRepository languages;
    private final AttemptLifecycleService lifecycle;
    private final AcceptedResponseRepository responses;
    private final AttemptReadFactsService facts;
    private final ParticipantViewDisclosureReader disclosure;
    private final MeterRegistry metrics;
    private final TransactionTemplate read;
    private final TransactionTemplate write;

    public PracticeTranslationServiceImpl(AuthenticatedSubjectResolver identity, QuizPracticeSourceService sources,
            PracticeLanguageCapture capture, PracticeLanguageRepository languages, AttemptLifecycleService lifecycle,
            AcceptedResponseRepository responses, AttemptReadFactsService facts, ParticipantViewDisclosureReader disclosure,
            MeterRegistry metrics, PlatformTransactionManager manager) {
        this.identity = identity;
        this.sources = sources;
        this.capture = capture;
        this.languages = languages;
        this.lifecycle = lifecycle;
        this.responses = responses;
        this.facts = facts;
        this.disclosure = disclosure;
        this.metrics = metrics;
        read = AttemptTransactions.readCommitted(manager);
        read.setReadOnly(true);
        write = AttemptTransactions.readCommitted(manager);
    }

    @Override
    public Preview preview(AttemptStartService.Command start, Settings settings) {
        AttemptTransactions.requireCompatible(read.getTransactionManager(), false);
        return run("preview", read, () -> {
            AttemptStartServiceImpl.validate(start);
            PracticeLanguageCapture.validateScope(start, settings);
            var subject = identity.resolve(UUID.randomUUID());
            var source = sources.lockAccess(subject.userId(), start.quizId());
            require(start.content().quizRevisionId().equals(source.currentRevisionId())
                    && start.publicationVersion() == source.publicationVersion(), STALE_PUBLICATION);
            var revision = sources.readRevision(source, source.currentRevisionId());
            require(revision.schemaVersion() == start.content().revisionSchemaVersion(), UNSUPPORTED_VERSION);
            return capture.plan(revision, source.publicationVersion(), settings).preview();
        });
    }

    @Override
    public Switched switchLanguage(Switch command) {
        AttemptTransactions.requireCompatible(write.getTransactionManager(), true);
        return run("switch", write, () -> {
            require(command != null && command.attemptId() != null && command.commandId() != null
                    && command.expectedLanguageVersion() > 0 && command.expectedLanguageVersion() < Long.MAX_VALUE
                    && PracticeLanguageCapture.validCode(command.language()), INVALID_INPUT);
            return select(command);
        });
    }

    private Switched select(Switch command) {
        var subject = identity.resolve(command.attemptId());
        var attempt = command.attemptId();
        require(responses.lockOwnBinding(subject.userId(), attempt), ACCESS_DENIED);
        lifecycle.lock(attempt);
        var saved = facts.read(attempt, AttemptReadFactsService.Purpose.PARTICIPANT_VIEW);
        require(saved.access().canCreateAttempt() && disclosure.contentVisibility(saved)
                == ParticipantViewDisclosureReader.ContentVisibility.VISIBLE, ACCESS_DENIED);
        var state = languages.state(attempt).orElseThrow(() -> new AttemptStartException(LANGUAGE_UNAVAILABLE));
        require(state.switchingEnabled(), UNSUPPORTED_CAPABILITY);

        long version = command.expectedLanguageVersion() + 1;
        var replay = languages.replay(attempt, command.commandId());
        if (replay.isPresent()) {
            require(replay.get().version() == version && replay.get().language().equals(command.language()), CONFLICT);
            return new Switched(command.language(), version, state.options().get(command.language()), true);
        }
        require(state.current().version() == command.expectedLanguageVersion(), STALE_LANGUAGE_SELECTION);
        var mixed = state.options().get(command.language());
        require(mixed != null, LANGUAGE_UNAVAILABLE);
        languages.select(attempt, command.language(), version, command.commandId());
        return new Switched(command.language(), version, mixed, false);
    }

    private <T> T run(String operation, TransactionTemplate transaction, Supplier<T> work) {
        String outcome = "unavailable";
        try {
            T result = transaction.execute(status -> {
                try { return work.get(); }
                catch (RuntimeException failure) { throw safe(failure); }
            });
            outcome = result instanceof Switched switched && switched.replayed() ? "replayed" : "success";
            return result;
        } catch (RuntimeException failure) {
            var safe = safe(failure);
            outcome = safe.reason().name().toLowerCase(Locale.ROOT);
            throw safe;
        } finally {
            try { metrics.counter("quizmaker.attempt.practice.language", "operation", operation, "outcome", outcome).increment(); }
            catch (RuntimeException ignored) { /* Metrics never affect command authority. */ }
        }
    }

    private static AttemptStartException safe(RuntimeException failure) {
        if (failure instanceof ResultReleaseException result && result.reason() == ResultReleaseException.Reason.RETRYABLE)
            return new AttemptStartException(RETRYABLE);
        if (failure instanceof AttemptAccessException accessFailure)
            return new AttemptStartException(switch (accessFailure.reason()) {
                case DENIED -> ACCESS_DENIED;
                case UNAUTHENTICATED -> UNAUTHENTICATED;
                case IN_PROGRESS -> IN_PROGRESS;
                case RETRYABLE -> RETRYABLE;
                case UNAVAILABLE -> PERSISTENCE_UNAVAILABLE;
            });
        if (failure instanceof AttemptDeliveryException readFailure)
            return new AttemptStartException(switch (readFailure.reason()) {
                case NOT_FOUND, INACTIVE -> ACCESS_DENIED;
                case UNAUTHENTICATED -> UNAUTHENTICATED;
                case UNSUPPORTED -> UNSUPPORTED_CAPABILITY;
                case CORRUPT -> MATERIAL_UNAVAILABLE;
                case BUSY -> IN_PROGRESS;
                case UNAVAILABLE -> PERSISTENCE_UNAVAILABLE;
            });
        return AttemptStartServiceImpl.translate(failure);
    }
}
