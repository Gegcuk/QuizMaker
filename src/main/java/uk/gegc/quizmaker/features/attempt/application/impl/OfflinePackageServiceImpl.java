package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService;
import uk.gegc.quizmaker.features.attempt.application.AttemptLifecycleService;
import uk.gegc.quizmaker.features.attempt.application.AttemptReadFactsService;
import uk.gegc.quizmaker.features.attempt.application.AuthenticatedSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.OfflinePackageService;
import uk.gegc.quizmaker.features.attempt.application.ParticipantFormProjector;
import uk.gegc.quizmaker.features.attempt.application.PolicySnapshotService;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Eligibility;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Limits;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageCrypto;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageStore;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageStore.Stored;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FormMaterializationException;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.Execution;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AnswerChangeMode;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.SubjectResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository;

import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.require;

@Service
public class OfflinePackageServiceImpl implements OfflinePackageService {
    private final AuthenticatedSubjectResolver subjects;
    private final AcceptedResponseRepository responses;
    private final AttemptLifecycleService lifecycle;
    private final AttemptAccessService access;
    private final AttemptReadFactsService facts;
    private final PolicySnapshotService snapshots;
    private final PracticeLanguageProjection languages;
    private final OfflinePackageStore store;
    private final OfflineRetentionGuard retention;
    private final OfflinePackageCrypto crypto;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public OfflinePackageServiceImpl(AuthenticatedSubjectResolver subjects, AcceptedResponseRepository responses,
            AttemptLifecycleService lifecycle, AttemptAccessService access, AttemptReadFactsService facts,
            PolicySnapshotService snapshots, PracticeLanguageProjection languages,
            OfflinePackageStore store, OfflineRetentionGuard retention, OfflinePackageCrypto crypto, Clock clock, MeterRegistry metrics,
            PlatformTransactionManager manager) {
        this.subjects = subjects;
        this.responses = responses;
        this.lifecycle = lifecycle;
        this.access = access;
        this.facts = facts;
        this.snapshots = snapshots;
        this.languages = languages;
        this.store = store;
        this.retention = retention;
        this.crypto = crypto;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = AttemptTransactions.readCommitted(manager);
    }

    @Override public Package issue(Command command, Limits limits) {
        var observation = new IssuanceObservation();
        try {
            return execute(() -> {
                require(command != null && command.commandId() != null && command.formId() != null
                        && command.expectedStateVersion() >= 0 && limits != null, INVALID);
                var scope = authorize(command.attemptId());
                require(command.formId().equals(scope.access().formId()), STALE_STATE);
                var existing = store.lockPackage(command.attemptId());
                if (existing.isPresent()) {
                    var stored = existing.get();
                    requireUsable(scope, stored, now());
                    require(stored.commandId().equals(command.commandId())
                            && stored.header().issuedStateVersion() == command.expectedStateVersion(), CONFLICT);
                    var result = authenticated(scope, stored, limits);
                    observation.eligible();
                    observation.afterCompletion("reused", 0);
                    return result;
                }
                require(!store.used(command.attemptId()), EXPIRED);
                require(command.expectedStateVersion() == scope.access().stateVersion(), STALE_STATE);
                return issueFresh(scope, command, limits, observation);
            });
        } catch (OfflineContractException failure) {
            var reason = failure.reason();
            String version = reason == INVALID || reason == UNSUPPORTED_VERSION ? "unknown" : "v1";
            String label = reason.name().toLowerCase(Locale.ROOT);
            if (!observation.afterCompletion) record("issuance", reason == UNAVAILABLE ? "failed" : "rejected", version, label);
            if (!observation.eligible && reason != UNAVAILABLE) record("eligibility", "rejected", version, label);
            throw failure;
        } catch (AttemptTransactionException failure) {
            record("issuance", "rejected", "unknown", "invalid");
            throw failure;
        }
    }

