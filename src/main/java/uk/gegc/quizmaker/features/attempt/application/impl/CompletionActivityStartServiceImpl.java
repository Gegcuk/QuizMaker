package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService;
import uk.gegc.quizmaker.features.attempt.application.AuthenticatedSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.CompletionActivityStartService;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContract.StartFacts;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.BuiltInPracticePreset;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.LegacyPracticeRequest.LaunchContext;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.SubjectResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.repository.CompletionActivityNoticeRepository;
import uk.gegc.quizmaker.features.quiz.application.CompletionActivityPublicationService;
import uk.gegc.quizmaker.features.quiz.application.CompletionActivityPublicationService.Publication;
import uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService;
import uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService.Access;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CompletionActivityNotice;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContract.ResponseRetention.COMPLETION_ONLY_NO_RESPONSE_RETENTION;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.require;

@Service
public class CompletionActivityStartServiceImpl implements CompletionActivityStartService {
    private final AuthenticatedSubjectResolver subjects;
    private final QuizPracticeSourceService sources;
    private final CompletionActivityPublicationService publications;
    private final CompletionActivityNoticeRepository notices;
    private final AttemptStartService starts;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;
    private final boolean enabled;

    public CompletionActivityStartServiceImpl(AuthenticatedSubjectResolver subjects, QuizPracticeSourceService sources,
            CompletionActivityPublicationService publications, CompletionActivityNoticeRepository notices,
            AttemptStartService starts, Clock clock, MeterRegistry metrics, PlatformTransactionManager manager,
            Environment environment) {
        this.subjects = subjects;
        this.sources = sources;
        this.publications = publications;
        this.notices = notices;
        this.starts = starts;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = AttemptTransactions.readCommitted(manager);
        this.enabled = participantFlowEnabled(environment);
    }

    static boolean participantFlowEnabled(Environment environment) {
        return participantFlowEnabled(environment, "completion-activity-start-enabled");
    }

    static boolean participantFlowEnabled(Environment environment, String launchFlag) {
        // Match the participant controllers' ConditionalOnProperty checks at startup.
        return List.of(launchFlag, "ungraded-participant-enabled",
                        "participant-view-enabled", "response-acceptance-enabled", "submission-enabled")
                .stream().allMatch(flag -> "true".equalsIgnoreCase(environment.getProperty("quizmaker.attempts." + flag)));
    }

    @Override public Preview preview(UUID quizId, UUID publicationId) {
        require(quizId != null && publicationId != null, INVALID_INPUT);
        return execute("preview", () -> {
            var actor = actor();
            sources.lockParticipantAccess(actor, quizId, PermissionName.ATTEMPT_READ);
            var access = sources.lockAccess(actor, quizId);
            var publication = read(quizId, publicationId);
            require(enabled, STARTS_PAUSED);
            require(current(access, publication), STALE_PUBLICATION);
            var notice = notices.issue(publicationId, actor, clock.instant().truncatedTo(ChronoUnit.MICROS));
            return new Preview(publication, notice, CompletionActivityNotice.text(publication.noticeVersion(),
                    CompletionActivityNotice.Audience.PERSONAL));
        });
    }

    @Override public AttemptStartService.Result start(Command command) {
        require(command != null && command.quizId() != null && command.publicationId() != null
                && command.noticeId() != null && command.noticeVersion() > 0 && command.key() != null, INVALID_INPUT);
        return execute("start", () -> startLocked(command));
    }

