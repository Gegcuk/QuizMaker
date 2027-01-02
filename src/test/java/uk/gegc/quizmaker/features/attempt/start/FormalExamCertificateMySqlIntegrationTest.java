package uk.gegc.quizmaker.features.attempt.start;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Scope;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentStop;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.repository.FormalExamOpportunityRepository.Closure;
import uk.gegc.quizmaker.features.result.application.ScheduledResultReleaseService;
import uk.gegc.quizmaker.features.result.domain.model.AutomaticResult;
import uk.gegc.quizmaker.features.result.application.ReleaseConfigurationService.Publication;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration.ScheduleInput;
import uk.gegc.quizmaker.features.result.infra.release.ReleaseConfigurationFormat;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcReleaseConfigurationRepository;

import static org.assertj.core.api.Assertions.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.*;

/** Official result evidence, certificate issuance, recovery and proof under contention. */
class FormalExamCertificateMySqlIntegrationTest extends PreparedExamFixture {
    // Stop before release, evidence damage, failure injection or racing operations.
    private final Prepared<Graded> scheduled = new Prepared<>(() -> gradeSingle(true, certificateDue()));
    private final Prepared<Graded> recovery = new Prepared<>(() -> gradeSingle(false, null));
    private final Prepared<Activities> activities = new Prepared<>(this::gradeTwoActivities);
    private final Prepared<Retake> ordinary = new Prepared<>(this::gradeOrdinaryRetake);
    private final Prepared<Retake> manualRisk = new Prepared<>(this::gradeManualRisk);
    private final Prepared<Retake> concurrentRisk = new Prepared<>(this::gradeConcurrentRisk);

    private record Graded(AssignmentParticipant participant, AssignmentPublication.Result publication,
                          Reference reference, AutomaticResult grade) { }
    private record Activities(AssignmentPublication.Result valid, AutomaticResult validGrade,
                              AssignmentPublication.Result disputed, AutomaticResult disputedGrade) { }
    private record Retake(AssignmentParticipant participant, AssignmentPublication.Result publication,
                          Reference reference, AutomaticResult predecessor, AutomaticResult retake) { }

    private static Instant certificateDue() {
        return formalClose().plusSeconds(60);
    }

