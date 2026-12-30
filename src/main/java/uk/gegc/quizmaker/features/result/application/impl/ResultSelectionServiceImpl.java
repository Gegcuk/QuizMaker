package uk.gegc.quizmaker.features.result.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.AttemptLifecycleService;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.result.application.CapturedResultRelease;
import uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException;
import uk.gegc.quizmaker.features.result.domain.repository.ResultReleaseRepository;
import uk.gegc.quizmaker.features.result.application.ResultSelectionService;
import uk.gegc.quizmaker.features.result.application.ResultSelectionVersionApplied;
import uk.gegc.quizmaker.features.result.domain.model.ResultSelection.*;
import uk.gegc.quizmaker.features.result.domain.repository.ResultSelectionRepository;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;
import uk.gegc.quizmaker.shared.transaction.TransactionCallbacks;

import static uk.gegc.quizmaker.features.result.domain.model.ResultSelection.require;
import static uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Reason.*;

@Service
public class ResultSelectionServiceImpl implements ResultSelectionService {
    private static final int SCORE_BATCH_SIZE = 128;
    private static final Comparator<ScopeKey> SCOPE_ORDER = Comparator.comparing(ScopeKey::subjectId)
            .thenComparing(ScopeKey::contextKind).thenComparing(ScopeKey::contextId).thenComparingLong(ScopeKey::contextVersion)
            .thenComparing(ScopeKey::revisionId).thenComparing(ScopeKey::policyHash).thenComparing(ScopeKey::formKey);
    private final ResultSelectionRepository results;
    private final ResultReleaseRepository releases;
    private final AttemptLifecycleService lifecycle;
    private final Clock clock;
    private final PlatformTransactionManager manager;
    private final TransactionTemplate transaction;
    private final MeterRegistry metrics;
    private final ApplicationEventPublisher events;

    public ResultSelectionServiceImpl(ResultSelectionRepository results, ResultReleaseRepository releases,
                                      AttemptLifecycleService lifecycle, Clock clock,
                                      PlatformTransactionManager manager, MeterRegistry metrics,
                                      ApplicationEventPublisher events) {
        this.results = results;
        this.releases = releases;
        this.lifecycle = lifecycle;
        this.clock = clock;
        this.manager = manager;
        this.transaction = AttemptTransactions.readCommitted(manager);
        this.metrics = metrics;
        this.events = events;
    }

    @Override public Location projectReleased(UUID resultId) {
        require(resultId != null, INVALID_INPUT);
        return execute("release", true, () -> {
            // A projection created from official release already validated its immutable source.
            // An early score is only participant disclosure and still needs the official evidence.
            var existing = results.officialProjection(resultId);
            if (existing.isPresent()) {
                committed("release", "replayed");
                return existing.get();
            }
            var grade = results.grade(resultId);
            var scope = results.start(grade.attemptId()).scope();
            var release = CapturedResultRelease.find(releases, resultId, grade.gradedAt(),
                    () -> scope.contextKind() == ContextKind.ASSIGNMENT || releases.assignmentBound(grade.attemptId()))
                    .orElseThrow(() -> new Failure(NOT_READY)).release();
            UUID scopeId = results.lockScope(scope);
            existing = results.location(resultId);
            if (existing.isPresent()) {
                committed("release", "replayed");
                return existing.get();
            }
            var risk = results.risk(grade.attemptId());
            risk.ifPresent(evidence ->
                    require(scopeId.equals(evidence.scopeId()) && evidence.cancellationId() == null, CORRUPT));
            var original = new Version(release.id(), resultId, 1, Disposition.RELEASED, grade.basisPoints());
            results.insertFirst(scopeId, original, grade);
            if (risk.isPresent()) results.settleRisk(grade.attemptId());
            TransactionCallbacks.afterCommit(() -> {
                count("release", "applied");
                releaseLag(release.releasedAt());
            });
            return new Location(scopeId, scope, resultId);
        });
    }

