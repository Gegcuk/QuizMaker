package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.assignment.application.AssignmentStartContextService;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Context;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.attempt.application.AssignedCompletionActivityService;
import uk.gegc.quizmaker.features.attempt.application.AuthenticatedSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubject;
import uk.gegc.quizmaker.features.attempt.domain.repository.AssignedActivityNoticeRepository;
import uk.gegc.quizmaker.features.quiz.application.CompletionActivityPublicationService;
import uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CompletionActivityNotice;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.require;

@Service
public class AssignedCompletionActivityServiceImpl implements AssignedCompletionActivityService {
    private final AssignmentStartContextService assignments;
    private final QuizPracticeSourceService sources;
    private final CompletionActivityPublicationService publications;
    private final AssignedActivityNoticeRepository notices;
    private final AuthenticatedSubjectResolver subjects;
    private final Clock clock;
    private final TransactionTemplate transaction;
    private final MeterRegistry metrics;
    private final boolean enabled;

    public AssignedCompletionActivityServiceImpl(AssignmentStartContextService assignments, QuizPracticeSourceService sources,
            CompletionActivityPublicationService publications, AssignedActivityNoticeRepository notices,
            AuthenticatedSubjectResolver subjects, Clock clock, MeterRegistry metrics, PlatformTransactionManager manager,
            Environment environment) {
        this.assignments = assignments;
        this.sources = sources;
        this.publications = publications;
        this.notices = notices;
        this.subjects = subjects;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = AttemptTransactions.readCommitted(manager);
        this.enabled = CompletionActivityStartServiceImpl.participantFlowEnabled(environment, "assigned-completion-activity-start-enabled");
    }

    @Override public boolean enabled() { return enabled; }

    @Override public Preview preview(Reference reference, UUID activityId) {
        require(reference != null && activityId != null, INVALID_INPUT);
        AttemptTransactions.requireCompatible(transaction.getTransactionManager(), true);
        var timer = Timer.start();
        String outcome = "unavailable";
        try {
            var preview = transaction.execute(status -> {
                try {
                    var subject = subjects.resolve(UUID.randomUUID());
                    var launch = read(assignments.lockPreviewPublication(reference, subject), activityId);
                    require(launch.assignment().facts().publication() != AssignmentEligibility.Publication.REVOKED, ACCESS_DENIED);
                    require(launch.assignment().facts().publication() == AssignmentEligibility.Publication.CURRENT, STALE_PUBLICATION);
                    require(enabled, STARTS_PAUSED);
                    var publication = launch.publication();
                    UUID notice = notices.issue(reference.snapshotId(), subject.userId(), clock.instant().truncatedTo(ChronoUnit.MICROS));
                    return new Preview(publication, launch.source().title(), launch.assignment().assignment().definition().availability().closesAt(), notice,
                            CompletionActivityNotice.text(publication.noticeVersion(), CompletionActivityNotice.Audience.ASSIGNED));
                } catch (RuntimeException failure) { throw AttemptStartServiceImpl.translate(failure); }
            });
            outcome = "returned";
            return preview;
        } catch (RuntimeException failure) {
            var bounded = AttemptStartServiceImpl.translate(failure);
            outcome = bounded.reason().name().toLowerCase(Locale.ROOT);
            throw bounded;
        } finally {
            try { timer.stop(metrics.timer("quizmaker.attempt.assignment.activity.preview", "outcome", outcome)); }
            catch (RuntimeException ignored) { /* Telemetry must not affect the preview. */ }
        }
    }

    @Override public Launch lockForStart(Reference reference, UUID activityId, AttemptSubject subject) {
        return read(assignments.lockAuthorizedPublication(reference, subject), activityId);
    }

    private Launch read(Context context, UUID activityId) {
        var definition = context.assignment().definition();
        require(activityId.equals(definition.policy().completionActivityPublicationId()), ACCESS_DENIED);
        var source = sources.lockPublishedRevision(definition.quizRevisionId());
        var publication = publications.read(source.quizId(), activityId)
                .orElseThrow(() -> new AttemptStartException(ACCESS_DENIED));
        require(source.revisionId().equals(publication.quizRevisionId()) && definition.availability().closesAt() != null,
                PERSISTENCE_UNAVAILABLE);
        require(publication.policyVersion() == CompletionActivityPublicationService.VERSION
                && CompletionActivityNotice.supports(publication.noticeVersion()), UNSUPPORTED_VERSION);
        return new Launch(context, source, publication);
    }
}