    private Graded gradeSingle(boolean earlyScore, Instant due) {
        var participant = formalParticipant();
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 3600, false, due, false), earlyScore, 1);
        var command = assignmentCommand(publication, "certificate-release-evidence");
        authenticate(participant.name());
        var grade = gradeFormal(randomStarts().startFormalExam(command, true), 16);
        return new Graded(participant, publication, command.publication(), grade);
    }

    private Graded gradeWithoutEarlyScore() {
        createOwnerAndQuiz();
        return gradeSingle(false, certificateDue());
    }

    private Activities gradeTwoActivities() {
        var participant = formalParticipant();
        var due = certificateDue();
        var revision = formalBooleanBank();
        var valid = certificateExam(revision, participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 3600, false, null, false), false, 1);
        var disputed = certificateExam(revision, participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 3600, false, due, false), false, 1);
        authenticate(participant.name());
        var validGrade = gradeFormal(randomStarts().startFormalExam(assignmentCommand(valid, "valid-certificate"), true), 16);
        var disputedGrade = gradeFormal(randomStarts().startFormalExam(
                assignmentCommand(disputed, "disputed-certificate"), true), 16);
        return new Activities(valid, validGrade, disputed, disputedGrade);
    }

    private Retake gradeOrdinaryRetake() {
        var participant = formalParticipant();
        var due = certificateDue();
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.LEARNER_CHOICE, 7200, false, due, false), false, 3);
        var first = assignmentCommand(publication, "certificate-selected-predecessor");
        authenticate(participant.name());
        var predecessor = gradeFormal(randomStarts().startFormalExam(first, true), 16);
        var retake = gradeFormal(randomStarts().startFormalExam(
                assignmentCommand(publication, "certificate-graded-retake"), true), 12);
        return new Retake(participant, publication, first.publication(), predecessor, retake);
    }

    private Retake gradeManualRisk() {
        var participant = formalParticipant();
        var organization = new Scope(ScopeKind.ORGANIZATION, UUID.randomUUID());
        var roster = List.of(participant.id());
        var terms = new FormalExamPolicy.CertificateTerms(FormalExamPolicy.CompletionMode.LEARNER_CHOICE,
                7200, true, null, false);
        var publication = publishFormalDraft(formalDraft(formalBooleanBank(), roster, 3, 0, null, organization,
                new Capacity(null, null), true, terms, ReleaseConfiguration.Trigger.MANUAL), roster);
        sql.update("""
                INSERT INTO formal_manual_release_test_grant VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?))
                """, publication.captured().snapshot().id().toString(), ownerId.toString(), organization.organizationId().toString());
        authenticate(participant.name());
        var initial = assignmentCommand(publication, "certificate-before-risk-invalidation");
        var predecessor = gradeFormal(randomStarts().startFormalExam(initial, true), 16);
        var offer = examOpportunities.offerRisk(initial.publication());
        assertThat(offer.currentScoreBasisPoints()).isEqualTo(8_000);
        var risk = new AttemptStartService.AssignmentCommand(initial.version(), initial.publication(),
                CommandReceipt.Key.from("certificate-risk-invalidation"), offer.riskOffer().id());
        var retake = gradeFormal(randomStarts().startFormalExam(risk, true), 12);
        return new Retake(participant, publication, initial.publication(), predecessor, retake);
    }

    private Retake gradeConcurrentRisk() {
        var participant = formalParticipant();
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.LEARNER_CHOICE, 7200, true, null, false), true, 3);
        var command = assignmentCommand(publication, "concurrent-proof-first");
        var reference = command.publication();
        authenticate(participant.name());
        var predecessor = gradeFormal(randomStarts().startFormalExam(command, true), 16);
        var offer = examOpportunities.offerRisk(reference).riskOffer();
        var retake = new AttemptStartService.AssignmentCommand(1, reference, CommandReceipt.Key.from("concurrent-proof-risk"), offer.id());
        var risk = gradeFormal(randomStarts().startFormalExam(retake, true), 15);
        return new Retake(participant, publication, reference, predecessor, risk);
    }

    @Test
    void failedExamRestoreRollsBackAndRetryStartsBeforeRelease() {
        var original = scheduled.get();
        releaseFormalGrade(original.publication(), original.grade());
        assertThat(count("formal_exam_certificate_work")).isOne();
        clearAuditEvidence();
        cleanup();
        setup();

        // Reject a late write after responses and submission have already been inserted.
        sql.execute("""
                CREATE TRIGGER reject_exam_restore BEFORE INSERT ON attempt_automatic_result
                FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Rejected exam restore'
                """);
        try {
            assertThatThrownBy(scheduled::get).isInstanceOf(DataAccessException.class)
                    .hasStackTraceContaining("Rejected exam restore");
        } finally {
            sql.execute("DROP TRIGGER reject_exam_restore");
        }
        assertThat(count("users")).isZero();
        assertThat(count("attempt_accepted_response")).isZero();
        assertThat(count("attempt_submission")).isZero();
        assertThat(count("attempt_automatic_result")).isZero();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        var restored = scheduled.get();
        assertThat(clock.instant()).isEqualTo(StartClock.INITIAL);
        assertThat(count("attempt_accepted_response")).isEqualTo(20);
        assertThat(count("attempt_automatic_result")).isOne();
        assertThat(count("attempt_result_release")).isZero();
        assertThat(count("formal_exam_certificate_work")).isZero();
        assertThat(examOpportunities.read(restored.reference()).currentScoreBasisPoints()).isEqualTo(8000);
        releaseFormalGrade(restored.publication(), restored.grade());
        assertThat(count("formal_exam_certificate_work")).isOne();
    }

    @Test
    void formalRetakesCertifyOnlyTheBestValidReleasedGrade() {
        createOwnerAndQuiz();
        var participant = formalParticipant();
        var terms = new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.LEARNER_CHOICE, 7200, false, null, false);
        var publication = certificateExam(participant, terms, true, 3);
        var first = assignmentCommand(publication, "certificate-invalid-first");
        authenticate(participant.name());
        var invalid = gradeFormal(randomStarts().startFormalExam(first, true), 20);
        assertThat(examOpportunities.read(first.publication()).currentScoreBasisPoints()).isEqualTo(10_000);
        examSelection.projectVersion(new uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Version(
                UUID.randomUUID(), invalid.id(), 2, uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Disposition.INVALID, null));

        // Grading order is by creation time and then UUID. Keep the winner last regardless of generated IDs.
        clock.at(StartClock.INITIAL.plusSeconds(1));
        var lower = gradeFormal(randomStarts().startFormalExam(
                assignmentCommand(publication, "certificate-lower"), true), 12);
        clock.at(StartClock.INITIAL.plusSeconds(2));
        var winner = gradeFormal(randomStarts().startFormalExam(
                assignmentCommand(publication, "certificate-winner"), true), 18);
        releaseFormalGrade(publication, lower);
        assertThat(count("formal_exam_certificates")).isZero();
        releaseFormalGrade(publication, winner);

        assertThat(sql.queryForList("SELECT BIN_TO_UUID(result_id) FROM attempt_result_release", String.class))
                .containsExactlyInAnyOrder(lower.id().toString(), winner.id().toString());
        assertThat(count("formal_exam_certificates")).isOne();
        assertThat(sql.queryForList("""
                SELECT BIN_TO_UUID(c.result_id) FROM formal_exam_certificates c
                JOIN attempt_result_release r ON r.id=c.release_id AND r.result_id=c.result_id
                """, String.class))
                .containsExactly(winner.id().toString());
    }

    @ParameterizedTest @CsvSource({"false,false", "true,false", "true,true"})
    void certificateWaitsForRestoredOfficialReleaseEvidence(boolean earlyScore, boolean corruptHash) {
        var exam = earlyScore ? scheduled.get() : gradeWithoutEarlyScore();
        var due = certificateDue();
        var publication = exam.publication();
        var grade = exam.grade();
        if (earlyScore) {
            assertThat(examOpportunities.read(exam.reference()).currentScoreBasisPoints()).isEqualTo(8000);
            assertThat(count("result_selection_entry")).isOne();
        }
        releaseFormalGrade(publication, grade);
        assertThat(count("formal_exam_certificate_work")).isOne();
        var schedule = sql.queryForMap("SELECT * FROM attempt_scheduled_release");
        assertThat(sql.update("DELETE FROM attempt_scheduled_release")).isOne();
        if (corruptHash) {
            var corrupt = new HashMap<>(schedule);
            corrupt.put("configuration_hash", "0".repeat(64));
            restoreScheduledRelease(corrupt);
        }

        clock.at(due);
        certificates.runBatch(10, null);
        assertThat(count("attempt_result_release")).isOne();
        assertThat(count("formal_exam_certificates")).isZero();
        assertThat(count("formal_exam_certificate_work")).isOne();

        if (corruptHash) assertThat(sql.update("DELETE FROM attempt_scheduled_release")).isOne();
        restoreScheduledRelease(schedule);
        certificates.runBatch(10, null);
        assertThat(count("formal_exam_certificates")).isOne();
        assertThat(count("formal_exam_certificate_work")).isZero();
    }

    private void restoreScheduledRelease(Map<String, Object> row) {
        assertThat(new NamedParameterJdbcTemplate(sql).update("""
                INSERT INTO attempt_scheduled_release (submission_id, schema_version, result_id,
                    configuration_id, configuration_hash, event_id, due_at, registered_at, work_state,
                    failures, row_version, next_at, last_failure)
                VALUES (:submission_id, :schema_version, :result_id, :configuration_id, :configuration_hash,
                    :event_id, :due_at, :registered_at, :work_state, :failures, :row_version, :next_at, :last_failure)
                """, row)).isOne();
    }

    @ParameterizedTest @ValueSource(strings = {"configuration", "registration"})
    void certificateAndReleaseReplayRequireIntactScheduledEvidence(String damagedField) {
        var exam = scheduled.get();
        var due = certificateDue();
        var publication = exam.publication();
        var grade = exam.grade();
        assertThat(examOpportunities.read(exam.reference()).currentScoreBasisPoints()).isEqualTo(8000);
        releaseFormalGrade(publication, grade);

        var schedule = sql.queryForMap("SELECT * FROM attempt_scheduled_release");
        var damaged = new HashMap<>(schedule);
        UUID revision = publication.captured().snapshot().definition().quizRevisionId();
        try {
            if (damagedField.equals("configuration")) {
                var rule = publication.captured().snapshot().definition().policy().formalExam().release().rule();
                var versionThree = publishMatchingReleaseConfiguration(revision, rule, due);
                assertThat(versionThree.hash()).isEqualTo(schedule.get("configuration_hash"));
                damaged.put("configuration_id", sql.queryForObject("SELECT UUID_TO_BIN(?)", byte[].class,
                        versionThree.id().toString()));
            } else {
                damaged.put("registered_at", LocalDateTime.ofInstant(formalClose().plusSeconds(1), ZoneOffset.UTC));
            }
            var original = scheduledRelease.execute(grade.submissionId());
            assertThat(original.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.REPLAYED);
            assertThat(count("formal_exam_certificate_work")).isOne();

            assertThat(sql.update("DELETE FROM attempt_scheduled_release")).isOne();
            restoreScheduledRelease(damaged);
            clock.at(due);
            assertThat(scheduledRelease.execute(grade.submissionId()).outcome())
                    .isEqualTo(ScheduledResultReleaseService.Outcome.REVIEW);
            certificates.runBatch(10, null);
            assertThat(count("attempt_result_release")).isOne();
            assertThat(count("formal_exam_certificate_work")).isOne();
            assertThat(count("formal_exam_certificates")).isZero();

            assertThat(sql.update("DELETE FROM attempt_scheduled_release")).isOne();
            restoreScheduledRelease(schedule);
            assertThat(scheduledRelease.execute(grade.submissionId())).isEqualTo(original);
            certificates.runBatch(10, null);
            assertThat(count("formal_exam_certificate_work")).isZero();
            assertThat(count("formal_exam_certificates")).isOne();
        } finally {
            sql.update("DELETE FROM result_release_configuration_heads WHERE quiz_id=UUID_TO_BIN(?) AND revision_id=UUID_TO_BIN(?)",
                    quizId.toString(), revision.toString());
        }
    }

    private Publication publishMatchingReleaseConfiguration(UUID revision, ReleaseConfiguration original, Instant due) {
        var intermediate = ReleaseConfiguration.formal(1, Set.of(ReleaseConfiguration.Trigger.SCHEDULED), null,
                new ScheduleInput(LocalDateTime.ofInstant(due, ZoneOffset.UTC), "UTC", null));
        var format = new ReleaseConfigurationFormat();
        var versionTwo = new Publication(UUID.randomUUID(), quizId, revision, 2,
                ReleaseConfigurationFormat.hash(format.encode(intermediate)), intermediate, clock.instant(), false);
        var versionThree = new Publication(UUID.randomUUID(), quizId, revision, 3,
                ReleaseConfigurationFormat.hash(format.encode(original)), original, clock.instant(), false);
        tx.executeWithoutResult(status -> {
            var repository = new JdbcReleaseConfigurationRepository(new NamedParameterJdbcTemplate(source));
            for (var publication : List.of(versionTwo, versionThree)) {
                repository.insert(publication, ownerId);
                repository.pointTo(publication);
            }
        });
        return versionThree;
    }

    @Test void duplicateOfficialReleaseDeliveryRetainsDueTimeAndIssuanceRedactsJdbcTrace() {
        var exam = scheduled.get();
        var participant = exam.participant();
        var due = certificateDue();
        var publication = exam.publication();
        var grade = exam.grade();
        assertThat(examOpportunities.read(exam.reference()).currentScoreBasisPoints()).isEqualTo(8000);
        releaseFormalGrade(publication, grade);
        var release = scheduledRelease.execute(grade.submissionId()).release();
        var scheduledWork = sql.queryForObject("SELECT due_at FROM formal_exam_certificate_work", LocalDateTime.class);
        var event = new uk.gegc.quizmaker.features.result.application.FormalResultReleased(release);
        tx.executeWithoutResult(status -> applicationContext.publishEvent(event));
        assertThat(count("formal_exam_certificate_work")).isOne();
        assertThat(sql.queryForObject("SELECT due_at FROM formal_exam_certificate_work", LocalDateTime.class))
                .isEqualTo(scheduledWork).isEqualTo(LocalDateTime.ofInstant(due, ZoneOffset.UTC));
        assertThat(count("formal_exam_certificates")).isZero();

        var logger = (Logger) LoggerFactory.getLogger(org.springframework.jdbc.core.StatementCreatorUtils.class);
        var level = logger.getLevel();
        var additive = logger.isAdditive();
        var trace = new ListAppender<ILoggingEvent>();
        trace.start();
        logger.addAppender(trace);
        try {
            logger.setAdditive(false);
            logger.setLevel(Level.TRACE);
            clock.at(due);
            certificates.runBatch(10, null);
        } finally {
            logger.detachAppender(trace);
            logger.setLevel(level);
            logger.setAdditive(additive);
            trace.stop();
        }
        assertThat(count("formal_exam_certificates")).isOne();
        assertThat(count("formal_exam_certificate_work")).isZero();
        var certificateId = sql.queryForObject("SELECT BIN_TO_UUID(id) FROM formal_exam_certificates", String.class);
        var messages = trace.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(messages).anyMatch(message -> message.contains("[private SQL text]"));
        assertThat(messages.stream().anyMatch(message -> message.contains(participant.id().toString())
                || message.contains(grade.id().toString()) || message.contains(release.id().toString())
                || message.contains(certificateId))).as("worker JDBC TRACE contains a protected identifier").isFalse();
        tx.executeWithoutResult(status -> applicationContext.publishEvent(event));
        assertThat(count("formal_exam_certificates")).isOne();
        assertThat(count("formal_exam_certificate_work")).isZero();
    }

    @Test void freshStartWithSeparateCertificateApprovalFailsBeforeRecordingAnyEffects() {
        createOwnerAndQuiz();
        var participant = formalParticipant();
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 3600, false, null, true), false, 1);
        authenticate(participant.name());
        var command = assignmentCommand(publication, "unsupported-certificate-approval");
        var before = targetSnapshot();
        denied(() -> randomStarts().startFormalExam(command, true), UNSUPPORTED_CAPABILITY);
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(count("attempt_assignment_start_binding")).isZero();
        assertThat(count("formal_exam_opportunities")).isZero();
        assertThat(count("formal_exam_certificate_work")).isZero();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void initialCertificateUsesExactlyTheFinalOfficialResult(boolean passing) {
        createOwnerAndQuiz();
        var participant = formalParticipant();
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 3600, false, null, false), true, 1);
        var command = assignmentCommand(publication, "issue-certificate");
        authenticate(participant.name());
        var grade = gradeFormal(randomStarts().startFormalExam(command, true), passing ? 16 : 12);
        assertThat(count("formal_exam_certificates")).isZero();
        assertThat(count("formal_exam_certificate_work")).isZero();

        SecurityContextHolder.clearContext();
        releaseFormalGrade(publication, grade);
        var replay = scheduledRelease.execute(grade.submissionId());
        assertThat(replay.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.REPLAYED);
        assertThat(count("formal_exam_certificate_work")).isZero();
        if (passing) {
            var issuing = sql.queryForMap("""
                    SELECT BIN_TO_UUID(id) certificate_id, BIN_TO_UUID(publication_id) publication_id,
                           BIN_TO_UUID(participant_id) participant_id, BIN_TO_UUID(result_id) result_id, result_version,
                           BIN_TO_UUID(release_id) release_id, release_version, certificate_status, issued_at
                    FROM formal_exam_certificates
                    """);
            assertThat(issuing).containsEntry("publication_id", command.publication().snapshotId().toString())
                    .containsEntry("participant_id", participant.id().toString())
                    .containsEntry("result_id", grade.id().toString()).containsEntry("result_version", 1L)
                    .containsEntry("release_id", replay.release().id().toString())
                    .containsEntry("certificate_status", "ISSUED")
                    .containsEntry("issued_at", LocalDateTime.ofInstant(formalClose(), ZoneOffset.UTC));
            var publicId = UUID.fromString((String) issuing.get("certificate_id"));
            assertThat(publicId.version()).isEqualTo(4);
            assertThat(publicId).isNotIn(grade.id(), participant.id(), replay.release().id());
            assertThat(count("formal_exam_certificates")).isOne();
        } else {
            assertThat(count("formal_exam_certificates")).isZero();
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void certificateWaitsForRestoredActivityEvidenceWithoutReplayingRelease(boolean missingEvidence) {
        var exams = activities.get();
        var due = certificateDue();
        var validGrade = exams.validGrade();
        var disputedGrade = exams.disputedGrade();
        releaseFormalGrade(exams.valid(), validGrade);
        releaseFormalGrade(exams.disputed(), disputedGrade);
        assertThat(count("formal_exam_certificates")).isOne();
        assertThat(count("formal_exam_certificate_work")).isOne();
        // Exercise inconsistent restored evidence after a genuine result and release have committed.
        var retained = sql.queryForMap("SELECT * FROM attempt_lifecycle_state WHERE attempt_id=UUID_TO_BIN(?)",
                disputedGrade.attemptId().toString());
        if (missingEvidence) removeCertificateAttemptLifecycle(disputedGrade.attemptId());
        else markCertificateAttemptUngraded(disputedGrade.attemptId());

        String outcome = missingEvidence ? "excluded_unknown_activity" : "excluded_ungraded";
        double excludedBefore = certificateOutcomeCount(outcome);
        clock.at(due);
        certificates.runBatch(10, null);
        assertThat(certificateOutcomeCount(outcome)).isEqualTo(excludedBefore + 1);
        assertThat(sql.queryForList("SELECT BIN_TO_UUID(blocked_attempt_id) FROM formal_exam_certificate_work", String.class))
                .containsExactly(disputedGrade.attemptId().toString());

        certificates.runBatch(10, null);
        assertThat(certificateOutcomeCount(outcome)).isEqualTo(excludedBefore + 1);
        assertThat(sql.queryForList("SELECT BIN_TO_UUID(result_id) FROM formal_exam_certificates", String.class))
                .containsExactly(validGrade.id().toString());

        if (missingEvidence) {
            assertThat(new NamedParameterJdbcTemplate(sql).update("""
                    INSERT INTO attempt_lifecycle_state (attempt_id, lifecycle_version, row_version, execution_state,
                        answer_collection_state, created_at, updated_at, started_at, submitted_at, activity_kind)
                    VALUES (:attempt_id,:lifecycle_version,:row_version,:execution_state,
                        :answer_collection_state,:created_at,:updated_at,:started_at,:submitted_at,:activity_kind)
                    """, retained)).isOne();
        } else {
            restoreCertificateAttemptGraded(disputedGrade.attemptId());
        }
        certificates.runBatch(10, null);
        certificates.runBatch(10, null);
        assertThat(sql.queryForList("SELECT BIN_TO_UUID(result_id) FROM formal_exam_certificates", String.class))
                .containsExactlyInAnyOrder(validGrade.id().toString(), disputedGrade.id().toString());
        assertThat(count("formal_exam_certificate_work")).isZero();
        assertThat(count("attempt_automatic_result")).isEqualTo(2);
        assertThat(count("attempt_result_release")).isEqualTo(2);
    }

    @Test void correctedReleasedResultQueuesInitialCertificateAtomically() {
        createOwnerAndQuiz();
        var participant = formalParticipant();
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 3600, false, null, false), false, 1);
        authenticate(participant.name());
        var first = gradeFormal(randomStarts().startFormalExam(assignmentCommand(publication, "certificate-score-correction"), true), 12);
        releaseFormalGrade(publication, first);
        assertThat(count("formal_exam_certificates")).isZero();
        assertThat(count("formal_exam_certificate_work")).isZero();

        var corrected = new uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Version(
                UUID.randomUUID(), first.id(), 2,
                uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Disposition.RELEASED, 8_000);
        tx.executeWithoutResult(status -> {
            examSelection.projectVersion(corrected);
            assertThat(count("formal_exam_certificate_work")).isOne();
            assertThat(count("formal_exam_certificates")).isZero();
            status.setRollbackOnly();
        });
        assertThat(count("formal_exam_certificate_work")).isZero();
        assertThat(count("result_selection_version")).isOne();

        assertThat(examSelection.projectVersion(corrected)).isEqualTo(corrected);
        assertThat(examSelection.projectVersion(corrected)).isEqualTo(corrected);
        assertThat(count("formal_exam_certificate_work")).isOne();
        certificates.runBatch(10, null);
        assertThat(examSelection.projectVersion(corrected)).isEqualTo(corrected);
        certificates.runBatch(10, null);
        assertThat(sql.queryForList("SELECT BIN_TO_UUID(result_id) FROM formal_exam_certificates", String.class))
                .containsExactly(first.id().toString());
        assertThat(sql.queryForObject("SELECT result_version FROM formal_exam_certificates", Long.class)).isEqualTo(2L);
        assertThat(count("formal_exam_certificate_work")).isZero();
        assertThat(count("attempt_result_release")).isOne();
    }

    @Test void conflictingPredecessorParksBothReleasesAndRecoveryKeepsPageProgress() {
        var exam = ordinary.get();
        var due = certificateDue();
        var publication = exam.publication();
        var predecessor = exam.predecessor();
        var retake = exam.retake();
        releaseFormalGrade(publication, predecessor);
        releaseFormalGrade(publication, retake);
        markCertificateAttemptUngraded(predecessor.attemptId());
        clock.at(due);

        double unavailable = certificateOutcomeCount("unavailable");
        double excluded = certificateOutcomeCount("excluded_ungraded");
        for (int pass = 0; pass < 3; pass++) {
            var first = certificates.runBatch(1, null);
            assertThat(first).isNotNull();
            var second = certificates.runBatch(1, first);
            assertThat(second).isNotNull().isNotEqualTo(first);
            assertThat(certificates.runBatch(1, second)).isNull();
        }
        assertThat(certificateOutcomeCount("excluded_ungraded")).isEqualTo(excluded + 2);
        assertThat(certificateOutcomeCount("unavailable")).isEqualTo(unavailable);
        assertThat(sql.queryForList("SELECT BIN_TO_UUID(blocked_attempt_id) FROM formal_exam_certificate_work", String.class))
                .containsExactly(predecessor.attemptId().toString(), predecessor.attemptId().toString());
        assertThat(count("formal_exam_certificates")).isZero();

        restoreCertificateAttemptGraded(predecessor.attemptId());
        certificates.runBatch(10, null);
        assertThat(sql.queryForList("SELECT BIN_TO_UUID(result_id) FROM formal_exam_certificates", String.class))
                .containsExactly(predecessor.id().toString());
        assertThat(count("formal_exam_certificate_work")).isZero();
    }

    @Test void certificateChecksSelectedPredecessorWhenGradedRetakeWakesIssuance() {
        var exam = ordinary.get();
        var due = certificateDue();
        var publication = exam.publication();
        var predecessor = exam.predecessor();
        var retake = exam.retake();
        releaseFormalGrade(publication, predecessor);
        releaseFormalGrade(publication, retake);
        assertThat(count("formal_exam_certificate_work")).isEqualTo(2);

        var event = new uk.gegc.quizmaker.features.result.application.FormalResultReleased(
                scheduledRelease.execute(retake.submissionId()).release());
        clock.at(due);
        assertThat(proof(exam.reference(), null)).get().extracting(it -> it.resultId()).isEqualTo(predecessor.id());
        var classificationReads = new AtomicInteger();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("SELECT l.lifecycle_version, l.activity_kind")
                    && classificationReads.incrementAndGet() == 2) {
                throw new SQLException("Synthetic selected result classification read failure");
            }
        };
        try {
            tx.executeWithoutResult(status -> applicationContext.publishEvent(event));
        } finally {
            observer().reset();
        }
        assertThat(classificationReads.get()).isEqualTo(2);
        assertThat(count("formal_exam_certificates")).isZero();
        assertThat(count("formal_exam_certificate_work")).isEqualTo(2);

        tx.executeWithoutResult(status -> applicationContext.publishEvent(event));
        certificates.runBatch(10, null);
        assertThat(sql.queryForList("SELECT BIN_TO_UUID(result_id) FROM formal_exam_certificates", String.class))
                .containsExactly(predecessor.id().toString());
        assertThat(count("formal_exam_certificate_work")).isZero();
    }

    private void markCertificateAttemptUngraded(UUID attemptId) {
        assertThat(sql.update("""
                UPDATE attempt_lifecycle_state SET activity_kind='UNGRADED' WHERE attempt_id=UUID_TO_BIN(?)
                """, attemptId.toString())).isOne();
    }

    private void restoreCertificateAttemptGraded(UUID attemptId) {
        assertThat(sql.update("""
                UPDATE attempt_lifecycle_state SET activity_kind='GRADED' WHERE attempt_id=UUID_TO_BIN(?)
                """, attemptId.toString())).isOne();
    }

    private void removeCertificateAttemptLifecycle(UUID attemptId) {
        // Only this connection in the disposable catalog represents incomplete restored evidence.
        sql.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
            try (var checks = connection.createStatement();
                 var remove = connection.prepareStatement("DELETE FROM attempt_lifecycle_state WHERE attempt_id=UUID_TO_BIN(?)")) {
                checks.execute("SET SESSION FOREIGN_KEY_CHECKS=0");
                try {
                    remove.setString(1, attemptId.toString());
                    assertThat(remove.executeUpdate()).isOne();
                } finally {
                    checks.execute("SET SESSION FOREIGN_KEY_CHECKS=1");
                }
            }
            return null;
        });
    }

    private double certificateOutcomeCount(String outcome) {
        return metrics.counter("quizmaker.certificate.issuance", "version", "1", "outcome", outcome).count();
    }

    @Test void certificateDateIsIndependentOfOfficialReleaseAndDoesNotExtendTheExam() {
        createOwnerAndQuiz();
        var participant = formalParticipant();
        var due = certificateDue();
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.LEARNER_CHOICE, 3600, false, due, false), false, 3);
        var command = assignmentCommand(publication, "certificate-date");
        authenticate(participant.name());
        var grade = gradeFormal(randomStarts().startFormalExam(command, true), 16);
        assertThat(examOpportunities.read(command.publication()).canContinue()).isTrue();
        assertThat(count("formal_exam_certificates")).isZero();
        var finalizeKey = UUID.randomUUID();
        var finalized = examOpportunities.finalizeOpportunity(command.publication(), finalizeKey);
        assertThat(finalized.closure()).isEqualTo(Closure.LEARNER);
        assertThat(examOpportunities.finalizeOpportunity(command.publication(), finalizeKey)).isEqualTo(finalized);
        assertThat(count("formal_exam_certificates")).isZero();

        releaseFormalGrade(publication, grade);
        assertThat(count("formal_exam_certificate_work")).isOne();
        assertThat(count("formal_exam_certificates")).isZero();
        denied(() -> starts.startFormalExam(assignmentCommand(publication, "late-certificate-start"), true), ENTRY_CLOSED);
        clock.at(due.minusNanos(1_000));
        certificates.runBatch(10, null);
        assertThat(count("formal_exam_certificates")).isZero();
        clock.at(due);
        certificates.runBatch(10, null);
        assertThat(count("formal_exam_certificates")).isOne();
        assertThat(count("formal_exam_certificate_work")).isZero();
    }

    @Test void authorizedManualResultPublicationAlsoIssuesOneCertificate() {
        createOwnerAndQuiz();
        var participant = formalParticipant();
        var revision = formalBooleanBank();
        var organization = new Scope(ScopeKind.ORGANIZATION, UUID.randomUUID());
        var roster = List.of(participant.id());
        var publication = publishFormalDraft(formalDraft(revision, roster, 1, 0, null, organization,
                new Capacity(null, null), false, new FormalExamPolicy.CertificateTerms(
                        FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 3600, false, null, false),
                ReleaseConfiguration.Trigger.MANUAL), roster);
        authenticate(participant.name());
        var grade = gradeFormal(randomStarts().startFormalExam(assignmentCommand(publication, "manual-certificate"), true), 16);
        clock.at(formalClose());
        var command = new uk.gegc.quizmaker.features.result.application.ManualResultReleaseService.Command(
                grade.submissionId(), grade.id(), UUID.randomUUID());
        assertThatThrownBy(() -> manualRelease.release(command))
                .isInstanceOfSatisfying(uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException.class,
                        error -> assertThat(error.reason().name()).isEqualTo("NOT_FOUND"));
        assertThat(count("formal_exam_certificates")).isZero();
        var snapshot = publication.captured().snapshot();
        sql.update("""
                INSERT INTO formal_manual_release_test_grant VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?))
                """, snapshot.id().toString(), ownerId.toString(), snapshot.scope().organizationId().toString());
        authenticate(username);
        var released = manualRelease.release(command);
        assertThat(manualRelease.release(command).replayed()).isTrue();
        assertThat(count("formal_exam_certificates")).isOne();
        assertThat(sql.queryForObject("SELECT BIN_TO_UUID(release_id) FROM formal_exam_certificates", String.class))
                .isEqualTo(released.release().id().toString());
        assertThat(count("formal_exam_certificate_work")).isZero();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void certificateIssuesAfterTechnicalRiskInvalidationInEitherReleaseOrder(boolean invalidationFirst) {
        var exam = manualRisk.get();
        var publication = exam.publication();
        var predecessor = exam.predecessor();
        var retake = exam.retake();
        assertThat(examOpportunities.read(exam.reference()).currentScoreBasisPoints()).isEqualTo(6_000);

        clock.at(formalClose());
        examSelection.projectVersion(new uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Version(
                UUID.randomUUID(), retake.id(), 2,
                uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Disposition.INVALID, null));
        var technical = new uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Version(
                UUID.randomUUID(), retake.id(), 3,
                uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Disposition.TECHNICALLY_INVALID, null);
        if (invalidationFirst) {
            examSelection.projectVersion(technical);
            assertThat(count("formal_exam_certificate_work")).isZero();
            assertThat(count("formal_exam_certificates")).isZero();
        }

        authenticate(username);
        var publish = new uk.gegc.quizmaker.features.result.application.ManualResultReleaseService.Command(
                predecessor.submissionId(), predecessor.id(), UUID.randomUUID());
        var released = manualRelease.release(publish).release();
        if (!invalidationFirst) {
            assertThat(count("formal_exam_certificates")).isZero();
            assertThat(count("formal_exam_certificate_work")).isZero();
            tx.executeWithoutResult(status -> {
                examSelection.projectVersion(technical);
                assertThat(count("formal_exam_certificate_work")).isOne();
                status.setRollbackOnly();
            });
            assertThat(count("formal_exam_certificate_work")).isZero();
            examSelection.projectVersion(technical);
            assertThat(sql.queryForList("SELECT BIN_TO_UUID(release_id) FROM formal_exam_certificate_work", String.class))
                    .containsExactly(released.id().toString());
        }
        assertThat(examSelection.projectVersion(technical)).isEqualTo(technical);
        assertThat(manualRelease.release(publish).replayed()).isTrue();
        certificates.runBatch(10, null);
        certificates.runBatch(10, null);
        assertThat(sql.queryForList("SELECT BIN_TO_UUID(result_id) FROM attempt_result_release", String.class))
                .containsExactly(predecessor.id().toString());
        assertThat(sql.queryForList("SELECT BIN_TO_UUID(release_id) FROM formal_exam_certificates", String.class))
                .containsExactly(released.id().toString());
        assertThat(sql.queryForList("SELECT BIN_TO_UUID(result_id) FROM formal_exam_certificates", String.class))
                .containsExactly(predecessor.id().toString());
        assertThat(count("formal_exam_certificate_work")).isZero();
    }

    @ParameterizedTest @ValueSource(strings = {
            "SELECT l.lifecycle_version, l.activity_kind", "INSERT INTO formal_exam_certificates"
    })
    void certificateFailureKeepsWorkAndCompetingRecoveryWorkersIssueOnce(String failedStatement) throws Exception {
        var exam = recovery.get();
        var publication = exam.publication();
        var grade = exam.grade();
        var faultReached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains(failedStatement)) {
                faultReached.set(true);
                throw new SQLException("Synthetic reached certificate worker failure");
            }
        };
        try {
            releaseFormalGrade(publication, grade);
        } finally {
            observer().reset();
        }
        assertThat(faultReached).isTrue();
        assertThat(count("attempt_result_release")).isOne();
        assertThat(count("formal_exam_certificates")).isZero();
        assertThat(count("formal_exam_certificate_work")).isOne();

        var insertReached = new CountDownLatch(1);
        var allowCommit = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            observer().afterSql = (statement, connection) -> {
                if (statement.contains("INSERT INTO formal_exam_certificates")) {
                    insertReached.countDown();
                    awaitAssignmentGate(allowCommit);
                }
            };
            var first = pool.submit(() -> certificates.runBatch(10, null));
            assertThat(insertReached.await(15, TimeUnit.SECONDS)).isTrue();
            var contender = pool.submit(() -> certificates.runBatch(10, null));
            awaitAssignmentLock("attempt_formal_assignment_allowance_guard", contender);
            assertThat(count("formal_exam_certificates")).isZero();
            allowCommit.countDown();
            first.get(20, TimeUnit.SECONDS);
            contender.get(20, TimeUnit.SECONDS);
        } finally {
            allowCommit.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
            observer().reset();
        }
        assertThat(count("formal_exam_certificates")).isOne();
        assertThat(count("formal_exam_certificate_work")).isZero();
        certificates.runBatch(10, null);
        assertThat(count("formal_exam_certificates")).isOne();
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void certificateProofWaitsForACompletedOrdinaryOrRiskRetakeToBeGradedAndPublished(boolean riskMode) {
        createOwnerAndQuiz();
        var participant = formalParticipant();
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.LEARNER_CHOICE, 7200, riskMode, null, false), riskMode, 3);
        var command = assignmentCommand(publication, "pending-predecessor");
        authenticate(participant.name());
        var predecessor = gradeFormal(randomStarts().startFormalExam(command, true), 16);
        var retake = assignmentCommand(publication, "pending-retake");
        if (riskMode) {
            var offer = examOpportunities.offerRisk(command.publication()).riskOffer();
            retake = new AttemptStartService.AssignmentCommand(retake.version(), retake.publication(), retake.key(), offer.id());
        }
        var submission = submitFormal(randomStarts().startFormalExam(retake, true), 0);
        releaseFormalGrade(publication, predecessor);
        assertThat(count("formal_exam_certificates")).isZero();
        assertThat(proof(command.publication(), null)).isEmpty();
        assertThat(proof(command.publication(), null)).isEmpty();
        var next = gradeSubmission(submission);
        assertThat(proof(command.publication(), null)).isEmpty();
        releaseFormalGrade(publication, next);
        var resultingProof = proof(command.publication(), null);
        assertThat(count("formal_exam_certificates")).isEqualTo(riskMode ? 0 : 1);
        if (riskMode) assertThat(resultingProof).isEmpty();
        else {
            assertThat(resultingProof).get().extracting(it -> it.resultId()).isEqualTo(predecessor.id());
            assertThat(sql.queryForObject("SELECT BIN_TO_UUID(result_id) FROM formal_exam_certificates", String.class))
                    .isEqualTo(predecessor.id().toString());
        }
    }

    @Test
    void certificateProofRestoresThePredecessorAfterCommittedAndReplayedTechnicalCancellation() {
        createOwnerAndQuiz();
        var participant = formalParticipant();
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.LEARNER_CHOICE, 7200, true, null, false), true, 3);
        grant(ownerId, "ATTEMPT_EMERGENCY_CANCEL");
        var command = assignmentCommand(publication, "cancel-predecessor");
        authenticate(participant.name());
        var predecessor = gradeFormal(randomStarts().startFormalExam(command, true), 16);
        var offer = examOpportunities.offerRisk(command.publication()).riskOffer();
        var risk = new AttemptStartService.AssignmentCommand(1, command.publication(), CommandReceipt.Key.from("cancel-risk"), offer.id());
        var attempt = randomStarts().startFormalExam(risk, true);
        releaseFormalGrade(publication, predecessor);
        assertThat(proof(command.publication(), null)).isEmpty();
        var cancel = stopCommand(publication, AssignmentStop.Operation.CANCEL_ONE, attempt.attemptId());
        var cancelled = asAssignmentOperator(cancel);
        assertThat(asAssignmentOperator(cancel)).isEqualTo(cancelled);
        authenticate(participant.name());
        var restored = proof(command.publication(), null).orElseThrow();
        assertThat(restored.resultId()).isEqualTo(predecessor.id());
        assertThat(proof(command.publication(), null)).contains(restored);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void certificateProofSerializesWithConcurrentCorrectionAndTechnicalInvalidation(boolean proofFirst) throws Exception {
        var exam = concurrentRisk.get();
        var participant = exam.participant();
        var publication = exam.publication();
        var reference = exam.reference();
        var predecessor = exam.predecessor();
        var risk = exam.retake();
        retainExamFromBeforeApprovalStartGate(reference);
        releaseFormalGrade(publication, predecessor);
        releaseFormalGrade(publication, risk);
        var initial = new uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.Approval(risk.id(), 1);
        assertThat(proof(reference, initial)).isPresent();
        var correction = new uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Version(UUID.randomUUID(), predecessor.id(), 2,
                uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Disposition.RELEASED, 8500);
        var invalidation = new uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Version(UUID.randomUUID(), risk.id(), 2,
                uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Disposition.TECHNICALLY_INVALID, null);
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(3);
        try {
            Future<Optional<uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.Proof>> issuer;
            Future<?> invalidator;
            if (proofFirst) {
                issuer = pool.submit(() -> {
                    authenticate(participant.name());
                    try {
                        return tx.execute(status -> {
                            var candidate = proof(reference, initial);
                            reached.countDown();
                            awaitProofGate(release);
                            return candidate;
                        });
                    } finally { SecurityContextHolder.clearContext(); }
                });
                assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
                invalidator = pool.submit(() -> examSelection.projectVersion(invalidation));
                awaitAssignmentLock("result_selection_scope", invalidator);
            } else {
                invalidator = pool.submit(() -> tx.execute(status -> {
                    examSelection.projectVersion(invalidation);
                    reached.countDown();
                    awaitProofGate(release);
                    return null;
                }));
                assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
                issuer = pool.submit(() -> {
                    authenticate(participant.name());
                    try { return proof(reference, initial); }
                    finally { SecurityContextHolder.clearContext(); }
                });
                awaitAssignmentLock("result_selection_scope", issuer);
            }
            var correcting = pool.submit(() -> examSelection.projectVersion(correction));
            awaitAssignmentLocks("result_selection_scope", List.of(proofFirst ? invalidator : issuer, correcting));
            release.countDown();
            var observed = issuer.get(20, TimeUnit.SECONDS);
            if (proofFirst) assertThat(observed.orElseThrow().resultId()).isEqualTo(risk.id());
            else assertThat(observed).isEmpty();
            invalidator.get(20, TimeUnit.SECONDS);
            correcting.get(20, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(proof(reference, initial)).isEmpty();
        var approval = new uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.Approval(predecessor.id(), 2);
        var restored = proof(reference, approval).orElseThrow();
        assertThat(restored.resultId()).isEqualTo(predecessor.id());
        assertThat(restored.resultVersion()).isEqualTo(2);
        examSelection.projectVersion(invalidation);
        examSelection.projectVersion(correction);
        assertThat(proof(reference, approval)).contains(restored);
    }

    private static void awaitProofGate(CountDownLatch gate) {
        try {
            awaitAssignmentGate(gate);
        } catch (SQLException failure) {
            throw new AssertionError("Could not release the proof transaction", failure);
        }
    }

    @Test void certificateProofRequiresCurrentApprovalAndOfficialReleaseEvenWithAnEarlyScore() {
        createOwnerAndQuiz();
        var participant = formalParticipant();
        var notBefore = formalClose().plusSeconds(60);
        var terms = new FormalExamPolicy.CertificateTerms(FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS,
                3600, false, notBefore, false);
        var publication = certificateExam(participant, terms, true, 1);
        var command = assignmentCommand(publication, "proof-first");
        authenticate(participant.name());
        var start = randomStarts().startFormalExam(command, true);
        retainExamFromBeforeApprovalStartGate(command.publication());
        var replay = randomStarts().startFormalExam(command, true);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.attemptId()).isEqualTo(start.attemptId());
        var grade = gradeFormal(start, 16);
        var approved = new uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.Approval(grade.id(), 1);
        var progress = examOpportunities.read(command.publication());
        assertThat(progress.finalizedAt()).isNull();
        assertThat(progress.currentScoreBasisPoints()).isEqualTo(8000);
        assertThat(proof(command.publication(), approved)).isEmpty();
        releaseFormalGrade(publication, grade);
        assertThat(count("formal_exam_certificates")).isZero();
        assertThat(proof(command.publication(), approved)).isEmpty();
        examSelection.projectVersion(new uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Version(
                UUID.randomUUID(), grade.id(), 2, uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Disposition.RELEASED, 8500));
        clock.at(notBefore);
        certificates.runBatch(10, null);
        assertThat(count("formal_exam_certificates")).isZero();
        assertThat(proof(command.publication(), approved)).isEmpty();
        var matching = new uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.Approval(grade.id(), 2);
        var ready = proof(command.publication(), matching).orElseThrow();
        assertThat(ready.finalizedAt()).isEqualTo(StartClock.INITIAL);
        assertThat(examOpportunities.read(command.publication()).finalizedAt()).isEqualTo(ready.finalizedAt());
        assertThat(ready.resultId()).isEqualTo(grade.id());
        assertThat(ready.resultVersion()).isEqualTo(2);
        assertThat(ready.releaseVersion()).isEqualTo(1);
        assertThat(proof(command.publication(), matching)).contains(ready);
    }
}