    private AttemptStartService.Result startLocked(Command command) {
        var actor = actor();
        var access = sources.lockPublicPracticeAccess(actor, command.quizId());
        var publication = read(command.quizId(), command.publicationId());
        // Queue this participant's retries before the canonical receipt upsert. A duplicate
        // waiting on the receipt's secondary index can otherwise delay another participant.
        var issuedNotice = notices.lockIssuedNotice(publication.id(), actor);
        boolean presented = publication.noticeVersion() == command.noticeVersion()
                && issuedNotice.filter(command.noticeId()::equals).isPresent();
        var admission = admission(access, publication, presented);
        var evidence = new AttemptStartService.PublishedActivity(publication.id(), command.noticeId(),
                command.noticeVersion(), admission);
        var configuration = new AttemptStartService.UngradedConfiguration(COMPLETION_ONLY_NO_RESPONSE_RETENTION,
                publication.requirements().stream().map(CompletionActivityPublicationService.Requirement::sourceItemId)
                        .collect(Collectors.toUnmodifiableSet()),
                new StartFacts(presented), evidence);
        var content = new ContentPolicy(publication.quizRevisionId(), 1, FormMode.PRECOMPUTED,
                SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED);
        var start = new AttemptStartService.Command(1, command.quizId(), content, publication.quizPublicationVersion(),
                command.key(), BuiltInPracticePreset.REFERENCE, LaunchContext.ORDINARY, "ALL_AT_ONCE", AnswerOrder.AUTHORED);

        var result = starts.startUngraded(start, configuration);
        if (result.replayed()) {
            require(presented && notices.bound(result.attemptId(), command.noticeId()), PERSISTENCE_UNAVAILABLE);
        } else {
            notices.bind(result.attemptId(), command.noticeId());
        }
        return result;
    }

    private AttemptStartService.ActivityAdmission admission(Access access, Publication publication, boolean presented) {
        if (!enabled) return AttemptStartService.ActivityAdmission.PAUSED;
        if (!current(access, publication)) return AttemptStartService.ActivityAdmission.STALE_PUBLICATION;
        return presented ? AttemptStartService.ActivityAdmission.ALLOWED : AttemptStartService.ActivityAdmission.NOTICE_REQUIRED;
    }

    private boolean current(Access access, Publication publication) {
        return access.currentRevisionId().equals(publication.quizRevisionId())
                && access.publicationVersion() == publication.quizPublicationVersion()
                && publications.currentVersion(publication.quizId()) == publication.activityVersion();
    }

    private Publication read(UUID quizId, UUID id) {
        var publication = publications.read(quizId, id).orElseThrow(() -> new AttemptStartException(ACCESS_DENIED));
        require(publication.policyVersion() == CompletionActivityPublicationService.VERSION
                && CompletionActivityNotice.supports(publication.noticeVersion()), UNSUPPORTED_VERSION);
        return publication;
    }

    private UUID actor() { return subjects.resolve(UUID.randomUUID()).userId(); }

    private <T> T execute(String operation, Supplier<T> action) {
        AttemptTransactions.requireCompatible(transaction.getTransactionManager(), true);
        var timer = Timer.start();
        String outcome = "unknown_outcome";
        try {
            var result = transaction.execute(status -> {
                try { return action.get(); }
                catch (RuntimeException failure) { throw bounded(failure); }
            });
            outcome = result instanceof AttemptStartService.Result started && started.replayed() ? "replayed" : "returned";
            return result;
        } catch (AttemptStartException failure) {
            outcome = failure.reason().name().toLowerCase(Locale.ROOT);
            throw failure;
        } catch (RuntimeException failure) {
            throw new AttemptStartException(operation.equals("start") ? UNKNOWN_OUTCOME : PERSISTENCE_UNAVAILABLE);
        } finally {
            try { timer.stop(metrics.timer("attempt.activity.launch", "version", "1", "operation", operation, "outcome", outcome)); }
            catch (RuntimeException ignored) { /* Telemetry cannot change the command outcome. */ }
        }
    }

    private static AttemptStartException bounded(RuntimeException failure) {
        if (failure instanceof AttemptStartException known) return known;
        if (failure instanceof SubjectResolutionException subject) {
            return new AttemptStartException(switch (subject.reason()) {
                case UNAUTHENTICATED -> UNAUTHENTICATED;
                case UNAVAILABLE -> ELIGIBILITY_UNAVAILABLE;
                default -> ACCESS_DENIED;
            });
        }
        if (failure instanceof PublicationException publication && publication.reason() == PublicationException.Reason.UNAVAILABLE) {
            return new AttemptStartException(ACCESS_DENIED);
        }
        return new AttemptStartException(DatabaseConflictException.from(failure)
                .map(conflict -> conflict.kind() == DatabaseConflictException.Kind.DEADLOCK ? RETRYABLE : IN_PROGRESS)
                .orElse(PERSISTENCE_UNAVAILABLE));
    }
}
