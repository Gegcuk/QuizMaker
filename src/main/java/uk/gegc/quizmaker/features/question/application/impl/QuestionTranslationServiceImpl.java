package uk.gegc.quizmaker.features.question.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.question.application.QuestionTranslationService;
import uk.gegc.quizmaker.features.question.domain.model.translation.TranslationException;
import uk.gegc.quizmaker.features.question.domain.model.translation.TranslationManifest;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionTranslationRepository;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionIntegrityException;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuestionSourceScopeRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.shared.validation.GenerationLanguagePolicy;

import static uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.*;
import static uk.gegc.quizmaker.features.question.domain.model.translation.TranslationException.Reason.*;

@Service
public class QuestionTranslationServiceImpl implements QuestionTranslationService {
    private final AuthenticatedUserLookup users;
    private final QuestionSourceScopeRepository sources;
    private final QuizRevisionRepository revisions;
    private final QuestionTranslationRepository translations;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public QuestionTranslationServiceImpl(AuthenticatedUserLookup users, QuestionSourceScopeRepository sources,
            QuizRevisionRepository revisions, QuestionTranslationRepository translations, Clock clock,
            PlatformTransactionManager transactions, MeterRegistry metrics) {
        this.users = users;
        this.sources = sources;
        this.revisions = revisions;
        this.translations = translations;
        this.clock = clock;
        this.metrics = metrics;
        transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public List<RequiredField> manifest(UUID question, UUID revision) {
        return run("manifest", question, revision, () -> materialManifest(question, revision).fields());
    }

    @Override
    public List<Language> languages(UUID question, UUID revision) {
        return run("languages", question, revision, () -> translations.languages(revision));
    }

    @Override
    public Version current(UUID question, UUID revision, String language) {
        return run("current", question, revision, () -> required(revision, language(language), null));
    }

    @Override
    public Version read(UUID question, UUID revision, String language, UUID version) {
        if (version == null) throw new TranslationException(INVALID_INPUT);
        return run("read", question, revision, () -> required(revision, language(language), version));
    }

    @Override
    public Version save(UUID question, UUID revision, String language, Save command) {
        if (command == null || command.commandId() == null || command.expectedVersion() == null
                || command.expectedVersion() < 0 || command.expectedVersion() == Integer.MAX_VALUE
                || command.fields() == null || command.fields().size() > MAX_FIELDS)
            throw new TranslationException(INVALID_INPUT);
        var code = language(language);
        return run("save", question, revision, () -> {
            var replay = translations.byCommand(revision, command.commandId());
            if (replay.isPresent()) return exact(replay.get(), code, command);
            translations.lockStream(revision);
            replay = translations.byCommand(revision, command.commandId());
            if (replay.isPresent()) return exact(replay.get(), code, command);
            if (translations.currentVersion(revision, code) != command.expectedVersion())
                throw new TranslationException(STALE_VERSION);
            var material = materialManifest(question, revision).validate(command.fields());
            var next = new Version(UUID.randomUUID(), code, command.expectedVersion() + 1,
                    clock.instant().truncatedTo(ChronoUnit.MICROS), material);
            translations.insert(revision, command.commandId(), next);
            return next;
        });
    }

    private static Version exact(Version saved, String language, Save command) {
        if (!saved.language().equals(language) || saved.version() - 1 != command.expectedVersion()
                || !saved.material().fields().equals(command.fields()))
            throw new TranslationException(COMMAND_CONFLICT);
        return saved;
    }

    private Version required(UUID revision, String language, UUID id) {
        return translations.find(revision, language, id).orElseThrow(() -> new TranslationException(UNAVAILABLE));
    }

    private TranslationManifest materialManifest(UUID question, UUID revision) {
        return TranslationManifest.from(revisions.findPublishedQuestion(question, revision)
                .orElseThrow(() -> new TranslationException(UNAVAILABLE)));
    }

    private <T> T run(String operation, UUID question, UUID revision, Supplier<T> work) {
        if (question == null || revision == null) throw new TranslationException(INVALID_INPUT);
        // The author boundary owns the transaction and the final acknowledgement.
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new TranslationException(CORRUPT);
        var timer = Timer.start();
        String outcome = "persistence_unavailable";
        try {
            T result = transaction.execute(status -> {
                try {
                    authorize(question, revision);
                    return work.get();
                } catch (DataAccessException failure) {
                    throw new TranslationException(PERSISTENCE_UNAVAILABLE);
                } catch (RevisionIntegrityException failure) {
                    throw new TranslationException(CORRUPT);
                }
            });
            outcome = "success";
            return result;
        } catch (TranslationException failure) {
            outcome = failure.reason().name().toLowerCase(Locale.ROOT);
            throw failure;
        } catch (RuntimeException failure) {
            // A transaction/commit failure can arrive after durable commit. The receipt is the oracle on retry.
            throw new TranslationException(PERSISTENCE_UNAVAILABLE);
        } finally {
            try { timer.stop(metrics.timer("question.translation", "operation", operation, "outcome", outcome)); }
            catch (RuntimeException ignored) { /* Telemetry cannot change a committed translation. */ }
        }
    }

    private void authorize(UUID question, UUID revision) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || new AuthenticationTrustResolverImpl().isAnonymous(auth))
            throw new TranslationException(UNAUTHENTICATED);
        var actor = users.lockActiveUserId(auth.getName()).orElseThrow(() -> new TranslationException(UNAVAILABLE));
        if (!sources.lockPermissionNames(actor).contains(PermissionName.QUESTION_UPDATE.name())
                || sources.lockSources(List.of(question)).stream().noneMatch(source -> source.ownedBy(actor))
                || !revisions.containsPublishedQuestion(question, revision))
            throw new TranslationException(UNAVAILABLE);
    }

    private static String language(String candidate) {
        if (candidate == null) throw new TranslationException(INVALID_INPUT);
        try { return GenerationLanguagePolicy.requireSupportedOrDefault(candidate); }
        catch (IllegalArgumentException invalid) { throw new TranslationException(INVALID_INPUT); }
    }
}
