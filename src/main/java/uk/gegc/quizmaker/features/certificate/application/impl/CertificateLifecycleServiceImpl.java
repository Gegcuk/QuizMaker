package uk.gegc.quizmaker.features.certificate.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;
import uk.gegc.quizmaker.features.attempt.application.AttemptAllowanceService;
import uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService;
import uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.IssuanceEligibility;
import uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.Proof;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContract.Classification;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.retake.RetakeEligibility;
import uk.gegc.quizmaker.features.certificate.application.CertificateCorrectionAuthority;
import uk.gegc.quizmaker.features.certificate.application.CertificateLifecycleService;
import uk.gegc.quizmaker.features.certificate.domain.repository.CertificateIssuanceRepository;
import uk.gegc.quizmaker.features.certificate.domain.repository.CertificateLifecycleRepository;
import uk.gegc.quizmaker.features.certificate.domain.repository.CertificateLifecycleRepository.Certificate;
import uk.gegc.quizmaker.features.certificate.domain.repository.CertificateLifecycleRepository.RecordedClarification;
import uk.gegc.quizmaker.features.certificate.domain.repository.CertificateLifecycleRepository.RecordedTransition;
import uk.gegc.quizmaker.features.certificate.domain.repository.CertificateLifecycleRepository.UnchangedReceipt;
import uk.gegc.quizmaker.features.result.domain.model.ResultSelection;
import uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Location;
import uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Version;
import uk.gegc.quizmaker.features.result.domain.repository.ResultSelectionRepository;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;
import uk.gegc.quizmaker.shared.transaction.TransactionCallbacks;

import static uk.gegc.quizmaker.features.certificate.application.CertificateLifecycleService.Rejection.*;

@Service
public class CertificateLifecycleServiceImpl implements CertificateLifecycleService {
    private final List<CertificateCorrectionAuthority> authorities;
    private final CertificateLifecycleRepository lifecycle;
    private final CertificateIssuanceRepository issuance;
    private final AssignmentPublicationRepository assignments;
    private final FormalExamOpportunityService opportunities;
    private final AttemptAllowanceService allowance;
    private final ResultSelectionRepository results;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final MeterRegistry metrics;

    public CertificateLifecycleServiceImpl(List<CertificateCorrectionAuthority> authorities,
            CertificateLifecycleRepository lifecycle, CertificateIssuanceRepository issuance,
            AssignmentPublicationRepository assignments, FormalExamOpportunityService opportunities,
            AttemptAllowanceService allowance, ResultSelectionRepository results,
            PlatformTransactionManager manager, Clock clock, MeterRegistry metrics) {
        this.authorities = List.copyOf(authorities);
        this.lifecycle = lifecycle;
        this.issuance = issuance;
        this.assignments = assignments;
        this.opportunities = opportunities;
        this.allowance = allowance;
        this.results = results;
        this.transactions = AttemptTransactions.readCommitted(manager);
        this.clock = clock;
        this.metrics = metrics;
    }

    @Override public Transition apply(Correction command) {
        return execute("correction", () -> {
            require(command != null && command.resultEventId() != null, INVALID_INPUT);
            validate(command.version(), command.certificateId(), command.binding());
            var authorization = authority().authorize(command).orElseThrow(() -> new Rejected(DENIED));
            var requested = certificate(command.certificateId(), command.binding());
            return apply(command, requested, authorization.reason());
        });
    }