    @Override public Location projectEarlyScore(UUID resultId) {
        require(resultId != null, INVALID_INPUT);
        return execute("early_score", true, () -> {
            var grade = results.grade(resultId);
            require(results.earlyScoreEnabled(grade.attemptId()), UNSUPPORTED);
            var scope = results.start(grade.attemptId()).scope();
            UUID scopeId = results.lockScope(scope);
            var existing = results.location(resultId);
            if (existing.isPresent()) {
                require(existing.get().scopeId().equals(scopeId), CORRUPT);
                return existing.get();
            }
            var risk = results.risk(grade.attemptId());
            risk.ifPresent(evidence ->
                    require(scopeId.equals(evidence.scopeId()) && evidence.cancellationId() == null, CORRUPT));
            var disclosure = UUID.randomUUID();
            results.recordEarlyScore(resultId, disclosure);
            results.insertFirst(scopeId, new Version(disclosure, resultId, 1, Disposition.RELEASED, grade.basisPoints()), grade);
            if (risk.isPresent()) results.settleRisk(grade.attemptId());
            committed("early_score", "applied");
            return new Location(scopeId, scope, resultId);
        });
    }

    @Override public Map<UUID, Location> projectFormalScores(List<FormalScore> scores) {
        if (scores.isEmpty()) return Map.of();
        return execute("formal_scores", true, () -> {
            var prepared = new HashMap<UUID, Location>();
            for (int offset = 0; offset < scores.size(); offset += SCORE_BATCH_SIZE) {
                prepareFormalScores(scores.subList(offset, Math.min(offset + SCORE_BATCH_SIZE, scores.size())), prepared);
            }
            return prepared;
        });
    }

    private void prepareFormalScores(List<FormalScore> scores, Map<UUID, Location> prepared) {
        var resultIds = scores.stream().map(FormalScore::resultId).toList();
        var grades = results.grades(resultIds);
        require(grades.size() == resultIds.size(), NOT_READY);
        var attempts = grades.values().stream().map(ResultSelectionRepository.GradedSource::attemptId).distinct().toList();
        var starts = results.starts(attempts);
        require(starts.size() == attempts.size() && starts.values().stream()
                .allMatch(start -> start.scope().contextKind() == ContextKind.ASSIGNMENT), UNSUPPORTED);

        var officialIds = scores.stream().filter(FormalScore::officiallyReleased).map(FormalScore::resultId).toList();
        var earlyAttempts = scores.stream().filter(score -> !score.officiallyReleased())
                .map(score -> grades.get(score.resultId()).attemptId()).toList();
        if (!earlyAttempts.isEmpty()) {
            require(results.earlyScoreAttempts(earlyAttempts).size() == earlyAttempts.size(), UNSUPPORTED);
        }
        var scheduled = releases.scheduledRules(officialIds);
        var official = releases.findAll(officialIds);
        require(official.size() == officialIds.size(), NOT_READY);
        var manual = releases.manualRules(official.values().stream().filter(release -> release.manual())
                .map(release -> release.resultId()).toList());
        for (var id : officialIds) {
            CapturedResultRelease.validate(official.get(id), grades.get(id).gradedAt(),
                    Optional.ofNullable(scheduled.get(id)), Optional.ofNullable(manual.get(id)), () -> true)
                    .orElseThrow(() -> new Failure(NOT_READY));
        }

        var keys = starts.values().stream().map(ResultSelectionRepository.Start::scope).distinct().sorted(SCOPE_ORDER).toList();
        var scopes = results.lockScopes(keys);
        require(scopes.size() == keys.size(), CORRUPT);
        var existing = results.locations(resultIds);
        var risks = results.risks(attempts);
        for (var score : scores) {
            var id = score.resultId();
            var grade = grades.get(id);
            var key = starts.get(grade.attemptId()).scope();
            var scopeId = scopes.get(key);
            var location = new Location(scopeId, key, id);
            var retained = existing.get(id);
            if (retained != null) {
                require(retained.equals(location), CORRUPT);
            } else {
                var risk = risks.get(grade.attemptId());
                require(risk == null || scopeId.equals(risk.scopeId()) && risk.cancellationId() == null, CORRUPT);
                UUID evidence = score.officiallyReleased() ? official.get(id).id() : UUID.randomUUID();
                if (!score.officiallyReleased()) results.recordEarlyScore(id, evidence);
                results.insertFirst(scopeId, new Version(evidence, id, 1, Disposition.RELEASED, grade.basisPoints()), grade);
                if (risk != null) results.settleRisk(grade.attemptId());
                committed("formal_scores", "applied");
            }
            require(prepared.putIfAbsent(id, location) == null, CORRUPT);
        }
    }