    @Override public Package verify(UUID attemptId, UUID packageId, Limits limits) {
        return execute(() -> {
            require(packageId != null && limits != null, INVALID);
            var scope = authorize(attemptId);
            var stored = requirePackage(attemptId, packageId);
            requireUsable(scope, stored, now());
            return authenticated(scope, stored, limits);
        });
    }

    @Override public DraftReplayScope authorizeDraftReplay(UUID attemptId, UUID packageId, Limits limits,
                                                           DraftReplayProof previous) {
        require(TransactionSynchronizationManager.isActualTransactionActive(), UNAVAILABLE);
        return execute(() -> {
            var scope = authorize(attemptId);
            var writable = access.requireAccess(attemptId, AttemptAccessService.Operation.ANSWER);
            var stored = requirePackage(attemptId, packageId);
            requireUsable(scope, stored, now());

            // Issuance never replaces the artifact. Under the package lock, identical metadata
            // and a usable lifetime allow the request to reuse its own authentication of the bytes.
            if (previous != null && previous.binding().equals(stored)) return new DraftReplayScope(previous, writable);
            var policy = snapshots.readCurrent(writable.contentOwnerId(), writable.policySnapshotId()).resolution().policy();
            require(policy.content().quizRevisionId().equals(writable.quizRevisionId()), STALE_STATE);
            authenticatePayload(stored, limits);
            boolean draftsAllowed = policy.submission().draftsEnabled()
                    && policy.answerChange().mode() == AnswerChangeMode.LOCK_ON_ACCEPTANCE;
            return new DraftReplayScope(new DraftReplayProof(stored, draftsAllowed), writable);
        });
    }

    @Override public FinalReplayScope authorizeFinalReplay(UUID attemptId, UUID packageId, Limits limits, Stored previous) {
        require(TransactionSynchronizationManager.isActualTransactionActive(), UNAVAILABLE);
        return execute(() -> {
            var scope = authorize(attemptId);
            var writable = access.requireAccess(attemptId, AttemptAccessService.Operation.ANSWER);
            var stored = requirePackage(attemptId, packageId);
            requireCurrentPackage(scope, stored, now());
            require(writable.lifecycle().state().execution() != Execution.CREATED, INELIGIBLE);
            // The stored artifact is immutable. Every command still locks its binding and checks current access.
            if (!stored.equals(previous)) {
                var policy = snapshots.readCurrent(writable.contentOwnerId(), writable.policySnapshotId()).resolution().policy();
                require(policy.content().quizRevisionId().equals(writable.quizRevisionId()), STALE_STATE);
                authenticatePayload(stored, limits);
            }
            return new FinalReplayScope(stored, writable);
        });
    }

    @Override public void revoke(UUID attemptId, UUID packageId) {
        execute(() -> {
            require(packageId != null, INVALID);
            var scope = authorize(attemptId);
            var stored = requirePackage(attemptId, packageId);
            requireScope(scope, stored);
            if (!stored.revoked()) store.revoke(stored, now());
            return null;
        });
    }