    private Completion<Transition> apply(Correction command, Certificate requested, ReasonCode reason) {
        var binding = requested.binding();
        var entrant = guard(binding);
        // The initial issuer and attempt commands take the same entrant guard before
        // reaching result selection. Corrections to a result take its selection lock.
        var version = result(command.resultEventId());
        var replay = lifecycle.transition(command.resultEventId());
        if (replay.isPresent()) {
            var saved = replay.get();
            require(saved.requestedCertificateId().equals(requested.id()) && saved.resultId().equals(version.resultId())
                    && saved.resultVersion() == version.number(), CONFLICT);
            return new Completion<>(saved.transition(), "replayed");
        }
        var unchanged = lifecycle.unchanged(command.resultEventId());
        if (unchanged.isPresent()) {
            var saved = unchanged.get();
            require(saved.requestedCertificateId().equals(requested.id()), CONFLICT);
            return new Completion<>(unchangedResult(saved.certificateId()), "replayed");
        }
        var location = location(version.resultId());
        if (!inScope(location, requested.resultId())) return stale(requested);
        var publication = assignments.retainedFormalPublication(binding.assignmentId(), binding.publicationId())
                .orElseThrow(() -> new Rejected(NOT_READY));
        var scope = results.scope(location.scopeId(), true).orElseThrow(() -> new Rejected(NOT_READY));
        // Selection is scoped to the immutable assignment publication. The entrant
        // guard above is scoped to the assignment across its publications.
        require(location.scope().equals(scope) && scope.subjectId().equals(binding.participantId())
                && scope.contextKind() == ResultSelection.ContextKind.ASSIGNMENT
                && scope.contextId().equals(binding.publicationId()) && scope.contextVersion() == publication.version()
                && scope.revisionId().equals(publication.quizRevisionId())
                && publication.scope().equals(binding.scope()), DENIED);
        require(results.matchesCurrentVersions(location.scopeId()), NOT_READY);
        var evidence = results.correctionEffect(version.eventId());
        if (evidence.isEmpty()) {
            var authoritative = results.latestVersion(version.resultId()).orElseThrow(() -> new Rejected(NOT_READY));
            if (!authoritative.equals(version)) return stale(requested);
            throw new Rejected(NOT_READY);
        }
        var effect = evidence.get();
        require(effect.scopeId().equals(location.scopeId()), DENIED);

        var latest = lifecycle.latest(binding).orElseThrow(() -> new Rejected(NOT_READY));
        require(latest.binding().equals(binding) && inScope(location, latest.resultId()), CONFLICT);
        var revokedBy = latest.revocationEventId();
        require(latest.current() || revokedBy != null, NOT_READY);

        var activity = lifecycle.resultActivity(version.resultId(), binding).orElseThrow(() -> new Rejected(DENIED));
        if (version.disposition() == ResultSelection.Disposition.RELEASED) require(activity == Classification.GRADED, NOT_READY);
        if (!effect.changedSelection()) return recordUnchanged(command, latest);
        // A later version on the same attempt may leave the selected result intact.
        // In that case, the last correction that changed selection still owns the transition.
        if (results.latestSelectionChange(location.scopeId()).filter(version.eventId()::equals).isEmpty()) {
            return stale(requested);
        }
        var evaluation = opportunities.evaluateReplacement(publication, entrant);
        if (!Objects.equals(effect.after(), evaluation.selected())) return stale(requested);
        var proof = replacement(evaluation.eligibility(), location, binding, activity);
        if ((revokedBy != null && proof == null) || (latest.current() && stillCurrent(latest, proof))) {
            return recordUnchanged(command, latest);
        }
        var now = CommandReceipt.time(clock.instant());
        if (latest.current()) require(lifecycle.close(latest.id()), CONFLICT);
        UUID replacementId = null;
        if (proof != null) {
            require(lifecycle.retireLatest(latest.id()), CONFLICT);
            replacementId = UUID.randomUUID();
            issuance.insertReplacement(replacementId, proof, now, latest.id(), latest.expiresAt());
        }
        var outcome = replacementId == null ? Outcome.REVOKED : revokedBy == null ? Outcome.SUPERSEDED : Outcome.REISSUED;
        var transition = new Transition(outcome, latest.id(), replacementId, now);
        var verifiedReason = replacementId == null && applies(reason, version) ? reason : null;
        lifecycle.record(command.resultEventId(), new RecordedTransition(requested.id(), version.resultId(),
                version.number(), transition, verifiedReason, revokedBy));
        return new Completion<>(transition, transition.outcome().name().toLowerCase(Locale.ROOT));
    }

    private Completion<Transition> recordUnchanged(Correction command, Certificate latest) {
        lifecycle.recordUnchanged(command.resultEventId(), new UnchangedReceipt(command.certificateId(), latest.id()));
        return new Completion<>(unchangedResult(latest.id()), "unchanged");
    }

    private static Transition unchangedResult(UUID certificateId) {
        return new Transition(Outcome.UNCHANGED, certificateId, null, null);
    }

    private static Completion<Transition> stale(Certificate requested) {
        return new Completion<>(new Transition(Outcome.STALE, requested.id(), null, null), "stale");
    }

    @Override public Clarified clarify(Clarification command) {
        return execute("clarification", () -> {
            require(command != null && command.revocationEventId() != null && command.evidenceId() != null, INVALID_INPUT);
            validate(command.version(), command.certificateId(), command.binding());
            var reason = authority().authorize(command).orElseThrow(() -> new Rejected(DENIED));
            var certificate = certificate(command.certificateId(), command.binding());
            guard(certificate.binding());
            var revoked = lifecycle.transition(command.revocationEventId()).orElseThrow(() -> new Rejected(DENIED));
            require(revoked.transition().certificateId().equals(certificate.id())
                    && revoked.transition().outcome() == Outcome.REVOKED && revoked.reason() == null, DENIED);
            var version = result(command.revocationEventId());
            require(applies(reason, version), DENIED);
            var saved = lifecycle.clarification(command.revocationEventId());
            if (saved.isPresent()) {
                var previous = saved.get();
                require(previous.evidenceId().equals(command.evidenceId())
                        && previous.clarification().reason() == reason, CONFLICT);
                return new Completion<>(previous.clarification(), "replayed");
            }
            var clarified = new Clarified(reason, CommandReceipt.time(clock.instant()));
            lifecycle.record(new RecordedClarification(command.evidenceId(), command.revocationEventId(), clarified));
            return new Completion<>(clarified, "recorded");
        });
    }

