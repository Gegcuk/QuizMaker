package uk.gegc.quizmaker.features.attempt.application.impl;

import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.AuthenticatedSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.DraftCommandService;
import uk.gegc.quizmaker.features.attempt.application.OfflineDraftReplayService;
import uk.gegc.quizmaker.features.attempt.application.OfflinePackageService;
import uk.gegc.quizmaker.features.attempt.application.OfflinePackageService.DraftReplayProof;
import uk.gegc.quizmaker.features.attempt.application.ResponseBatchAcceptanceService;
import uk.gegc.quizmaker.features.attempt.application.StableResponseNormalizer;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Limits;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineReplayContract;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineReplayContract.*;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineReplaySequenceStore;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.config.OfflineDraftReplayProperties;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCommandException;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.CommandIdentity;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Key;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.SubjectResolutionException;
import uk.gegc.quizmaker.features.auth.application.AuthRateLimitStore;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.shared.exception.RateLimitExceededException;

import static uk.gegc.quizmaker.features.attempt.application.OfflineDraftReplayService.Reason.*;

@Service
@ConditionalOnProperty(name = OfflineDraftReplayProperties.ENABLED, havingValue = "true")
@EnableConfigurationProperties(OfflineDraftReplayProperties.class)
public class OfflineDraftReplayServiceImpl implements OfflineDraftReplayService {
    private static final String QUOTA_DIMENSION = "attempt-offline-draft-replay";
    private static final String METRIC = "quizmaker.attempt.offline.replay";

    private final OfflinePackageService packages;
    private final DraftCommandService drafts;
    private final OfflineReplaySequenceStore sequences;
    private final AuthenticatedSubjectResolver subjects;
    private final AuthRateLimitStore quotas;
    private final OfflineDraftReplayProperties settings;
    private final Limits limits;
    private final SecretKeySpec quotaKey;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final MeterRegistry metrics;