    @Override public Version projectVersion(Version version) {
        require(version != null && version.number() > 1, INVALID_INPUT);
        return execute("version", true, () -> {
            var location = results.location(version.resultId()).orElseThrow(() -> new Failure(NOT_READY));
            require(results.scope(location.scopeId(), true).isPresent(), CORRUPT);
            var replay = results.event(version.eventId());
            if (replay.isPresent()) {
                require(replay.get().equals(version), CONFLICT);
                committed("version", "replayed");
                return replay.get();
            }
            require(results.version(version.resultId(), version.number()).isEmpty(), CONFLICT);
            boolean assignment = location.scope().contextKind() == ContextKind.ASSIGNMENT;
            require(!assignment || results.matchesCurrentVersions(location.scopeId()), NOT_READY);
            var before = assignment ? selectedVersion(location.scopeId()) : null;
            boolean applied = results.insertVersion(version);
            if (applied && assignment) {
                var after = selectedVersion(location.scopeId());
                results.recordCorrectionEffect(version.eventId(), new CorrectionEffect(location.scopeId(), before, after));
                events.publishEvent(new ResultSelectionVersionApplied(version.resultId()));
            }
            committed("version", applied ? "applied" : "stale");
            return version;
        });
    }

    private SelectedVersion selectedVersion(UUID scopeId) {
        return SelectedVersion.from(results.read(scopeId).view().selected());
    }

    @Override public RiskConsent recordRiskConsent(RiskConsent consent) {
        require(consent != null, INVALID_INPUT);
        boolean participating = TransactionSynchronizationManager.isActualTransactionActive();
        return execute("consent", true, () -> {
            // A fresh binding belongs to the start transaction. Replays may read the retained receipt later.
            var existing = results.risk(consent.attemptId());
            if (existing.isPresent()) return replayConsent(consent, existing.get().consent());
            require(participating, NOT_READY);
            require(lifecycle.startedInCurrentTransaction(consent.attemptId()), CONFLICT);
            var started = lifecycle.lock(consent.attemptId());
            require(started.rowVersion() == 1 && started.state().execution() == AttemptLifecycle.Execution.IN_PROGRESS
                    && started.state().answers() == AttemptLifecycle.AnswerCollection.NOT_STARTED, CONFLICT);
            var start = results.start(consent.attemptId());
            require(start.scope().contextKind() == ContextKind.ASSIGNMENT, UNSUPPORTED);
            require(consent.policySnapshotId().equals(start.policySnapshotId())
                    && consent.deadline().equals(start.deadline()) && !consent.acceptedAt().isAfter(start.startedAt()), CONFLICT);
            UUID scopeId = results.lockScope(start.scope());
            existing = results.risk(consent.attemptId());
            if (existing.isPresent()) return replayConsent(consent, existing.get().consent());
            require(!results.hasGrade(consent.attemptId()), CONFLICT);
            var prior = results.read(scopeId).view().selected();
            require(prior != null && prior.resultId().equals(consent.predecessorId())
                    && prior.version() == consent.predecessorVersion(), CONFLICT);
            results.insertRisk(scopeId, consent, start.startedAt());
            committed("consent", "applied");
            return consent;
        });
    }

    private RiskConsent replayConsent(RiskConsent supplied, RiskConsent recorded) {
        require(recorded.equals(supplied), CONFLICT);
        committed("consent", "replayed");
        return recorded;
    }

    @Override public void cancelRiskWithoutResult(UUID attemptId, UUID cancellationId) {
        require(attemptId != null && cancellationId != null, INVALID_INPUT);
        execute("cancel", true, () -> {
            var risk = results.risk(attemptId).orElseThrow(() -> new Failure(NOT_READY));
            cancel(attemptId, cancellationId, risk);
            return null;
        });
    }

    @Override public void cancelBoundRiskIfPresent(UUID attemptId, UUID cancellationId) {
        require(attemptId != null && cancellationId != null, INVALID_INPUT);
        execute("cancel", true, () -> {
            results.risk(attemptId).ifPresent(risk -> cancel(attemptId, cancellationId, risk));
            return null;
        });
    }