    private static boolean applies(ReasonCode reason, Version version) {
        if (reason == null) return false;
        return switch (reason) {
            case NO_LONGER_ELIGIBLE_AFTER_RECALCULATION -> version.disposition() == ResultSelection.Disposition.RELEASED;
            case RESULT_TECHNICALLY_INVALIDATED -> version.disposition() == ResultSelection.Disposition.TECHNICALLY_INVALID;
            case RESULT_INVALIDATED -> version.disposition() == ResultSelection.Disposition.INVALID;
        };
    }

    private Proof replacement(IssuanceEligibility eligibility, Location corrected, Binding binding,
                              Classification correctedActivity) {
        if (eligibility == IssuanceEligibility.Waiting.INELIGIBLE) return null;
        if (!(eligibility instanceof IssuanceEligibility.Eligible eligible)) throw new Rejected(NOT_READY);
        var proof = eligible.proof();
        require(proof.assignmentId().equals(binding.assignmentId())
                && proof.publicationId().equals(binding.publicationId())
                && proof.participantId().equals(binding.participantId()), CONFLICT);
        require(inScope(corrected, proof.resultId()), NOT_READY);
        var selected = results.latestVersion(proof.resultId()).orElseThrow(() -> new Rejected(NOT_READY));
        require(selected.number() == proof.resultVersion() && selected.disposition() == ResultSelection.Disposition.RELEASED,
                NOT_READY);
        var activity = proof.resultId().equals(corrected.resultId()) ? correctedActivity
                : lifecycle.resultActivity(proof.resultId(), binding).orElseThrow(() -> new Rejected(NOT_READY));
        require(activity == Classification.GRADED, NOT_READY);
        return proof;
    }

    private Location location(UUID resultId) {
        return results.location(resultId).orElseThrow(() -> new Rejected(NOT_READY));
    }

    private boolean inScope(Location anchor, UUID resultId) {
        if (anchor.resultId().equals(resultId)) return true;
        var other = location(resultId);
        return anchor.scopeId().equals(other.scopeId()) && anchor.scope().equals(other.scope());
    }

    private static boolean stillCurrent(Certificate certificate, Proof proof) {
        return proof != null && certificate.resultId().equals(proof.resultId())
                && certificate.resultVersion() == proof.resultVersion();
    }

    private Version result(UUID event) {
        return results.event(event).filter(version -> version.number() > 1)
                .orElseThrow(() -> new Rejected(NOT_READY));
    }

    private Certificate certificate(UUID id, Binding binding) {
        return lifecycle.find(id).filter(certificate -> certificate.binding().equals(binding))
                .orElseThrow(() -> new Rejected(DENIED));
    }

    private RetakeEligibility.Scope guard(Binding binding) {
        var scope = new RetakeEligibility.Scope(binding.participantId(), RetakeEligibility.ContextKind.ASSIGNMENT,
                binding.assignmentId(), RetakeEligibility.VERSION);
        allowance.lockAssignment(scope);
        return scope;
    }

    private CertificateCorrectionAuthority authority() {
        require(authorities.size() == 1, DENIED);
        return authorities.get(0);
    }

    private static void validate(int version, UUID id, Binding binding) {
        require(version == 1, UNSUPPORTED_VERSION);
        require(id != null && binding != null && binding.assignmentId() != null && binding.publicationId() != null
                && binding.participantId() != null && binding.scope() != null, INVALID_INPUT);
    }

    private record Completion<T>(T result, String outcome) { }

    private <T> T execute(String operation, Supplier<Completion<T>> work) {
        try {
            AttemptTransactions.requireCompatible(transactions.getTransactionManager(), true);
            return transactions.execute(status -> {
                try {
                    var result = work.get();
                    TransactionCallbacks.afterCommit(() -> observe(operation, result.outcome()));
                    return result.result();
                } catch (RuntimeException failure) {
                    throw bounded(failure);
                }
            });
        } catch (RuntimeException failure) {
            var safe = bounded(failure);
            observe(operation, safe.reason().name().toLowerCase(Locale.ROOT));
            throw safe;
        }
    }

    private static Rejected bounded(RuntimeException failure) {
        if (failure instanceof Rejected rejected) return rejected;
        if (failure instanceof DuplicateKeyException || failure instanceof AttemptTransactionException) {
            return new Rejected(CONFLICT);
        }
        return DatabaseConflictException.from(failure)
                .map(conflict -> new Rejected(conflict.kind() == DatabaseConflictException.Kind.DEADLOCK
                        ? RETRYABLE : IN_PROGRESS))
                .orElseGet(() -> new Rejected(UNAVAILABLE));
    }

    private void observe(String operation, String outcome) {
        try {
            metrics.counter("quizmaker.certificate.lifecycle", "operation", operation, "outcome", outcome).increment();
        } catch (RuntimeException ignored) { /* Telemetry cannot change the transaction result. */ }
    }

    private static void require(boolean valid, Rejection failure) {
        if (!valid) throw new Rejected(failure);
    }
}