    public OfflineDraftReplayServiceImpl(OfflinePackageService packages, DraftCommandService drafts,
            OfflineReplaySequenceStore sequences, AuthenticatedSubjectResolver subjects, AuthRateLimitStore quotas,
            OfflineDraftReplayProperties settings, AuthRateLimitProperties auth, PlatformTransactionManager manager,
            Clock clock, MeterRegistry metrics) {
        this.packages = packages;
        this.drafts = drafts;
        this.sequences = sequences;
        this.subjects = subjects;
        this.quotas = quotas;
        this.settings = settings;
        this.limits = new Limits(settings.maxItems(), settings.maxPackageBytes());
        var installationKey = new SecretKeySpec(auth.getKeySecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        this.quotaKey = new SecretKeySpec(hmac(installationKey, "quizmaker:attempt-offline-draft-replay:v1"), "HmacSHA256");
        this.transaction = AttemptTransactions.readCommitted(manager);
        this.clock = clock;
        this.metrics = metrics;
    }

    @Override public Result replay(Request request) {
        // Joining a single outer transaction would invalidate partial progress. The request owns
        // each command transaction, so there is no hidden suspension of a caller's work.
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new Failure(FAILED);
        long started = System.nanoTime();
        try {
            return replayQueue(request);
        } finally {
            try { metrics.timer(METRIC + ".duration").record(Duration.ofNanos(System.nanoTime() - started)); }
            catch (RuntimeException ignored) { /* Telemetry is independent of replay. */ }
        }
    }

    private Result replayQueue(Request request) {
        Queue queue;
        UUID subject;
        Batch batch;
        try {
            if (request == null || request.attemptId() == null || request.packageId() == null || request.readBatch() == null)
                throw new Failure(INVALID);
            subject = admit(request.attemptId());
            batch = request.readBatch().get();
            queue = validate(request.packageId(), batch);
        } catch (Failure failure) {
            record("batch_rejected", metricReason(failure.reason()));
            throw failure;
        } catch (RateLimitExceededException failure) {
            record("batch_rejected", "denied");
            throw failure;
        } catch (RuntimeException failure) {
            record("batch_rejected", "unavailable");
            throw failure;
        }

        var receipts = new ArrayList<Receipt>(queue.commands().size());
        Step previous = null;
        for (int index = 0; index < queue.commands().size(); index++) {
            var command = queue.commands().get(index);
            var draft = batch.commands().get(index);
            var proof = previous == null ? null : previous.proof();
            try {
                previous = transaction.execute(status -> apply(request, subject, command, draft, proof));
            } catch (Failure stopped) {
                var progress = stopped.progress();
                record(progress == null ? "failed" : "resync", metricReason(stopped.reason()));
                throw new Failure(stopped.reason(), progress == null ? null : new Result(receipts, progress.cursor()));
            } catch (RuntimeException failure) {
                record("failed", "unavailable");
                throw new Failure(FAILED);
            }
            receipts.add(previous.receipt());
            record(previous.receipt().replayed() ? "receipt_returned" : "applied", "none");
        }
        return new Result(receipts, previous.cursor());
    }

    private Step apply(Request request, UUID subject, QueuedCommand command, Draft draft, DraftReplayProof proof) {
        try {
            var scope = packages.authorizeDraftReplay(request.attemptId(), request.packageId(), limits, proof);
            var header = scope.proof().binding().header();
            if (!header.subjectId().equals(subject)) throw new Failure(UNAVAILABLE);
            long next = sequences.next(header.packageId());
            var boundSequence = sequences.sequenceOf(header.packageId(), command.commandId());
            var identity = boundSequence.isEmpty() ? CommandIdentity.FRESH
                    : boundSequence.getAsLong() == command.sequence() ? CommandIdentity.VERIFIED_IDENTICAL : CommandIdentity.CONFLICTING;
            var current = new OnlineState(true, false, subject, scope.access().formId(), header.formSchemaVersion(),
                    scope.access().lifecycle(), next, identity, Optional.empty(), null);
            var decision = OfflineReplayContract.decide(header, scope.proof().draftsAllowed(), request.packageId(),
                    command, current, clock.instant());
            if (decision.outcome() == Outcome.RESYNC) throw stopped(reason(decision.reason()), decision.cursor());

            var cursor = new Cursor(next, scope.access().stateVersion());
            boolean replay = decision.outcome() == Outcome.RETURN_RECEIPT;
            var result = executeDraft(request.attemptId(), draft, cursor);
            if (result.replayed() != replay) throw stopped(CONFLICT, cursor);
            if (!replay) sequences.append(header.packageId(), command.sequence(), command.commandId());
            var receipt = new Receipt(command.sequence(), command.commandId(), result.formItemId(), result.stateVersion(),
                    result.draftVersion(), result.status(), replay);
            return new Step(scope.proof(), receipt, new Cursor(replay ? next : next + 1, cursor.stateVersion()));
        } catch (OfflineContractException invalid) {
            throw new Failure(switch (invalid.reason()) {
                case EXPIRED -> EXPIRED;
                case UNAVAILABLE -> FAILED;
                default -> UNAVAILABLE;
            });
        } catch (Failure stopped) {
            throw stopped;
        } catch (RuntimeException failure) {
            // Avoid retaining JDBC, transaction or provider diagnostics in a rollback failure.
            throw new Failure(FAILED);
        }
    }

    private DraftCommandService.Result executeDraft(UUID attemptId, Draft draft, Cursor cursor) {
        try {
            return drafts.execute(new DraftCommandService.Command(draft.type(), attemptId, draft.formItemId(),
                    draft.expectedStateVersion(), draft.expectedDraftVersion(), Key.from(draft.commandId().toString()),
                    draft.questionType(), draft.response()));
        } catch (DraftCommandException rejected) {
            throw switch (rejected.reason()) {
                case UNAUTHENTICATED -> new Failure(UNAUTHENTICATED);
                case NOT_FOUND, INVALID_INPUT, UNSUPPORTED -> stopped(INVALID, cursor);
                case STALE, INACTIVE -> stopped(STALE, cursor);
                case CONFLICT, IN_PROGRESS, EXPIRED -> stopped(CONFLICT, cursor);
                default -> new Failure(FAILED);
            };
        }
    }

    private static Queue validate(UUID packageId, Batch batch) {
        if (batch == null || batch.commands() == null || batch.commands().isEmpty())
            throw new Failure(INVALID);
        if (batch.commands().size() > ResponseBatchAcceptanceService.MAX_ITEMS
                || batch.bodyBytes() > ResponseBatchAcceptanceService.MAX_BODY_BYTES) throw new Failure(LIMIT);
        var commands = new ArrayList<QueuedCommand>(batch.commands().size());
        for (var draft : batch.commands()) {
            if (draft == null || draft.expectedDraftVersion() < 0 || draft.expectedDraftVersion() == Long.MAX_VALUE
                    || !(draft.type() == Type.SAVE_DRAFT && draft.questionType() != null && draft.response() != null
                    || draft.type() == Type.DELETE_DRAFT && draft.questionType() == null && draft.response() == null))
                throw new Failure(INVALID);
            int textBytes = draft.response() == null ? 0 : maxTextBytes(draft.response());
            commands.add(new QueuedCommand(draft.version(), draft.sequence(), draft.commandId(), draft.type(),
                    draft.formItemId(), draft.expectedStateVersion(), textBytes));
        }
        try {
            var queue = new Queue(batch.version(), packageId, commands, batch.bodyBytes());
            for (var draft : batch.commands()) {
                if (draft.type() == Type.SAVE_DRAFT) {
                    StableResponseNormalizer.validatePayloadLimits(draft.questionType(), draft.response());
                }
            }
            return queue;
        } catch (ResponseAcceptanceException invalid) {
            throw new Failure(INVALID);
        } catch (OfflineContractException invalid) {
            throw new Failure(switch (invalid.reason()) {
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
        } catch (RuntimeException failure) {
            throw new Failure(FAILED);
        }
        long retryAfter;
        try {
            String digest = HexFormat.of().formatHex(hmac(quotaKey, subject.toString()));
            var quota = new AuthRateLimitStore.Quota(digest, QUOTA_DIMENSION, settings.requestsPerWindow(),
                    Duration.ofSeconds(settings.windowSeconds()), true);
            retryAfter = quotas.admit(List.of(quota), true);
        } catch (RuntimeException failure) {
            throw new Failure(FAILED);
        }
        if (retryAfter > 0) throw new RateLimitExceededException("Offline draft replay quota exceeded", retryAfter);
        return subject;
    }

    private static byte[] hmac(SecretKeySpec key, String value) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("Offline replay limiter digest unavailable");
        }
    }

    private static Reason reason(ResyncReason rejected) {
        return switch (rejected) {
            case UNAVAILABLE -> UNAVAILABLE;
            case EXPIRED -> EXPIRED;
            case CONFLICT -> CONFLICT;
            case SEQUENCE_GAP -> SEQUENCE_GAP;
            case STALE_STATE -> STALE;
        };
    }

    private static Failure stopped(Reason reason, Cursor cursor) {
        return new Failure(reason, cursor == null ? null : new Result(List.of(), cursor));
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
        catch (RuntimeException ignored) { /* Telemetry is independent of replay. */ }
    }

    private record Step(DraftReplayProof proof, Receipt receipt, Cursor cursor) { }
}
