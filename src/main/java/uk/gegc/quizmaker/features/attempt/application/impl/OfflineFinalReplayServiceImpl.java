package uk.gegc.quizmaker.features.attempt.application.impl;

import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.AttemptSubmissionService;
import uk.gegc.quizmaker.features.attempt.application.AuthenticatedSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.OfflineFinalReplayService;
import uk.gegc.quizmaker.features.attempt.application.OfflinePackageService;
import uk.gegc.quizmaker.features.attempt.application.ResponseAcceptanceService;
import uk.gegc.quizmaker.features.attempt.application.ResponseBatchAcceptanceService;
import uk.gegc.quizmaker.features.attempt.application.StableResponseNormalizer;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Limits;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageStore.Stored;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineReplayContract;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineReplayContract.*;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineReplaySequenceStore;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.config.OfflineFinalReplayProperties;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.CommandIdentity;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.Execution;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Key;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.SubjectResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.model.submission.AttemptSubmissionException;
import uk.gegc.quizmaker.features.auth.application.AuthRateLimitStore;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.shared.exception.RateLimitExceededException;

import static uk.gegc.quizmaker.features.attempt.application.OfflineFinalReplayService.Reason.*;

@Service
@ConditionalOnProperty(name = OfflineFinalReplayProperties.ENABLED, havingValue = "true")
@EnableConfigurationProperties(OfflineFinalReplayProperties.class)
public class OfflineFinalReplayServiceImpl implements OfflineFinalReplayService {
    private static final String DIMENSION = "attempt-offline-final-replay";
    private static final String METRIC = "quizmaker.attempt.offline.final-replay";
    private final OfflinePackageService packages;
    private final ResponseAcceptanceService answers;
    private final AttemptSubmissionService submissions;
    private final OfflineReplaySequenceStore sequences;
    private final AuthenticatedSubjectResolver subjects;
    private final OfflineReplayQuota quota;
    private final Limits limits;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final MeterRegistry metrics;

    public OfflineFinalReplayServiceImpl(OfflinePackageService packages, ResponseAcceptanceService answers,
            AttemptSubmissionService submissions, OfflineReplaySequenceStore sequences, AuthenticatedSubjectResolver subjects,
            AuthRateLimitStore quotas, OfflineFinalReplayProperties settings, AuthRateLimitProperties auth,
            PlatformTransactionManager manager, Clock clock, MeterRegistry metrics) {
        this.packages = packages;
        this.answers = answers;
        this.submissions = submissions;
        this.sequences = sequences;
        this.subjects = subjects;
        this.quota = new OfflineReplayQuota(quotas, auth, DIMENSION, settings.requestsPerWindow(), settings.windowSeconds());
        this.limits = new Limits(settings.maxItems(), settings.maxPackageBytes());
        this.transaction = AttemptTransactions.readCommitted(manager);
        this.clock = clock;
        this.metrics = metrics;
    }