    private Package issueFresh(Scope scope, Command command, Limits limits, IssuanceObservation observation) {
        var saved = facts.read(command.attemptId(), AttemptReadFactsService.Purpose.ACTIVE_DELIVERY);
        require(saved.access().equals(scope.access()), STALE_STATE);
        require(saved.timing() == null, INELIGIBLE);
        require(saved.form().items().size() <= limits.maxItems(), LIMIT);
        var visible = ParticipantViewItems.visible(saved,
                ParticipantFormProjector.project(saved.form(), saved.revision(), saved.order(), saved.contracts()));
        var presentation = languages.apply(saved, visible, null).form();
        var snapshot = snapshots.readCurrent(saved.access().contentOwnerId(), saved.access().policySnapshotId());
        var sealer = packageOperation("crypto", crypto::active);
        var manifest = OfflinePackageContract.prepare(UUID.randomUUID(), now(), sealer.protection(), limits,
                new Eligibility(scope.access(), scope.subjectId(), scope.subjectId(),
                        OfflinePackageContract.Practice.PERSONAL_FREE_PRACTICE, true, false,
                        Optional.empty(), Optional.empty()),
                snapshot, saved.form(), saved.revision(), presentation);
        observation.eligible();
        var encrypted = packageOperation("crypto", () -> {
            var bytes = sealer.seal(manifest, command.commandId(), limits);
            limits.requirePackageBytes(bytes.length);
            // A provisioned active key must also resolve through its recorded verification version.
            require(crypto.authenticate(manifest.header(), command.commandId(), bytes) == manifest.form().items().size(), DENIED);
            return bytes;
        });
        var stored = new Stored(manifest.header(), command.commandId(), false);
        packageOperation("storage", () -> {
            store.insert(stored, encrypted);
            return null;
        });
        observation.afterCompletion("issued", encrypted.length);
        return new Package(stored.header(), encrypted);
    }

    private Scope authorize(UUID attemptId) {
        require(attemptId != null, INVALID);
        var subject = subjects.resolveCurrent(attemptId);
        // Use the same order as submission. Foreign attempts never reach the lifecycle root.
        require(responses.lockOwnBinding(subject.userId(), attemptId), DENIED);
        var locked = lifecycle.lock(attemptId);
        var granted = access.requireAccess(attemptId, AttemptAccessService.Operation.VIEW);
        require(locked.equals(granted.lifecycle()), STALE_STATE);
        require(store.ownsPracticeStart(attemptId, subject.userId(), granted.quizRevisionId()), INELIGIBLE);
        retention.requireParticipantAccess(attemptId, subject.userId());
        return new Scope(subject.userId(), granted);
    }

    private Stored requirePackage(UUID attemptId, UUID packageId) {
        return store.lockPackage(attemptId).filter(row -> row.header().packageId().equals(packageId))
                .orElseThrow(() -> new OfflineContractException(DENIED));
    }

    private Package authenticated(Scope scope, Stored stored, Limits limits) {
        var granted = scope.access();
        var policy = snapshots.readCurrent(granted.contentOwnerId(), granted.policySnapshotId()).resolution().policy();
        require(policy.content().quizRevisionId().equals(granted.quizRevisionId()), STALE_STATE);
        // Issuance authenticated a complete fixed form. Under the lifecycle lock, any accepted
        // response makes that same full form undisclosable when accepted items cannot be revisited.
        if (!policy.navigation().acceptedRevisit())
            require(!responses.hasAcceptedResponse(granted.attemptId()), INELIGIBLE);

        return new Package(stored.header(), authenticatePayload(stored, limits));
    }

    private byte[] authenticatePayload(Stored stored, Limits limits) {
        var bytes = store.readPayload(stored.header().attemptId(), limits.maxPackageBytes())
                .orElseThrow(() -> new OfflineContractException(DENIED));
        authenticate(stored, limits, bytes);
        return bytes;
    }

    private void authenticate(Stored stored, Limits limits, byte[] bytes) {
        limits.requirePackageBytes(bytes.length);
        int itemCount;
        try {
            itemCount = crypto.authenticate(stored.header(), stored.commandId(), bytes);
            record("verification", "verified", "v1", "none");
        } catch (RuntimeException failure) {
            var reason = failure instanceof OfflineContractException known ? known.reason() : UNAVAILABLE;
            record("verification", reason == DENIED ? "corrupt" : "failed",
                    reason == UNSUPPORTED_VERSION ? "unknown" : "v1", reason.name().toLowerCase(Locale.ROOT));
            throw failure;
        }
        require(itemCount > 0, DENIED);
        require(itemCount <= limits.maxItems(), LIMIT);
    }