    private void cancel(UUID attemptId, UUID cancellationId, ResultSelectionRepository.Risk evidence) {
        require("CANCELLED".equals(results.lockAttemptState(attemptId)), CONFLICT);
        require(results.scope(evidence.scopeId(), true).isPresent(), CORRUPT);
        var risk = results.risk(attemptId).orElseThrow(() -> new Failure(CORRUPT));
        if (risk.cancellationId() != null) {
            require(cancellationId.equals(risk.cancellationId()), CONFLICT);
            committed("cancel", "replayed");
        } else {
            require(!results.hasGrade(attemptId), CONFLICT);
            results.cancelRisk(attemptId, cancellationId);
            committed("cancel", "applied");
        }
    }

    @Override public Optional<View> read(Location location) {
        requireLocation(location);
        return execute("read", false, () -> {
            // A locking read gives a consistent view across all indexed lookups under RC.
            var key = results.scope(location.scopeId(), false);
            if (key.isEmpty() || !key.get().equals(location.scope())
                    || results.location(location.resultId()).filter(location::equals).isEmpty()) return Optional.empty();
            var projection = results.read(location.scopeId());
            committed("read", "read");
            if (projection.bestScoreTie()) committed("read", "best_score_tie");
            return Optional.of(projection.view());
        });
    }

    @Override public View rebuild(Location location) {
        requireLocation(location);
        return execute("rebuild", true, () -> {
            require(results.scope(location.scopeId(), true).filter(location.scope()::equals).isPresent()
                    && results.location(location.resultId()).filter(location::equals).isPresent(), NOT_READY);
            boolean repaired = results.rebuild(location.scopeId());
            var rebuilt = results.read(location.scopeId());
            committed("rebuild", repaired ? "drift_repaired" : "rebuilt");
            if (rebuilt.bestScoreTie()) committed("rebuild", "best_score_tie");
            return rebuilt.view();
        });
    }

    private static void requireLocation(Location location) {
        require(location != null && location.scopeId() != null && location.scope() != null
                && location.resultId() != null, INVALID_INPUT);
    }

    private <T> T execute(String operation, boolean write, Supplier<T> action) {
        AttemptTransactions.requireCompatible(manager, write);
        try {
            return transaction.execute(status -> {
                try {
                    return action.get();
                } catch (RuntimeException failure) {
                    throw safe(failure);
                }
            });
        } catch (RuntimeException failure) {
            var bounded = safe(failure);
            count(operation, bounded.reason().name().toLowerCase(Locale.ROOT));
            throw bounded;
        }
    }

    private static Failure safe(RuntimeException failure) {
        if (failure instanceof Failure bounded) return new Failure(bounded.reason());
        if (failure instanceof ResultReleaseException release) return new Failure(switch (release.reason()) {
            case CORRUPT -> CORRUPT;
            case UNSUPPORTED -> UNSUPPORTED;
            case NOT_READY -> NOT_READY;
            case BUSY, RETRYABLE -> BUSY;
            default -> UNAVAILABLE;
        });
        if (failure instanceof DuplicateKeyException) return new Failure(CONFLICT);
        if (failure instanceof PessimisticLockingFailureException || DatabaseConflictException.from(failure).isPresent())
            return new Failure(BUSY);
        return new Failure(UNAVAILABLE);
    }

    private void committed(String operation, String outcome) {
        TransactionCallbacks.afterCommit(() -> count(operation, outcome));
    }

    private void releaseLag(Instant releasedAt) {
        try {
            var lag = Duration.between(releasedAt, clock.instant());
            metrics.timer("quizmaker.result.selection.release.lag", "version", "1")
                    .record(lag.isNegative() ? Duration.ZERO : lag);
        } catch (RuntimeException ignored) {
            // Telemetry cannot invalidate the committed import.
        }
    }

    private void count(String operation, String outcome) {
        try {
            metrics.counter("quizmaker.result.selection", "version", "1", "operation", operation, "outcome", outcome)
                    .increment();
        } catch (RuntimeException ignored) {
            // Telemetry does not affect the transaction or its acknowledgement.
        }
    }
}