    @Override public Result replay(Request request) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new Failure(FAILED);
        long started = System.nanoTime();
        try {
            return replayQueue(request);
        } finally {
            try { metrics.timer(METRIC + ".duration").record(Duration.ofNanos(System.nanoTime() - started)); }
            catch (RuntimeException ignored) { /* Telemetry cannot change the outcome. */ }
        }
    }

    private Result replayQueue(Request request) {
        Batch batch;
        Queue queue;
        UUID subject;
        try {
            if (request == null || request.attemptId() == null || request.packageId() == null || request.readBatch() == null)
                throw new Failure(INVALID);
            subject = admit(request.attemptId());
            batch = request.readBatch().get();
            queue = validate(request.packageId(), batch);
        } catch (Failure failure) {
            record("batch_rejected", metricReason(failure.reason()));
            throw failure;
        } catch (RateLimitExceededException limited) {
            record("batch_rejected", "denied");
            throw limited;
        } catch (RuntimeException failure) {
            record("batch_rejected", "unavailable");
            throw new Failure(FAILED);
        }

        int size = queue.commands().size();
        try { metrics.summary(METRIC + ".batch-size").record(size); }
        catch (RuntimeException ignored) { /* Telemetry cannot change the outcome. */ }
        var receipts = new ArrayList<Receipt>(size);
        Step last = null;
        for (int index = 0; index < size; index++) {
            var queued = queue.commands().get(index);
            var command = batch.commands().get(index);
            Stored proof = last == null ? null : last.binding();
            try {
                last = transaction.execute(status -> apply(request, subject, queued, command, proof));
            } catch (Failure stopped) {
                var progress = stopped.progress();
                record(progress == null ? "failed" : "resync", metricReason(stopped.reason()));
                throw new Failure(stopped.reason(), progress == null ? null : new Result(receipts, progress.cursor()));
            } catch (RuntimeException unknown) {
                record("failed", "unavailable");
                throw new Failure(FAILED);
            }
            receipts.add(last.receipt());
            record(last.receipt().replayed() ? "receipt_returned" : "applied", "none");
        }
        return new Result(receipts, last.progress());
    }

    private Step apply(Request request, UUID subject, QueuedCommand queued, Command command, Stored proof) {
        try {
            var scope = packages.authorizeFinalReplay(request.attemptId(), request.packageId(), limits, proof);
            var header = scope.binding().header();
            if (!header.subjectId().equals(subject)) throw new Failure(UNAVAILABLE);
            var lifecycle = scope.access().lifecycle();
            long next = sequences.next(header.packageId());
            var binding = sequences.sequenceOf(header.packageId(), queued.commandId());
            var identity = binding.isEmpty() ? CommandIdentity.FRESH : binding.getAsLong() == queued.sequence()
                    ? CommandIdentity.VERIFIED_IDENTICAL : CommandIdentity.CONFLICTING;
            var current = new OnlineState(true, false, subject, scope.access().formId(), header.formSchemaVersion(),
                    lifecycle, next, identity, Optional.empty(), null);
            // Both versions of the authenticated v1 manifest advertise these two command types.
            var decision = OfflineReplayContract.decideSequence(header, true, request.packageId(), queued, current, clock.instant());
            var progress = new Progress(next, lifecycle.rowVersion(), lifecycle.state().execution());
            if (decision.outcome() == Outcome.RESYNC)
                throw stopped(reason(decision.reason()), decision.cursor() == null ? null : progress);

            boolean replay = decision.outcome() == Outcome.RETURN_RECEIPT;
            boolean submit = command.type() == Type.SUBMIT_ATTEMPT;
            if (replay && submit && !lifecycle.state().terminal()) throw stopped(CONFLICT, progress);
            var receipt = execute(request.attemptId(), command, replay, progress);
            if (receipt.replayed() != replay) throw stopped(CONFLICT, progress);
            if (replay && submit && !OfflineReplayContract.matchesSubmittedVersion(queued, lifecycle,
                    request.attemptId(), receipt.stateVersion())) throw stopped(STALE, progress);
            if (!replay) {
                sequences.append(header.packageId(), queued.sequence(), queued.commandId());
                progress = new Progress(next + 1, receipt.stateVersion(), submit ? Execution.SUBMITTED : Execution.IN_PROGRESS);
            }
            return new Step(scope.binding(), receipt, progress);
        } catch (OfflineContractException failure) {
            throw new Failure(switch (failure.reason()) {
                case EXPIRED -> EXPIRED;
                case UNAVAILABLE -> FAILED;
                default -> UNAVAILABLE;
            });
        } catch (Failure stopped) {
            throw stopped;
        } catch (RuntimeException failure) {
            // Discard driver or payload diagnostics before transaction completion can log them.
            throw new Failure(FAILED);
        }
    }

    private Receipt execute(UUID attemptId, Command command, boolean replay, Progress progress) {
        var key = Key.from(command.commandId().toString());
        try {
            if (command.type() == Type.SUBMIT_ANSWER) {
                var result = answers.accept(new ResponseAcceptanceService.Command(attemptId, command.formItemId(),
                        command.expectedStateVersion(), key, command.questionType(), command.response()));
                return new Receipt(command.sequence(), command.commandId(), command.type(), result.acceptedResponseId(),
                        result.stateVersion(), result.replayed());
            }
            var result = submissions.submit(new AttemptSubmissionService.Command(attemptId, command.expectedStateVersion(),
                    command.completionConfirmed(), key));
            return new Receipt(command.sequence(), command.commandId(), command.type(), result.submissionId(),
                    result.stateVersion(), result.replayed());
        } catch (ResponseAcceptanceException failure) {
            throw switch (failure.reason()) {
                case UNAUTHENTICATED -> new Failure(UNAUTHENTICATED);
                case NOT_FOUND -> new Failure(UNAVAILABLE);
                case INVALID_INPUT, UNSUPPORTED -> stopped(INVALID, progress);
                case CONFLICT, IN_PROGRESS -> stopped(CONFLICT, progress);
                case STALE, INACTIVE, EXPIRED -> stopped(STALE, progress);
                default -> new Failure(FAILED);
            };
        } catch (AttemptSubmissionException failure) {
            throw switch (failure.reason()) {
                case UNAUTHENTICATED -> new Failure(UNAUTHENTICATED);
                case NOT_FOUND -> new Failure(UNAVAILABLE);
                case INVALID_INPUT, UNSUPPORTED, INCOMPLETE, CONFIRMATION_REQUIRED -> stopped(INVALID, progress);
                case CONFLICT, IN_PROGRESS -> stopped(CONFLICT, progress);
                case STALE, INACTIVE, EXPIRED -> stopped(STALE, progress);
                case CORRUPT -> replay ? stopped(STALE, progress) : new Failure(FAILED);
                default -> new Failure(FAILED);
            };
        }
    }

    private static Queue validate(UUID packageId, Batch batch) {
        if (batch == null || batch.commands() == null || batch.commands().isEmpty()) throw new Failure(INVALID);
        if (batch.commands().size() > ResponseBatchAcceptanceService.MAX_ITEMS
                || batch.bodyBytes() > ResponseBatchAcceptanceService.MAX_BODY_BYTES) throw new Failure(LIMIT);
        var commands = new ArrayList<QueuedCommand>(batch.commands().size());
        for (var command : batch.commands()) {
            if (command == null || command.type() == null) throw new Failure(INVALID);
            boolean valid = switch (command.type()) {
                case SUBMIT_ANSWER -> command.questionType() != null && command.response() != null && command.completionConfirmed() == null;
                case SUBMIT_ATTEMPT -> command.completionConfirmed() != null && command.questionType() == null && command.response() == null;
                default -> false;
            };
            if (!valid) throw new Failure(INVALID);
            int textBytes = command.response() == null ? 0 : maxTextBytes(command.response());
            commands.add(new QueuedCommand(command.version(), command.sequence(), command.commandId(), command.type(),
                    command.formItemId(), command.expectedStateVersion(), textBytes));
        }
        try {
            var queue = new Queue(batch.version(), packageId, commands, batch.bodyBytes());
            for (var command : batch.commands()) {
                if (command.type() == Type.SUBMIT_ANSWER)
                    StableResponseNormalizer.validatePayloadLimits(command.questionType(), command.response());
            }
            return queue;
        } catch (ResponseAcceptanceException failure) {
            throw new Failure(INVALID);
        } catch (OfflineContractException failure) {
            throw new Failure(switch (failure.reason()) {
                case LIMIT -> LIMIT;
                case SEQUENCE_GAP -> SEQUENCE_GAP;
                default -> INVALID;
            });
        }
    }

    private static int maxTextBytes(JsonNode node) {
        if (node.isTextual()) return node.textValue().getBytes(StandardCharsets.UTF_8).length;
        int max = 0;
        for (JsonNode child : node) max = Math.max(max, maxTextBytes(child));
        return max;
    }

    private UUID admit(UUID attemptId) {
        UUID subject;
        try {
            subject = subjects.resolve(attemptId).userId();
        } catch (SubjectResolutionException failure) {
            throw new Failure(switch (failure.reason()) {
                case UNAUTHENTICATED -> UNAUTHENTICATED;
                case UNAVAILABLE -> FAILED;
                default -> UNAVAILABLE;
            });
        }
        long retryAfter = quota.admit(subject);
        if (retryAfter > 0) throw new RateLimitExceededException("Offline final replay quota exceeded", retryAfter);
        return subject;
    }

    private static Failure stopped(Reason reason, Progress cursor) {
        return new Failure(reason, cursor == null ? null : new Result(List.of(), cursor));
    }

    private static Reason reason(ResyncReason reason) {
        return switch (reason) {
            case UNAVAILABLE -> UNAVAILABLE;
            case EXPIRED -> EXPIRED;
            case CONFLICT -> CONFLICT;
            case SEQUENCE_GAP -> SEQUENCE_GAP;
            case STALE_STATE -> STALE;
        };
    }

    private static String metricReason(Reason reason) {
        return switch (reason) {
            case MALFORMED, INVALID -> "invalid";
            case LIMIT -> "limit";
            case UNAUTHENTICATED, UNAVAILABLE -> "denied";
            case EXPIRED -> "expired";
            case CONFLICT -> "conflict";
            case SEQUENCE_GAP -> "sequence_gap";
            case STALE -> "stale_state";
            case FAILED -> "unavailable";
        };
    }

    private void record(String outcome, String reason) {
        try { metrics.counter(METRIC, "outcome", outcome, "reason", reason).increment(); }
        catch (RuntimeException ignored) { /* Telemetry cannot change the outcome. */ }
    }

    private record Step(Stored binding, Receipt receipt, Progress progress) { }
}