    private <T> T packageOperation(String stage, Supplier<T> work) {
        try { return work.get(); }
        catch (RuntimeException failure) {
            if (!(failure instanceof OfflineContractException known) || known.reason() == UNAVAILABLE)
                record(stage, "failed", "v1", "unavailable");
            throw failure;
        }
    }

    private static void requireScope(Scope scope, Stored stored) {
        var header = stored.header();
        require(scope.subjectId().equals(header.subjectId())
                && scope.access().attemptId().equals(header.attemptId()), DENIED);
        require(scope.access().formId().equals(header.formId()), STALE_STATE);
    }

    private static void requireUsable(Scope scope, Stored stored, Instant now) {
        requireCurrentPackage(scope, stored, now);
        require(scope.access().lifecycle().state().execution() == Execution.IN_PROGRESS, INELIGIBLE);
    }

    private static void requireCurrentPackage(Scope scope, Stored stored, Instant now) {
        requireScope(scope, stored);
        require(!stored.revoked(), DENIED);
        require(now.isBefore(stored.header().expiresAt()), EXPIRED);
        require(!now.isBefore(stored.header().issuedAt()), UNAVAILABLE);
    }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }

    private <T> T execute(Supplier<T> operation) {
        AttemptTransactions.requireCompatible(transaction.getTransactionManager(), true);
        try {
            return transaction.execute(status -> {
                try { return operation.get(); }
                catch (RuntimeException failure) { throw bounded(failure); }
            });
        } catch (RuntimeException failure) {
            throw bounded(failure);
        }
    }

    private static RuntimeException bounded(RuntimeException failure) {
        if (failure instanceof OfflineContractException rejected) return new OfflineContractException(rejected.reason());
        if (failure instanceof AttemptTransactionException composition) return new AttemptTransactionException(composition.reason());
        if (failure instanceof SubjectResolutionException identity) {
            return new OfflineContractException(identity.reason() == SubjectResolutionException.Reason.UNAVAILABLE
                    ? UNAVAILABLE : DENIED);
        }
        if (failure instanceof AttemptAccessException authorization) {
            return new OfflineContractException(switch (authorization.reason()) {
                case UNAUTHENTICATED, DENIED -> DENIED;
                default -> UNAVAILABLE;
            });
        }
        if (failure instanceof AttemptDeliveryException delivery) {
            return new OfflineContractException(switch (delivery.reason()) {
                case UNAUTHENTICATED, NOT_FOUND -> DENIED;
                case INACTIVE, UNSUPPORTED -> INELIGIBLE;
                default -> UNAVAILABLE;
            });
        }
        if (failure instanceof FormMaterializationException projection
                && projection.reason() == FormMaterializationException.Reason.UNSUPPORTED_MEDIA)
            return new OfflineContractException(INELIGIBLE);
        return new OfflineContractException(UNAVAILABLE);
    }

    private final class IssuanceObservation {
        private boolean eligible;
        private boolean afterCompletion;

        void eligible() {
            eligible = true;
            record("eligibility", "eligible", "v1", "none");
        }

        void afterCompletion(String outcome, int bytes) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    if (status == STATUS_COMMITTED) {
                        record("issuance", outcome, "v1", "none");
                        if (bytes > 0) {
                            try { metrics.summary("quizmaker.attempt.offline.package.bytes", "version", "v1").record(bytes); }
                            catch (RuntimeException ignored) { /* Telemetry cannot affect issuance. */ }
                        }
                    } else {
                        record("issuance", "failed", "v1", "unavailable");
                    }
                }
            });
            afterCompletion = true;
        }
    }

    private void record(String operation, String outcome, String version, String reason) {
        try {
            metrics.counter("quizmaker.attempt.offline." + operation, "version", version,
                    "outcome", outcome, "reason", reason).increment();
        } catch (RuntimeException ignored) { /* Telemetry cannot affect issuance. */ }
    }

    private record Scope(UUID subjectId, AttemptAccessService.Access access) { }
}
