package uk.gegc.quizmaker.features.attempt.start;

import java.sql.SQLException;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.core.context.SecurityContextHolder;
import uk.gegc.quizmaker.features.certificate.application.CertificateLifecycleService;
import uk.gegc.quizmaker.features.certificate.application.impl.CertificateLifecycleServiceImpl;
import uk.gegc.quizmaker.features.certificate.domain.repository.CertificateLifecycleRepository;
import uk.gegc.quizmaker.features.result.domain.model.ResultSelection;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Scope;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration;

import static org.assertj.core.api.Assertions.*;

/** Corrections start from committed certificates issued through the real exam writers. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CertificateLifecycleMySqlIntegrationTest extends AttemptStartFixture {
    private final Prepared<CertificateLifecycleRepository.Certificate> single = new Prepared<>();
    private final Prepared<IssuedRetakes> ordinary = new Prepared<>();
    private final Prepared<IssuedRetakes> risk = new Prepared<>();

    // Every invocation starts with a clean catalog. No test order or prior successful test is required.
    private final class Prepared<T> {
        private IssuedExamRows rows;
        private T issued;
        private String author;
        private UUID owner;
        private UUID quiz;

        T use(IssuedExamRows.Variant variant, Supplier<T> create) {
            return phases.prepare(() -> {
                if (rows == null) {
                    createOwnerAndQuiz();
                    issued = create.get();
                    author = username;
                    owner = ownerId;
                    quiz = quizId;
                    rows = new IssuedExamRows(sql, variant);
                } else {
                    rows.restore(sql, tx);
                    username = author;
                    ownerId = owner;
                    quizId = quiz;
                    clock.at(formalClose());
                    if (variant == IssuedExamRows.Variant.SINGLE) SecurityContextHolder.clearContext();
                    else authenticate(username);
                }
                return issued;
            });
        }
    }

    @AfterEach void clearAuditEvidence() {
        if (count("execution_audit_fact") > 0) {
            truncateFixtureTables("execution_audit_delivery", "execution_audit_fact");
        }
    }

    @ParameterizedTest
    @EnumSource(IssuedExamRows.Variant.class)
    void restoringIssuedExamDiscardsCorrectionsAndTheirAuthority(IssuedExamRows.Variant variant) {
        var initial = certificateFor(variant);
        boolean single = variant == IssuedExamRows.Variant.SINGLE;
        var correction = projectCertificateCorrection(initial, 2, single ? 6500 : 8500);
        assertThat(certificateLifecycle.apply(correction).outcome()).isEqualTo(single
                ? CertificateLifecycleService.Outcome.REVOKED : CertificateLifecycleService.Outcome.SUPERSEDED);
        var current = certificateHistory.current(initial.binding());
        if (single) assertThat(current).isEmpty();
        else assertThat(current).get().extracting(certificate -> certificate.id()).isNotEqualTo(initial.id());

        // Exercise restoration even if this invocation is the only one selected.
        clearAuditEvidence();
        cleanup();
        setup();
        assertThat(certificateFor(variant)).isEqualTo(initial);
        assertThat(count("attempt_accepted_response")).isEqualTo(single ? 20 : 40);
        assertThat(count("attempt_result_release")).isEqualTo(single ? 1 : 2);
        assertThat(count("result_selection_risk")).isEqualTo(variant == IssuedExamRows.Variant.RISK ? 1 : 0);
        assertThat(count("formal_certificate_transitions")).isZero();
        assertThat(certificateHistory.transition(correction.resultEventId())).isEmpty();
        assertLifecycleRejection(() -> certificateLifecycle.apply(correction), CertificateLifecycleService.Rejection.DENIED);
    }

    private CertificateLifecycleRepository.Certificate certificateFor(IssuedExamRows.Variant variant) {
        return variant == IssuedExamRows.Variant.SINGLE ? issuedLifecycleCertificate()
                : issuedRetakes(variant == IssuedExamRows.Variant.RISK).certificate();
    }

    @Test void rollingBackAnExamRestoreLeavesNoPartialFixtureAndAllowsRetry() {
        var initial = issuedLifecycleCertificate();
        clearAuditEvidence();
        cleanup();
        setup();
        tx.executeWithoutResult(status -> {
            single.rows.restore(sql, tx);
            assertThat(count("formal_exam_certificates")).isOne();
            status.setRollbackOnly();
        });
        assertThat(count("users")).isZero();
        assertThat(count("attempt_accepted_response")).isZero();
        assertThat(count("formal_exam_certificates")).isZero();
        assertThat(issuedLifecycleCertificate()).isEqualTo(initial);
    }

    @ParameterizedTest
    @CsvSource({"6500,REVOKED", "7500,SUPERSEDED"})
    void certificateLifecycleUsesCurrentReleasedCorrectionAndPreservesIssuance(
            int score, CertificateLifecycleService.Outcome expected) {
        var initial = issuedLifecycleCertificate();
        var newer = projectCertificateCorrection(initial, 3, score);
        var older = projectCertificateCorrection(initial, 2, 8000);
        var binding = initial.binding();
        var foreignScope = new CertificateLifecycleService.Binding(binding.assignmentId(), binding.publicationId(),
                binding.participantId(), new Scope(ScopeKind.ORGANIZATION, UUID.randomUUID()));
        var foreign = new CertificateLifecycleService.Correction(1, initial.id(), foreignScope, newer.resultEventId());
        var forged = new CertificateLifecycleService.Correction(1, initial.id(), binding, UUID.randomUUID());
        authenticate(username);
        assertLifecycleRejection(() -> certificateLifecycle.apply(forged), CertificateLifecycleService.Rejection.DENIED);
        correctionAuthority.corrections.add(foreign);
        assertLifecycleRejection(() -> certificateLifecycle.apply(foreign), CertificateLifecycleService.Rejection.DENIED);
        assertThat(certificateLifecycle.apply(older).outcome()).isEqualTo(CertificateLifecycleService.Outcome.STALE);
        assertThat(certificateHistory.find(initial.id())).contains(initial);
        assertThat(count("formal_certificate_transitions")).isZero();

        var result = certificateLifecycle.apply(newer);
        assertThat(result.outcome()).isEqualTo(expected);
        var replay = applicationContext.getAutowireCapableBeanFactory()
                .createBean(CertificateLifecycleServiceImpl.class);
        assertThat(replay.apply(newer)).isEqualTo(result);
        assertThat(replay.apply(older).outcome()).isEqualTo(CertificateLifecycleService.Outcome.STALE);
        assertThat(count("formal_certificate_transitions")).isOne();
        assertThat(certificateHistory.find(initial.id()).orElseThrow().resultVersion()).isEqualTo(1);
        assertThat(certificateHistory.find(initial.id()).orElseThrow().current()).isFalse();
        if (result.replacementId() == null) {
            assertThat(certificateHistory.current(binding)).isEmpty();
            assertThat(count("formal_exam_certificates")).isOne();
        } else {
            var replacement = certificateHistory.current(binding).orElseThrow();
            assertThat(replacement.id()).isEqualTo(result.replacementId());
            assertThat(replacement.resultId()).isEqualTo(initial.resultId());
            assertThat(replacement.resultVersion()).isEqualTo(3);
            assertThat(certificateHistory.find(initial.id()).orElseThrow().replacementId()).isEqualTo(replacement.id());
            assertThat(count("formal_exam_certificates")).isEqualTo(2);
            var conflicting = new CertificateLifecycleService.Correction(1, replacement.id(), binding, newer.resultEventId());
            correctionAuthority.corrections.add(conflicting);
            assertLifecycleRejection(() -> replay.apply(conflicting), CertificateLifecycleService.Rejection.CONFLICT);
        }
    }

    @ParameterizedTest
    @CsvSource(value = {
            "6500|UPDATE formal_exam_certificates SET current_slot",
            "6500|INSERT INTO formal_certificate_transitions",
            "7500|UPDATE formal_exam_certificates SET current_slot",
            "7500|INSERT INTO formal_exam_certificates",
            "7500|INSERT INTO formal_certificate_transitions"
    }, delimiter = '|')
    void certificateLifecycleRollsBackReachedWrites(int score, String checkpoint) {
        var initial = issuedLifecycleCertificate();
        var command = projectCertificateCorrection(initial, 2, score);
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains(checkpoint) && reached.compareAndSet(false, true)) {
                throw new SQLException("Synthetic failure after certificate lifecycle write");
            }
        };
        try {
            assertLifecycleRejection(() -> certificateLifecycle.apply(command), CertificateLifecycleService.Rejection.UNAVAILABLE);
        } finally {
            observer().reset();
        }
        assertThat(reached).isTrue();
        assertThat(certificateHistory.current(initial.binding())).contains(initial);
        assertThat(count("formal_exam_certificates")).isOne();
        assertThat(count("formal_certificate_transitions")).isZero();
        tx.executeWithoutResult(status -> {
            assertThat(certificateLifecycle.apply(command).outcome()).isNotEqualTo(CertificateLifecycleService.Outcome.STALE);
            status.setRollbackOnly();
        });
        assertThat(certificateHistory.current(initial.binding())).contains(initial);
        assertThat(count("formal_certificate_transitions")).isZero();
        assertThat(certificateLifecycle.apply(command).outcome()).isNotEqualTo(CertificateLifecycleService.Outcome.STALE);
        assertThat(count("formal_certificate_transitions")).isOne();
    }

    @Test void concurrentCertificateCorrectionsReturnTheSameCommittedTransition() throws Exception {
        var initial = issuedLifecycleCertificate();
        var command = projectCertificateCorrection(initial, 2, 7500);
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO formal_certificate_transitions")) {
                reached.countDown();
                awaitAssignmentGate(release);
            }
        };
        try {
            var first = pool.submit(() -> certificateLifecycle.apply(command));
            assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
            var second = pool.submit(() -> certificateLifecycle.apply(command));
            awaitAssignmentLock("attempt_formal_assignment_allowance_guard", second);
            assertThat(certificateHistory.current(initial.binding())).contains(initial);
            release.countDown();
            var committed = first.get(20, TimeUnit.SECONDS);
            assertThat(committed.outcome()).isEqualTo(CertificateLifecycleService.Outcome.SUPERSEDED);
            assertThat(second.get(20, TimeUnit.SECONDS)).isEqualTo(committed);
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(count("formal_certificate_transitions")).isOne();
        assertThat(count("formal_exam_certificates")).isEqualTo(2);
    }

    @Test void technicalInvalidationRecoversTheCommittedRevocationAfterLosingTheAcknowledgement() {
        var initial = issuedLifecycleCertificate();
        var fact = examSelection.projectVersion(new ResultSelection.Version(UUID.randomUUID(), initial.resultId(),
                2, ResultSelection.Disposition.TECHNICALLY_INVALID, null));
        var command = new CertificateLifecycleService.Correction(1, initial.id(), initial.binding(), fact.eventId());
        correctionAuthority.corrections.add(command);
        var written = new AtomicBoolean();
        var lost = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO formal_certificate_transitions")) written.set(true);
        };
        observer().afterCommit = connection -> {
            if (written.get() && lost.compareAndSet(false, true)) {
                throw new SQLException("Synthetic lost certificate commit acknowledgement", "08006");
            }
        };
        try {
            assertLifecycleRejection(() -> certificateLifecycle.apply(command), CertificateLifecycleService.Rejection.UNAVAILABLE);
        } finally {
            observer().reset();
        }
        assertThat(lost).isTrue();
        var committed = certificateHistory.transition(fact.eventId()).orElseThrow().transition();
        assertThat(committed.outcome()).isEqualTo(CertificateLifecycleService.Outcome.REVOKED);
        var restarted = applicationContext.getAutowireCapableBeanFactory().createBean(CertificateLifecycleServiceImpl.class);
        assertThat(restarted.apply(command)).isEqualTo(committed);
        assertThat(certificateHistory.current(initial.binding())).isEmpty();
        assertThat(count("formal_certificate_transitions")).isOne();
        assertThat(count("formal_exam_certificates")).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void latestPassingCorrectionIssuesOneCertificateRegardlessOfRevocationDeliveryOrder(boolean revokeFirst) {
        var original = issuedLifecycleCertificate();
        var failure = projectCertificateCorrection(original, 2, 6500);
        CertificateLifecycleService.Transition revocation = null;
        if (revokeFirst) {
            revocation = certificateLifecycle.apply(failure);
            assertThat(revocation.outcome()).isEqualTo(CertificateLifecycleService.Outcome.REVOKED);
            assertThat(certificateHistory.current(original.binding())).isEmpty();
        }
        var passing = projectCertificateCorrection(original, 3, 7500);
        if (revokeFirst) {
            tx.executeWithoutResult(status -> {
                assertThat(certificateLifecycle.apply(passing).outcome()).isEqualTo(CertificateLifecycleService.Outcome.REISSUED);
                status.setRollbackOnly();
            });
            assertThat(certificateHistory.current(original.binding())).isEmpty();
            assertThat(certificateHistory.transition(passing.resultEventId())).isEmpty();
        }
        var issued = certificateLifecycle.apply(passing);
        assertThat(issued.outcome()).isEqualTo(revokeFirst
                ? CertificateLifecycleService.Outcome.REISSUED : CertificateLifecycleService.Outcome.SUPERSEDED);
        assertThat(certificateLifecycle.apply(passing)).isEqualTo(issued);
        var historical = certificateHistory.find(original.id()).orElseThrow();
        var current = certificateHistory.current(original.binding()).orElseThrow();
        assertThat(current.id()).isEqualTo(issued.replacementId());
        assertThat(current.resultVersion()).isEqualTo(3);
        assertThat(current.expiresAt()).isEqualTo(original.expiresAt());
        assertThat(certificateHistory.latest(original.binding())).contains(current);
        if (revokeFirst) {
            assertThat(certificateLifecycle.apply(failure)).isEqualTo(revocation);
            assertThat(historical.statusAt(clock.instant())).isEqualTo(CertificateLifecycleRepository.Status.REVOKED);
            assertThat(certificateHistory.transition(passing.resultEventId()).orElseThrow().restoredFromEventId())
                    .isEqualTo(failure.resultEventId());
        } else {
            assertThat(certificateLifecycle.apply(failure).outcome()).isEqualTo(CertificateLifecycleService.Outcome.STALE);
            assertThat(historical.statusAt(clock.instant())).isEqualTo(CertificateLifecycleRepository.Status.SUPERSEDED);
        }
        certificates.runBatch(20, null);
        assertThat(certificateHistory.current(original.binding())).contains(current);
        assertThat(count("formal_exam_certificates")).isEqualTo(2);
    }

    @ParameterizedTest
    @CsvSource({"6500,7500,2", "7500,6500,2", "6500,7500,3"})
    void certificateCorrectionRequiresProjectionToMatchLatestImmutableVersion(int authoritativeScore, int projectedScore,
                                                                                int latestVersion) {
        var original = issuedLifecycleCertificate();
        var v2 = projectCertificateCorrection(original, 2, latestVersion == 3 ? projectedScore : authoritativeScore);
        var latest = latestVersion == 3 ? projectCertificateCorrection(original, 3, authoritativeScore) : v2;
        assertThat(sql.update("""
                UPDATE result_selection_entry SET current_version=2,basis_points=? WHERE result_id=UUID_TO_BIN(?)
                """, projectedScore, original.resultId().toString())).isOne();
        assertLifecycleRejection(() -> certificateLifecycle.apply(latest), CertificateLifecycleService.Rejection.NOT_READY);
        if (latestVersion == 3) {
            assertLifecycleRejection(() -> certificateLifecycle.apply(v2), CertificateLifecycleService.Rejection.NOT_READY);
        }
        assertThat(certificateHistory.current(original.binding())).contains(original);
        assertThat(count("formal_certificate_transitions")).isZero();
        var repaired = examSelection.rebuild(selectionRepository.location(original.resultId()).orElseThrow());
        assertThat(repaired.selected().basisPoints()).isEqualTo(authoritativeScore);
        if (latestVersion == 3) {
            assertThat(certificateLifecycle.apply(v2).outcome()).isEqualTo(CertificateLifecycleService.Outcome.STALE);
        }
        var outcome = certificateLifecycle.apply(latest);
        if (authoritativeScore < 7000) {
            assertThat(outcome.outcome()).isEqualTo(CertificateLifecycleService.Outcome.REVOKED);
            assertThat(certificateHistory.current(original.binding())).isEmpty();
        } else {
            assertThat(outcome.outcome()).isEqualTo(CertificateLifecycleService.Outcome.SUPERSEDED);
            assertThat(certificateHistory.current(original.binding()).orElseThrow().resultVersion()).isEqualTo(latestVersion);
        }
        assertThat(certificateLifecycle.apply(latest)).isEqualTo(outcome);
        assertThat(count("formal_certificate_transitions")).isOne();
    }

    @Test void certificateCorrectionRejectsDriftInDispositionAtTheSameVersion() {
        var original = issuedLifecycleCertificate();
        var invalidation = certificateCorrection(original, 2, ResultSelection.Disposition.INVALID, null);
        assertThat(sql.update("""
                UPDATE result_selection_entry SET disposition='TECHNICALLY_INVALID' WHERE result_id=UUID_TO_BIN(?)
                """, original.resultId().toString())).isOne();
        assertLifecycleRejection(() -> certificateLifecycle.apply(invalidation), CertificateLifecycleService.Rejection.NOT_READY);
        assertThat(certificateHistory.current(original.binding())).contains(original);
        assertThat(count("formal_certificate_transitions")).isZero();
        examSelection.rebuild(selectionRepository.location(original.resultId()).orElseThrow());
        assertThat(certificateLifecycle.apply(invalidation).outcome()).isEqualTo(CertificateLifecycleService.Outcome.REVOKED);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void riskRetakeSettlementDriftBlocksCorrectionUntilRebuild(boolean corruptBeforeVersionWrite) {
        var original = issuedRetakes(true).certificate();
        var resultId = original.resultId();
        var eventId = UUID.randomUUID();
        var location = selectionRepository.location(resultId).orElseThrow();
        var version = new ResultSelection.Version(eventId, resultId, 2, ResultSelection.Disposition.RELEASED, 6500);
        var command = new CertificateLifecycleService.Correction(1, original.id(), original.binding(), eventId);
        correctionAuthority.corrections.add(command);
        if (!corruptBeforeVersionWrite) assertThat(examSelection.projectVersion(version)).isEqualTo(version);

        assertThat(sql.update("""
                UPDATE result_selection_risk r JOIN result_selection_entry e
                    ON e.attempt_id=r.attempt_id AND e.scope_id=r.scope_id
                SET r.settled=FALSE WHERE e.result_id=UUID_TO_BIN(?) AND r.settled=TRUE
                """, resultId.toString())).isOne();
        if (corruptBeforeVersionWrite) {
            assertThatThrownBy(() -> examSelection.projectVersion(version))
                    .isInstanceOfSatisfying(ResultSelection.Failure.class,
                            failure -> assertThat(failure.reason()).isEqualTo(ResultSelection.Reason.NOT_READY));
            assertThat(selectionRepository.event(eventId)).isEmpty();
            assertThat(selectionRepository.correctionEffect(eventId)).isEmpty();
        } else {
            assertLifecycleRejection(() -> certificateLifecycle.apply(command), CertificateLifecycleService.Rejection.NOT_READY);
        }
        assertThat(certificateHistory.current(original.binding())).contains(original);
        assertThat(certificateHistory.transition(eventId)).isEmpty();
        assertThat(certificateHistory.unchanged(eventId)).isEmpty();

        var repaired = examSelection.rebuild(location);
        assertThat(repaired.selected()).isEqualTo(new ResultSelection.Reference(resultId,
                corruptBeforeVersionWrite ? 1 : 2, corruptBeforeVersionWrite ? 9000 : 6500));
        assertThat(examSelection.projectVersion(version)).isEqualTo(version);
        var effect = selectionRepository.correctionEffect(eventId).orElseThrow();
        assertThat(effect.before()).isEqualTo(new ResultSelection.SelectedVersion(resultId, 1));
        assertThat(effect.after()).isEqualTo(new ResultSelection.SelectedVersion(resultId, 2));
        assertThat(examSelection.read(location).orElseThrow().selected())
                .isEqualTo(new ResultSelection.Reference(resultId, 2, 6500));

        var revocation = certificateLifecycle.apply(command);
        assertThat(revocation.outcome()).isEqualTo(CertificateLifecycleService.Outcome.REVOKED);
        assertThat(certificateLifecycle.apply(command)).isEqualTo(revocation);
        assertThat(certificateHistory.current(original.binding())).isEmpty();
        var recorded = certificateHistory.transition(eventId).orElseThrow();
        assertThat(recorded.resultId()).isEqualTo(resultId);
        assertThat(recorded.resultVersion()).isEqualTo(2);
        assertThat(count("formal_certificate_transitions")).isOne();
    }

    @ParameterizedTest
    @EnumSource(value = ResultSelection.Disposition.class, names = {"TECHNICALLY_INVALID", "INVALID"})
    void confirmedTechnicalRiskInvalidationUsesTheReleasedPredecessorsCurrentVersion(ResultSelection.Disposition disposition) {
        var retakes = issuedRetakes(true);
        var original = retakes.certificate();
        var binding = original.binding();
        examSelection.projectVersion(new ResultSelection.Version(UUID.randomUUID(), retakes.predecessorId(), 2,
                ResultSelection.Disposition.RELEASED, 7500));
        var correction = certificateCorrection(original, 2, disposition, null);

        if (disposition == ResultSelection.Disposition.TECHNICALLY_INVALID) {
            assertThat(sql.update("""
                    UPDATE result_selection_entry SET basis_points=6500 WHERE result_id=UUID_TO_BIN(?)
                    """, retakes.predecessorId().toString())).isOne();
            assertLifecycleRejection(() -> certificateLifecycle.apply(correction), CertificateLifecycleService.Rejection.NOT_READY);
            assertThat(certificateHistory.current(binding)).contains(original);
            assertThat(count("formal_certificate_transitions")).isZero();
            examSelection.rebuild(selectionRepository.location(retakes.predecessorId()).orElseThrow());
            var transition = certificateLifecycle.apply(correction);
            assertThat(transition.outcome()).isEqualTo(CertificateLifecycleService.Outcome.SUPERSEDED);
            assertCurrentCertificate(binding, transition.replacementId(), retakes.predecessorId(), 2, retakes.predecessorReleaseId());
            assertThat(certificateLifecycle.apply(correction)).isEqualTo(transition);
        } else {
            assertThat(certificateLifecycle.apply(correction).outcome()).isEqualTo(CertificateLifecycleService.Outcome.REVOKED);
            assertThat(certificateHistory.current(binding)).isEmpty();
        }
        assertThat(count("formal_certificate_transitions")).isOne();
    }

    @ParameterizedTest
    @CsvSource({"true,false,6500", "true,true,6500", "false,false,6500", "true,false,8500", "true,true,8500", "false,false,8500"})
    void laterRiskRetakeCorrectionReevaluatesTheCertificateInEitherDeliveryOrder(
            boolean applyInvalidationFirst, boolean requestCurrentCertificate, int score) {
        var retakes = issuedRetakes(true);
        var original = retakes.certificate();
        var binding = original.binding();
        var invalidation = certificateCorrection(original, 2, ResultSelection.Disposition.TECHNICALLY_INVALID, null);
        var before = original;
        CertificateLifecycleService.Transition restoration = null;
        if (applyInvalidationFirst) {
            restoration = certificateLifecycle.apply(invalidation);
            assertThat(restoration.outcome()).isEqualTo(CertificateLifecycleService.Outcome.SUPERSEDED);
            before = assertCurrentCertificate(binding, restoration.replacementId(), retakes.predecessorId(), 1,
                    retakes.predecessorReleaseId());
        }
        var corrected = certificateCorrection(requestCurrentCertificate ? before : original, original.resultId(),
                3, ResultSelection.Disposition.RELEASED, score);
        var result = certificateLifecycle.apply(corrected);
        assertThat(result.certificateId()).isEqualTo(before.id());
        assertThat(certificateLifecycle.apply(corrected)).isEqualTo(result);
        if (score < 7000) {
            assertThat(result.outcome()).isEqualTo(CertificateLifecycleService.Outcome.REVOKED);
            assertThat(certificateHistory.current(binding)).isEmpty();
        } else {
            assertThat(result.outcome()).isEqualTo(CertificateLifecycleService.Outcome.SUPERSEDED);
            assertCurrentCertificate(binding, result.replacementId(), original.resultId(), 3, retakes.retakeReleaseId());
        }
        if (applyInvalidationFirst) {
            assertThat(certificateLifecycle.apply(invalidation)).isEqualTo(restoration);
        } else {
            assertThat(certificateLifecycle.apply(invalidation).outcome()).isEqualTo(CertificateLifecycleService.Outcome.STALE);
        }
        assertThat(count("formal_certificate_transitions")).isEqualTo(applyInvalidationFirst ? 2 : 1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void correctedRiskPredecessorEarnsACertificateInEitherDeliveryOrder(boolean applyInvalidationFirst) {
        var retakes = issuedRetakes(true);
        var original = retakes.certificate();
        var binding = original.binding();
        var failingPredecessor = certificateCorrection(original, retakes.predecessorId(), 2,
                ResultSelection.Disposition.RELEASED, 6500);
        assertThat(certificateLifecycle.apply(failingPredecessor).outcome()).isEqualTo(CertificateLifecycleService.Outcome.UNCHANGED);
        assertThat(certificateHistory.current(binding)).contains(original);
        assertThat(count("formal_certificate_transitions")).isZero();

        var invalidation = certificateCorrection(original, 2, ResultSelection.Disposition.TECHNICALLY_INVALID, null);
        if (applyInvalidationFirst) {
            assertThat(certificateLifecycle.apply(invalidation).outcome()).isEqualTo(CertificateLifecycleService.Outcome.REVOKED);
            assertThat(certificateHistory.current(binding)).isEmpty();
        }
        var passing = certificateCorrection(original, retakes.predecessorId(), 3, ResultSelection.Disposition.RELEASED, 7500);
        var result = certificateLifecycle.apply(passing);
        assertThat(result.outcome()).isEqualTo(applyInvalidationFirst
                ? CertificateLifecycleService.Outcome.REISSUED : CertificateLifecycleService.Outcome.SUPERSEDED);
        assertCurrentCertificate(binding, result.replacementId(), retakes.predecessorId(), 3, retakes.predecessorReleaseId());
        assertThat(certificateLifecycle.apply(passing)).isEqualTo(result);
        assertThat(certificateHistory.find(original.id()).orElseThrow().statusAt(clock.instant()))
                .isEqualTo(applyInvalidationFirst ? CertificateLifecycleRepository.Status.REVOKED
                        : CertificateLifecycleRepository.Status.SUPERSEDED);
    }

    @ParameterizedTest
    @CsvSource(value = {"RELEASED,8500,false", "RELEASED,7500,true", "RELEASED,6500,true",
            "INVALID,NULL,true", "TECHNICALLY_INVALID,NULL,true"}, nullValues = "NULL")
    void ordinaryRetakeCorrectionUsesTheBestEligibleReleasedResult(
            ResultSelection.Disposition disposition, Integer score, boolean predecessorWins) {
        var retakes = issuedRetakes(false);
        var original = retakes.certificate();
        var correction = certificateCorrection(original, 2, disposition, score);
        var result = certificateLifecycle.apply(correction);
        assertThat(result.outcome()).isEqualTo(CertificateLifecycleService.Outcome.SUPERSEDED);
        assertCurrentCertificate(original.binding(), result.replacementId(),
                predecessorWins ? retakes.predecessorId() : original.resultId(), predecessorWins ? 1 : 2,
                predecessorWins ? retakes.predecessorReleaseId() : retakes.retakeReleaseId());
        assertThat(certificateLifecycle.apply(correction)).isEqualTo(result);
        assertThat(count("formal_certificate_transitions")).isOne();
    }

    @Test void relatedNonWinningCorrectionDoesNotReplaceTheCertificate() {
        var retakes = issuedRetakes(false);
        var original = retakes.certificate();
        var correction = certificateCorrection(original, retakes.predecessorId(), 2, ResultSelection.Disposition.RELEASED, 8500);
        assertThat(certificateLifecycle.apply(correction).outcome()).isEqualTo(CertificateLifecycleService.Outcome.UNCHANGED);
        assertThat(certificateHistory.current(original.binding())).contains(original);
        assertThat(count("formal_certificate_transitions")).isZero();
    }

    @ParameterizedTest
    @CsvSource({"false,false,false", "false,true,false", "false,false,true", "false,true,true",
            "true,false,false", "true,true,false", "true,false,true", "true,true,true"})
    void delayedNonWinningCorrectionCannotClaimAnotherEventsCertificateTransition(
            boolean riskEnabled, boolean firstDeliveryBeforeWinnerCorrection, boolean revoke) {
        var retakes = issuedRetakes(riskEnabled);
        var original = retakes.certificate();
        var nonWinning = certificateCorrection(original, retakes.predecessorId(), 2,
                ResultSelection.Disposition.RELEASED, 6500);
        var noChange = new CertificateLifecycleService.Transition(CertificateLifecycleService.Outcome.UNCHANGED,
                original.id(), null, null);
        if (firstDeliveryBeforeWinnerCorrection) {
            assertThat(certificateLifecycle.apply(nonWinning)).isEqualTo(noChange);
            assertThat(certificateHistory.unchanged(nonWinning.resultEventId())).contains(
                    new CertificateLifecycleRepository.UnchangedReceipt(original.id(), original.id()));
        }

        var winning = certificateCorrection(original, 2,
                revoke ? ResultSelection.Disposition.INVALID : ResultSelection.Disposition.RELEASED, revoke ? null : 8500);
        var restarted = applicationContext.getAutowireCapableBeanFactory().createBean(CertificateLifecycleServiceImpl.class);
        assertThat(restarted.apply(nonWinning)).isEqualTo(noChange);
        assertThat(certificateHistory.current(original.binding())).contains(original);
        assertThat(certificateHistory.transition(nonWinning.resultEventId())).isEmpty();
        assertThat(count("formal_certificate_transitions")).isZero();
        assertThat(certificateHistory.unchanged(nonWinning.resultEventId())).contains(
                new CertificateLifecycleRepository.UnchangedReceipt(original.id(), original.id()));

        var transition = restarted.apply(winning);
        assertThat(transition.certificateId()).isEqualTo(original.id());
        assertThat(transition.outcome()).isEqualTo(revoke
                ? CertificateLifecycleService.Outcome.REVOKED : CertificateLifecycleService.Outcome.SUPERSEDED);
        var recorded = certificateHistory.transition(winning.resultEventId()).orElseThrow();
        assertThat(recorded.resultId()).isEqualTo(original.resultId());
        assertThat(recorded.resultVersion()).isEqualTo(2);
        assertThat(recorded.transition()).isEqualTo(transition);
        assertThat(certificateHistory.unchanged(winning.resultEventId())).isEmpty();
        assertThat(restarted.apply(winning)).isEqualTo(transition);
        assertThat(restarted.apply(nonWinning)).isEqualTo(noChange);
        assertThat(count("formal_certificate_unchanged_receipts")).isOne();
        assertThat(count("formal_certificate_transitions")).isOne();

        if (revoke) {
            assertThat(certificateHistory.current(original.binding())).isEmpty();
            assertThat(certificateHistory.latest(original.binding()).orElseThrow().revocationEventId())
                    .isEqualTo(winning.resultEventId());
            var wrong = new CertificateLifecycleService.Clarification(1, original.id(), original.binding(),
                    nonWinning.resultEventId(), UUID.randomUUID());
            correctionAuthority.clarifications.put(wrong,
                    CertificateLifecycleService.ReasonCode.NO_LONGER_ELIGIBLE_AFTER_RECALCULATION);
            assertLifecycleRejection(() -> restarted.clarify(wrong), CertificateLifecycleService.Rejection.DENIED);
            var clarification = new CertificateLifecycleService.Clarification(1, original.id(), original.binding(),
                    winning.resultEventId(), UUID.randomUUID());
            var reason = CertificateLifecycleService.ReasonCode.RESULT_INVALIDATED;
            correctionAuthority.clarifications.put(clarification, reason);
            var clarified = restarted.clarify(clarification);
            assertThat(clarified.reason()).isEqualTo(reason);
            assertThat(certificateHistory.clarification(winning.resultEventId()).orElseThrow().clarification())
                    .isEqualTo(clarified);
        } else {
            var replacement = assertCurrentCertificate(original.binding(), transition.replacementId(), original.resultId(),
                    2, retakes.retakeReleaseId());
            var changedReplay = new CertificateLifecycleService.Correction(1, replacement.id(), original.binding(),
                    nonWinning.resultEventId());
            correctionAuthority.corrections.add(changedReplay);
            assertLifecycleRejection(() -> restarted.apply(changedReplay), CertificateLifecycleService.Rejection.CONFLICT);
        }
    }

    @Test void onlyTheLastCorrectionCanClaimASelectionThatReturnedToTheSameVersion() {
        var retakes = issuedRetakes(false);
        var original = retakes.certificate();
        var firstChange = certificateCorrection(original, retakes.predecessorId(), 2, ResultSelection.Disposition.RELEASED, 9500);
        var intermediate = projectCertificateCorrection(original, 2, 10000);
        var lastChange = projectCertificateCorrection(original, 3, 8500);
        var firstEffect = selectionRepository.correctionEffect(firstChange.resultEventId()).orElseThrow();
        var lastEffect = selectionRepository.correctionEffect(lastChange.resultEventId()).orElseThrow();
        assertThat(firstEffect.after()).isEqualTo(lastEffect.after()).isEqualTo(new ResultSelection.SelectedVersion(
                retakes.predecessorId(), 2));
        assertThat(certificateLifecycle.apply(firstChange).outcome()).isEqualTo(CertificateLifecycleService.Outcome.STALE);
        assertThat(certificateLifecycle.apply(intermediate).outcome()).isEqualTo(CertificateLifecycleService.Outcome.STALE);
        assertThat(count("formal_certificate_transitions")).isZero();

        var applied = certificateLifecycle.apply(lastChange);
        assertThat(applied.outcome()).isEqualTo(CertificateLifecycleService.Outcome.SUPERSEDED);
        assertCurrentCertificate(original.binding(), applied.replacementId(), retakes.predecessorId(), 2,
                retakes.predecessorReleaseId());
        var recorded = certificateHistory.transition(lastChange.resultEventId()).orElseThrow();
        assertThat(recorded.resultId()).isEqualTo(original.resultId());
        assertThat(recorded.resultVersion()).isEqualTo(3);
        assertThat(count("formal_certificate_transitions")).isOne();
    }

    @Test void aLaterVersionOnTheSameAttemptCannotDisplaceACorrectionThatStillOwnsTheSelectionChange() {
        var retakes = issuedRetakes(false);
        var original = retakes.certificate();
        var change = projectCertificateCorrection(original, 2, 6500);
        var noChange = projectCertificateCorrection(original, 3, 6000);
        assertThat(certificateLifecycle.apply(noChange).outcome()).isEqualTo(CertificateLifecycleService.Outcome.UNCHANGED);
        assertThat(certificateHistory.current(original.binding())).contains(original);

        var transition = certificateLifecycle.apply(change);
        assertThat(transition.outcome()).isEqualTo(CertificateLifecycleService.Outcome.SUPERSEDED);
        assertCurrentCertificate(original.binding(), transition.replacementId(), retakes.predecessorId(), 1,
                retakes.predecessorReleaseId());
        var recorded = certificateHistory.transition(change.resultEventId()).orElseThrow();
        assertThat(recorded.resultId()).isEqualTo(original.resultId());
        assertThat(recorded.resultVersion()).isEqualTo(2);
        assertThat(certificateHistory.transition(noChange.resultEventId())).isEmpty();
    }

    @Test void correctionEvidenceAndUnchangedReceiptAreEachAtomicWithTheirOwningTransaction() {
        var retakes = issuedRetakes(false);
        var original = retakes.certificate();
        var rolledBack = tx.execute(status -> {
            var correction = certificateCorrection(original, retakes.predecessorId(), 2,
                    ResultSelection.Disposition.RELEASED, 6500);
            assertThat(selectionRepository.correctionEffect(correction.resultEventId())).isPresent();
            status.setRollbackOnly();
            return correction;
        });
        assertThat(selectionRepository.event(rolledBack.resultEventId())).isEmpty();
        assertThat(selectionRepository.correctionEffect(rolledBack.resultEventId())).isEmpty();

        var command = certificateCorrection(original, retakes.predecessorId(), 2, ResultSelection.Disposition.RELEASED, 6500);
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO formal_certificate_unchanged_receipts")) {
                reached.set(true);
                throw new SQLException("Synthetic failure after writing an unchanged receipt");
            }
        };
        try {
            assertLifecycleRejection(() -> certificateLifecycle.apply(command), CertificateLifecycleService.Rejection.UNAVAILABLE);
        } finally {
            observer().reset();
        }
        assertThat(reached).isTrue();
        assertThat(certificateHistory.unchanged(command.resultEventId())).isEmpty();
        assertThat(certificateHistory.current(original.binding())).contains(original);
        var applied = certificateLifecycle.apply(command);
        assertThat(applied.outcome()).isEqualTo(CertificateLifecycleService.Outcome.UNCHANGED);
        assertThat(certificateLifecycle.apply(command)).isEqualTo(applied);
        correctionAuthority.corrections.remove(command);
        assertLifecycleRejection(() -> certificateLifecycle.apply(command), CertificateLifecycleService.Rejection.DENIED);
        assertThat(count("formal_certificate_unchanged_receipts")).isOne();
        assertThat(count("formal_certificate_transitions")).isZero();
    }

    @Test void anUnprocessedCorrectionWithoutRecordedSelectionEvidenceDoesNotGuessAtCausality() {
        var original = issuedLifecycleCertificate();
        var correction = projectCertificateCorrection(original, 2, 6500);
        assertThat(sql.update("DELETE FROM result_selection_correction_effects WHERE event_id=UUID_TO_BIN(?)",
                correction.resultEventId().toString())).isOne();

        assertLifecycleRejection(() -> certificateLifecycle.apply(correction), CertificateLifecycleService.Rejection.NOT_READY);
        assertThat(certificateHistory.current(original.binding())).contains(original);
        assertThat(count("formal_certificate_transitions")).isZero();
        assertThat(count("formal_certificate_unchanged_receipts")).isZero();
    }

    @Test void correctionFromAnotherPublicationOfTheSameQuizCannotChangeTheCertificate() {
        var retakes = issuedRetakes(false);
        var original = retakes.certificate();
        clock.at(StartClock.INITIAL);
        authenticate(username);
        var roster = List.of(retakes.participant().id());
        var scope = original.binding().scope();
        var terms = new FormalExamPolicy.CertificateTerms(FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 3600, false, null, false);
        var draft = formalDraft(retakes.revisionId(), roster, 1, 0, null, scope, new Capacity(null, null), false, terms,
                ReleaseConfiguration.Trigger.MANUAL);
        var publication = publishFormalDraft(draft, roster);
        var other = publication.captured().snapshot();
        sql.update("INSERT INTO formal_manual_release_test_grant VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?))",
                other.id().toString(), ownerId.toString(), scope.organizationId().toString());
        authenticate(retakes.participant().name());
        var grade = gradeFormal(randomStarts().startFormalExam(assignmentCommand(publication, "certificate-unrelated"), true), 16);
        clock.at(formalClose());
        authenticate(username);
        manualRelease.release(new uk.gegc.quizmaker.features.result.application.ManualResultReleaseService.Command(
                grade.submissionId(), grade.id(), UUID.randomUUID()));
        var foreignBinding = new CertificateLifecycleService.Binding(other.assignmentId(), other.id(),
                retakes.participant().id(), other.scope());
        var foreign = certificateHistory.current(foreignBinding).orElseThrow();
        var proper = projectCertificateCorrection(foreign, 2, 6500);
        var unrelated = new CertificateLifecycleService.Correction(1, original.id(), original.binding(), proper.resultEventId());
        correctionAuthority.corrections.add(unrelated);
        assertThat(certificateLifecycle.apply(unrelated).outcome()).isEqualTo(CertificateLifecycleService.Outcome.STALE);
        assertThat(certificateHistory.current(original.binding())).contains(original);
        assertThat(certificateHistory.current(foreignBinding)).contains(foreign);
        assertThat(count("formal_certificate_transitions")).isZero();
        assertThat(certificateLifecycle.apply(proper).outcome()).isEqualTo(CertificateLifecycleService.Outcome.REVOKED);
    }

    private record IssuedRetakes(CertificateLifecycleRepository.Certificate certificate, AssignmentParticipant participant,
                                 UUID revisionId, UUID predecessorId, UUID predecessorReleaseId, UUID retakeReleaseId) { }

    private IssuedRetakes issuedRetakes(boolean riskEnabled) {
        var variant = riskEnabled ? IssuedExamRows.Variant.RISK : IssuedExamRows.Variant.RETAKE;
        var prepared = riskEnabled ? risk : ordinary;
        var result = prepared.use(variant, () -> issueRetakes(riskEnabled));
        assertThat(certificateHistory.current(result.certificate().binding())).contains(result.certificate());
        return result;
    }

    private IssuedRetakes issueRetakes(boolean riskEnabled) {
        var participant = formalParticipant();
        var roster = List.of(participant.id());
        var organization = new Scope(ScopeKind.ORGANIZATION, UUID.randomUUID());
        var revision = formalBooleanBank();
        var terms = new FormalExamPolicy.CertificateTerms(FormalExamPolicy.CompletionMode.LEARNER_CHOICE, 7200, riskEnabled, null, false);
        var draft = formalDraft(revision, roster, 3, 0, null, organization, new Capacity(null, null), riskEnabled,
                terms, ReleaseConfiguration.Trigger.MANUAL);
        var publication = publishFormalDraft(draft, roster);
        var snapshot = publication.captured().snapshot();
        sql.update("INSERT INTO formal_manual_release_test_grant VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?))",
                snapshot.id().toString(), ownerId.toString(), organization.organizationId().toString());
        authenticate(participant.name());
        var first = assignmentCommand(publication, "certificate-lifecycle-risk-base");
        var predecessor = gradeFormal(randomStarts().startFormalExam(first, true), 16);
        var next = assignmentCommand(publication, "certificate-lifecycle-retake");
        if (riskEnabled) {
            var offer = examOpportunities.offerRisk(first.publication());
            assertThat(offer.currentScoreBasisPoints()).isEqualTo(8000);
            next = new AttemptStartService.AssignmentCommand(1, next.publication(), next.key(), offer.riskOffer().id());
        }
        var retake = gradeFormal(randomStarts().startFormalExam(next, true), 18);
        clock.at(formalClose());
        authenticate(username);
        var firstRelease = manualRelease.release(new uk.gegc.quizmaker.features.result.application.ManualResultReleaseService.Command(
                predecessor.submissionId(), predecessor.id(), UUID.randomUUID()));
        var retakeRelease = manualRelease.release(new uk.gegc.quizmaker.features.result.application.ManualResultReleaseService.Command(
                retake.submissionId(), retake.id(), UUID.randomUUID()));
        var binding = new CertificateLifecycleService.Binding(snapshot.assignmentId(), snapshot.id(), participant.id(), organization);
        var original = certificateHistory.current(binding).orElseThrow();
        assertThat(original.resultId()).isEqualTo(retake.id());
        return new IssuedRetakes(original, participant, revision, predecessor.id(), firstRelease.release().id(),
                retakeRelease.release().id());
    }

    private CertificateLifecycleRepository.Certificate assertCurrentCertificate(CertificateLifecycleService.Binding binding,
            UUID certificateId, UUID resultId, long version, UUID releaseId) {
        var current = certificateHistory.current(binding).orElseThrow();
        assertThat(current.id()).isEqualTo(certificateId);
        assertThat(current.resultId()).isEqualTo(resultId);
        assertThat(current.resultVersion()).isEqualTo(version);
        assertThat(sql.queryForObject("SELECT BIN_TO_UUID(release_id) FROM formal_exam_certificates WHERE id=UUID_TO_BIN(?)",
                String.class, current.id().toString())).isEqualTo(releaseId.toString());
        return current;
    }

    @Test void certificateMigrationUpgradesARealV229IssuanceRow() throws Exception {
        var initial = issuedLifecycleCertificate();
        var tables = List.of("formal_certificate_reason_clarifications", "formal_certificate_transitions",
                "formal_exam_certificates", "formal_exam_certificate_work");
        try {
            executeCertificateMigration("V229__persist_formal_exam_certificate_issuance.sql", tables);
            sql.update("""
                    INSERT INTO upgrade_formal_exam_certificates
                        (id, schema_version, assignment_id, participant_id, publication_id, finalized_at, result_id,
                         result_version, release_id, release_version, issued_at, certificate_status)
                    SELECT id, schema_version, assignment_id, participant_id, publication_id, finalized_at, result_id,
                           result_version, release_id, release_version, issued_at, certificate_status
                    FROM formal_exam_certificates
                    """);
            var issuance = """
                    SELECT BIN_TO_UUID(id) id, schema_version, BIN_TO_UUID(assignment_id) assignment_id,
                           BIN_TO_UUID(participant_id) participant_id, BIN_TO_UUID(publication_id) publication_id,
                           finalized_at, BIN_TO_UUID(result_id) result_id, result_version,
                           BIN_TO_UUID(release_id) release_id, release_version, issued_at, certificate_status
                    FROM upgrade_formal_exam_certificates
                    """;
            var issued = sql.queryForMap(issuance);
            executeCertificateMigration("V231__persist_formal_certificate_lifecycle.sql", tables);
            assertThat(sql.queryForMap(issuance)).isEqualTo(issued);
            assertThat(sql.queryForObject("SELECT current_slot FROM upgrade_formal_exam_certificates", Integer.class)).isOne();
            assertThat(sql.queryForObject("SELECT initial_slot FROM upgrade_formal_exam_certificates", Integer.class)).isOne();
            assertThat(count("upgrade_formal_certificate_transitions")).isZero();
            assertThatThrownBy(() -> sql.update("""
                    INSERT INTO upgrade_formal_exam_certificates
                        (id, schema_version, assignment_id, participant_id, publication_id, finalized_at, result_id,
                         result_version, release_id, release_version, issued_at, certificate_status)
                    SELECT UUID_TO_BIN(?), schema_version, assignment_id, participant_id, publication_id,
                           finalized_at, result_id, result_version, release_id, release_version, issued_at, certificate_status
                    FROM formal_exam_certificates WHERE id=UUID_TO_BIN(?)
                    """, UUID.randomUUID().toString(), initial.id().toString()))
                    .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
            var correction = projectCertificateCorrection(initial, 2, 6500);
            assertThat(certificateLifecycle.apply(correction).outcome()).isEqualTo(CertificateLifecycleService.Outcome.REVOKED);
            sql.update("UPDATE upgrade_formal_exam_certificates SET current_slot=NULL");
            sql.update("""
                    INSERT INTO upgrade_formal_certificate_transitions
                        (event_id, requested_certificate_id, certificate_id, result_id, result_version,
                         replacement_id, reason_code, recorded_at)
                    SELECT event_id, requested_certificate_id, certificate_id, result_id, result_version,
                           replacement_id, reason_code, recorded_at
                    FROM formal_certificate_transitions WHERE event_id=UUID_TO_BIN(?)
                    """, correction.resultEventId().toString());
            executeCertificateMigration("V232__retain_latest_formal_certificate_after_revocation.sql", tables);
            assertThat(sql.queryForMap(issuance)).isEqualTo(issued);
            assertThat(sql.queryForObject("SELECT current_slot FROM upgrade_formal_exam_certificates", Integer.class)).isNull();
            assertThat(sql.queryForObject("SELECT latest_slot FROM upgrade_formal_exam_certificates", Integer.class)).isOne();
            assertThat(sql.queryForObject("SELECT terminal_slot FROM upgrade_formal_certificate_transitions", Integer.class)).isOne();
        } finally {
            for (String table : tables) sql.execute("DROP TABLE IF EXISTS upgrade_" + table);
        }
    }

    private void executeCertificateMigration(String migration, List<String> tables) throws java.io.IOException {
        var resource = new org.springframework.core.io.ClassPathResource("db/migration/" + migration);
        var script = resource.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)
                .replace("CONSTRAINT ", "CONSTRAINT upgrade_");
        for (String table : tables) script = script.replace(table, "upgrade_" + table);
        var shadowScript = new org.springframework.core.io.ByteArrayResource(
                script.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        sql.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
            org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(connection, shadowScript);
            return null;
        });
    }

    @Test void replacementWaitsForGradedActivityEvidence() {
        var initial = issuedLifecycleCertificate();
        var command = projectCertificateCorrection(initial, 2, 7500);
        var attempt = sql.queryForObject("SELECT BIN_TO_UUID(attempt_id) FROM attempt_automatic_result WHERE id=UUID_TO_BIN(?)",
                String.class, initial.resultId().toString());
        sql.update("UPDATE attempt_lifecycle_state SET activity_kind='UNGRADED' WHERE attempt_id=UUID_TO_BIN(?)", attempt);
        assertLifecycleRejection(() -> certificateLifecycle.apply(command), CertificateLifecycleService.Rejection.NOT_READY);
        assertThat(certificateHistory.current(initial.binding())).contains(initial);
        assertThat(count("formal_certificate_transitions")).isZero();
        sql.update("UPDATE attempt_lifecycle_state SET activity_kind='GRADED' WHERE attempt_id=UUID_TO_BIN(?)", attempt);
        assertThat(certificateLifecycle.apply(command).outcome()).isEqualTo(CertificateLifecycleService.Outcome.SUPERSEDED);
    }

    @Test void retainedCertificateLifecycleAndClarificationDoNotRequireHolderLogin() {
        var initial = issuedLifecycleCertificate();
        var expiry = formalClose().plusSeconds(60);
        sql.update("UPDATE formal_exam_certificates SET expires_at=? WHERE id=UUID_TO_BIN(?)",
                LocalDateTime.ofInstant(expiry, ZoneOffset.UTC), initial.id().toString());
        sql.update("UPDATE users SET is_deleted=TRUE, is_active=FALSE WHERE user_id=UUID_TO_BIN(?)",
                initial.binding().participantId().toString());
        assertThat(certificateHistory.find(initial.id()).orElseThrow().statusAt(expiry.minusSeconds(1)))
                .isEqualTo(CertificateLifecycleRepository.Status.VALID);
        assertThat(certificateHistory.find(initial.id()).orElseThrow().statusAt(expiry))
                .isEqualTo(CertificateLifecycleRepository.Status.EXPIRED);

        var supersede = certificateLifecycle.apply(projectCertificateCorrection(initial, 2, 7500));
        var replacement = certificateHistory.find(supersede.replacementId()).orElseThrow();
        assertThat(replacement.expiresAt()).isEqualTo(expiry);
        var withdrawn = projectCertificateCorrection(replacement, 3, 6500);
        assertThat(certificateLifecycle.apply(withdrawn).outcome()).isEqualTo(CertificateLifecycleService.Outcome.REVOKED);
        assertThat(certificateHistory.find(initial.id()).orElseThrow().statusAt(expiry))
                .isEqualTo(CertificateLifecycleRepository.Status.SUPERSEDED);
        assertThat(certificateHistory.find(replacement.id()).orElseThrow().statusAt(expiry))
                .isEqualTo(CertificateLifecycleRepository.Status.REVOKED);
        assertThat(certificateHistory.current(initial.binding())).isEmpty();

        var clarification = new CertificateLifecycleService.Clarification(1, replacement.id(), initial.binding(),
                withdrawn.resultEventId(), UUID.randomUUID());
        var reason = CertificateLifecycleService.ReasonCode.NO_LONGER_ELIGIBLE_AFTER_RECALCULATION;
        assertLifecycleRejection(() -> certificateLifecycle.clarify(clarification), CertificateLifecycleService.Rejection.DENIED);
        correctionAuthority.clarifications.put(clarification, CertificateLifecycleService.ReasonCode.RESULT_INVALIDATED);
        assertLifecycleRejection(() -> certificateLifecycle.clarify(clarification), CertificateLifecycleService.Rejection.DENIED);
        correctionAuthority.clarifications.put(clarification, reason);
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO formal_certificate_reason_clarifications")) {
                reached.set(true);
                throw new SQLException("Synthetic failure after writing a clarification");
            }
        };
        try {
            assertLifecycleRejection(() -> certificateLifecycle.clarify(clarification), CertificateLifecycleService.Rejection.UNAVAILABLE);
        } finally {
            observer().reset();
        }
        assertThat(reached).isTrue();
        assertThat(certificateHistory.clarification(withdrawn.resultEventId())).isEmpty();
        var clarified = certificateLifecycle.clarify(clarification);
        assertThat(clarified.reason()).isEqualTo(reason);
        var restarted = applicationContext.getAutowireCapableBeanFactory().createBean(CertificateLifecycleServiceImpl.class);
        assertThat(restarted.clarify(clarification)).isEqualTo(clarified);
        assertThat(certificateHistory.transition(withdrawn.resultEventId()).orElseThrow().reason()).isNull();
        assertThat(certificateHistory.current(initial.binding())).isEmpty();
        assertThat(count("formal_certificate_reason_clarifications")).isOne();
        assertThat(count("formal_certificate_transitions")).isEqualTo(2);
    }

    private CertificateLifecycleRepository.Certificate issuedLifecycleCertificate() {
        var issued = single.use(IssuedExamRows.Variant.SINGLE, this::issueCertificate);
        assertThat(certificateHistory.current(issued.binding())).contains(issued);
        return issued;
    }

    private CertificateLifecycleRepository.Certificate issueCertificate() {
        var participant = formalParticipant();
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 3600, false, null, false), false, 1);
        authenticate(participant.name());
        var start = randomStarts().startFormalExam(assignmentCommand(publication, "certificate-lifecycle"), true);
        var grade = gradeFormal(start, 16);
        SecurityContextHolder.clearContext();
        releaseFormalGrade(publication, grade);
        var snapshot = publication.captured().snapshot();
        return certificateHistory.current(new CertificateLifecycleService.Binding(snapshot.assignmentId(), snapshot.id(),
                participant.id(), snapshot.scope())).orElseThrow();
    }

    private CertificateLifecycleService.Correction projectCertificateCorrection(
            CertificateLifecycleRepository.Certificate certificate, long version, int score) {
        return certificateCorrection(certificate, version, ResultSelection.Disposition.RELEASED, score);
    }

    private CertificateLifecycleService.Correction certificateCorrection(CertificateLifecycleRepository.Certificate certificate,
            long version, ResultSelection.Disposition disposition, Integer score) {
        return certificateCorrection(certificate, certificate.resultId(), version, disposition, score);
    }

    private CertificateLifecycleService.Correction certificateCorrection(CertificateLifecycleRepository.Certificate certificate,
            UUID resultId, long version, ResultSelection.Disposition disposition, Integer score) {
        var fact = examSelection.projectVersion(new ResultSelection.Version(UUID.randomUUID(), resultId,
                version, disposition, score));
        var command = new CertificateLifecycleService.Correction(1, certificate.id(), certificate.binding(), fact.eventId());
        correctionAuthority.corrections.add(command);
        return command;
    }

    private static void assertLifecycleRejection(Runnable call, CertificateLifecycleService.Rejection reason) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(CertificateLifecycleService.Rejected.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason));
    }
}
