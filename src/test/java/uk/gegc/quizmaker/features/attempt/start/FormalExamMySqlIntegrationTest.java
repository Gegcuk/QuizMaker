package uk.gegc.quizmaker.features.attempt.start;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.SQLException;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Scope;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentStop;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy;
import uk.gegc.quizmaker.features.attempt.api.FormalExamOpportunityController;
import uk.gegc.quizmaker.features.attempt.api.FormalExamStartController;
import uk.gegc.quizmaker.features.attempt.api.PublicPracticeStartErrorHandler;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.repository.FormalExamOpportunityRepository.Closure;
import uk.gegc.quizmaker.features.result.application.ScheduledResultReleaseService;
import uk.gegc.quizmaker.features.result.application.ReleaseConfigurationService.Publication;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration.ScheduleInput;
import uk.gegc.quizmaker.features.result.infra.release.ReleaseConfigurationFormat;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcReleaseConfigurationRepository;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.*;

/** Real exam attempts, releases, certificates and participant disclosure. */
class FormalExamMySqlIntegrationTest extends AttemptStartFixture {
    @BeforeEach void prepareQuiz() { createOwnerAndQuiz(); }

    @Test
    void formalRetakesCertifyOnlyTheBestValidReleasedGrade() {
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
        var participant = formalParticipant();
        var due = formalClose().plusSeconds(60);
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 3600, false, due, false), earlyScore, 1);
        var command = assignmentCommand(publication, "certificate-release-evidence");
        authenticate(participant.name());
        var grade = gradeFormal(randomStarts().startFormalExam(command, true), 16);
        if (earlyScore) {
            assertThat(examOpportunities.read(command.publication()).currentScoreBasisPoints()).isEqualTo(8000);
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
        var participant = formalParticipant();
        var due = formalClose().plusSeconds(60);
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 3600, false, due, false), true, 1);
        var command = assignmentCommand(publication, "certificate-schedule-integrity");
        authenticate(participant.name());
        var grade = gradeFormal(randomStarts().startFormalExam(command, true), 16);
        assertThat(examOpportunities.read(command.publication()).currentScoreBasisPoints()).isEqualTo(8000);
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
        var participant = formalParticipant();
        var due = formalClose().plusSeconds(60);
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 3600, false, due, false), true, 1);
        var command = assignmentCommand(publication, "certificate-release-replay");
        authenticate(participant.name());
        var grade = gradeFormal(randomStarts().startFormalExam(command, true), 16);
        assertThat(examOpportunities.read(command.publication()).currentScoreBasisPoints()).isEqualTo(8000);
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
        var participant = formalParticipant();
        var due = formalClose().plusSeconds(60);
        var revision = formalBooleanBank();
        var valid = certificateExam(revision, participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 3600, false, null, false), false, 1);
        var disputed = certificateExam(revision, participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 3600, false, due, false), false, 1);
        authenticate(participant.name());
        var validGrade = gradeFormal(randomStarts().startFormalExam(assignmentCommand(valid, "valid-certificate"), true), 16);
        var disputedGrade = gradeFormal(randomStarts().startFormalExam(
                assignmentCommand(disputed, "disputed-certificate"), true), 16);
        releaseFormalGrade(valid, validGrade);
        releaseFormalGrade(disputed, disputedGrade);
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
        var participant = formalParticipant();
        var due = formalClose().plusSeconds(60);
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.LEARNER_CHOICE, 7200, false, due, false), false, 3);
        authenticate(participant.name());
        var predecessor = gradeFormal(randomStarts().startFormalExam(
                assignmentCommand(publication, "certificate-conflicting-predecessor"), true), 16);
        var retake = gradeFormal(randomStarts().startFormalExam(
                assignmentCommand(publication, "certificate-after-conflicting-predecessor"), true), 12);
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
        var participant = formalParticipant();
        var due = formalClose().plusSeconds(60);
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.LEARNER_CHOICE, 7200, false, due, false), false, 3);
        var first = assignmentCommand(publication, "certificate-selected-predecessor");
        authenticate(participant.name());
        var predecessor = gradeFormal(randomStarts().startFormalExam(first, true), 16);
        var retake = gradeFormal(randomStarts().startFormalExam(
                assignmentCommand(publication, "certificate-graded-retake"), true), 12);
        releaseFormalGrade(publication, predecessor);
        releaseFormalGrade(publication, retake);
        assertThat(count("formal_exam_certificate_work")).isEqualTo(2);

        var event = new uk.gegc.quizmaker.features.result.application.FormalResultReleased(
                scheduledRelease.execute(retake.submissionId()).release());
        clock.at(due);
        assertThat(proof(first.publication(), null)).get().extracting(it -> it.resultId()).isEqualTo(predecessor.id());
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
        var participant = formalParticipant();
        var due = formalClose().plusSeconds(60);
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
        assertThat(examOpportunities.read(initial.publication()).currentScoreBasisPoints()).isEqualTo(6_000);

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
        var participant = formalParticipant();
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 3600, false, null, false), false, 1);
        authenticate(participant.name());
        var grade = gradeFormal(randomStarts().startFormalExam(assignmentCommand(publication, "recover-certificate"), true), 16);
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
    void automaticExamSuccessClosesAllStartsRegardlessOfEarlyScoreVisibility(boolean early) {
        var participant = formalParticipant();
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 7200, false, null, false), early, 3);
        var command = assignmentCommand(publication, "automatic-success");
        authenticate(participant.name());
        var grade = gradeFormal(randomStarts().startFormalExam(command, true), 16);
        // Check the start before any opportunity read can persist the derived closure.
        denied(() -> starts.startFormalExam(assignmentCommand(publication, "after-success"), true), ENTRY_CLOSED);
        var progress = examOpportunities.read(command.publication());
        assertThat(progress.closure()).isNull();
        assertThat(progress.finalizedAt()).isNull();
        assertThat(progress.currentScoreBasisPoints()).isEqualTo(early ? 8000 : null);
        assertThat(progress.canContinue()).isNull();
        assertThat(proof(command.publication(), null)).isEmpty();
        assertThat(count("attempt_assignment_start_binding")).isOne();
        releaseFormalGrade(publication, grade);
        var released = examOpportunities.read(command.publication());
        assertThat(released.closure()).isEqualTo(Closure.SUCCESS);
        assertThat(released.finalizedAt()).isEqualTo(StartClock.INITIAL);
        assertThat(released.canContinue()).isFalse();
        assertThat(proof(command.publication(), null)).isPresent();
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void automaticExamStartCannotRaceWithAPassingGrade(boolean riskRetake) throws Exception {
        var participant = formalParticipant();
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.AUTOMATIC_SUCCESS, 7200, riskRetake, null, false), true, 3);
        authenticate(participant.name());
        var first = assignmentCommand(publication, "grading-race-first");
        var submission = submitFormal(randomStarts().startFormalExam(first, true), 16);
        var retry = assignmentCommand(publication, "grading-race-retry");
        denied(() -> starts.startFormalExam(retry, true), ELIGIBILITY_UNAVAILABLE);

        var gradeSnapshotRead = new CountDownLatch(1);
        var gradeCommitted = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        try {
            observer().afterSql = (statement, connection) -> {
                if (statement.contains("projected_scope") && statement.contains("officially_released")) {
                    gradeSnapshotRead.countDown();
                    awaitAssignmentGate(gradeCommitted);
                }
            };
            var contender = pool.submit(() -> {
                authenticate(participant.name());
                try {
                    denied(() -> starts.startFormalExam(retry, true), riskRetake ? ELIGIBILITY_UNAVAILABLE : ENTRY_CLOSED);
                } finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(gradeSnapshotRead.await(15, TimeUnit.SECONDS)).isTrue();
            grades.finalizeSubmission(submission);
            gradeCommitted.countDown();
            contender.get(20, TimeUnit.SECONDS);
        } finally {
            gradeCommitted.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
            observer().reset();
        }
        denied(() -> starts.startFormalExam(retry, true), ENTRY_CLOSED);
        assertThat(count("attempt_assignment_start_binding")).isOne();
    }

    @ParameterizedTest @CsvSource({"AUTOMATIC_SUCCESS,1,SUCCESS", "AUTOMATIC_SUCCESS,3,SUCCESS", "LEARNER_CHOICE,1,EXHAUSTED"})
    void formalOpportunityHttpWaitsForOfficialPassFailDisclosure(FormalExamPolicy.CompletionMode mode,
            int limit, Closure passingClosure) throws Exception {
        var passing = formalParticipant();
        var failing = formalParticipant();
        var roster = List.of(passing.id(), failing.id());
        var publication = publishFormalDraft(formalDraft(formalBooleanBank(), roster, limit, 0, null, personal(),
                new Capacity(null, null), false, new FormalExamPolicy.CertificateTerms(mode, 7200, false, null, false)), roster);
        var command = assignmentCommand(publication, "disclosure-first");
        authenticate(passing.name());
        var pass = gradeFormal(randomStarts().startFormalExam(command, true), 16);
        authenticate(failing.name());
        var fail = gradeFormal(randomStarts().startFormalExam(command, true), 12);
        var mvc = formalOpportunityMvc();

        var reference = command.publication();
        var beforeRelease = readFormalOpportunity(mvc, reference, passing);
        assertThat(beforeRelease).isEqualTo(readFormalOpportunity(mvc, reference, failing));
        assertThat(beforeRelease.has("currentScoreBasisPoints")).isFalse();
        assertThat(beforeRelease.has("closure")).isFalse();
        assertThat(beforeRelease.has("finalizedAt")).isFalse();
        assertThat(beforeRelease.path("remainingAttempts").asInt()).isEqualTo(limit - 1);
        if (limit == 1) assertThat(beforeRelease.path("canContinue").asText()).isEqualTo("false");
        else assertThat(beforeRelease.has("canContinue")).isFalse();
        if (mode == FormalExamPolicy.CompletionMode.LEARNER_CHOICE) assertThat(beforeRelease.has("canFinalize")).isFalse();
        else assertThat(beforeRelease.path("canFinalize").asText()).isEqualTo("false");
        assertThat(sql.queryForObject("""
                SELECT finalization_reason FROM formal_exam_opportunities
                WHERE assignment_id=UUID_TO_BIN(?) AND participant_id=UUID_TO_BIN(?)
                """, String.class, reference.assignmentId().toString(), passing.id().toString())).isEqualTo(passingClosure.name());

        clock.at(formalClose());
        assertThat(readFormalOpportunity(mvc, reference, passing)).isEqualTo(readFormalOpportunity(mvc, reference, failing));
        assertThat(count("attempt_result_release")).isZero();
        releaseFormalGrade(publication, pass);
        releaseFormalGrade(publication, fail);
        var passed = readFormalOpportunity(mvc, reference, passing);
        assertThat(passed.path("closure").asText()).isEqualTo(passingClosure.name());
        assertThat(passed.has("finalizedAt")).isTrue();
        assertThat(passed.path("currentScoreBasisPoints").asInt()).isEqualTo(8000);
        var failed = readFormalOpportunity(mvc, reference, failing);
        assertThat(failed.path("closure").asText()).isEqualTo(Closure.WINDOW_CLOSED.name());
        assertThat(failed.path("currentScoreBasisPoints").asInt()).isEqualTo(6000);
    }

    @Test void formalFinalizeHttpConcealsUnreleasedPassFailWhenAttemptsAreExhausted() throws Exception {
        var passing = formalParticipant();
        var failing = formalParticipant();
        var roster = List.of(passing.id(), failing.id());
        var terms = new FormalExamPolicy.CertificateTerms(FormalExamPolicy.CompletionMode.LEARNER_CHOICE, 7200, false, null, false);
        var publication = publishFormalDraft(formalDraft(formalBooleanBank(), roster, 2, 0, null, personal(),
                new Capacity(null, null), false, terms), roster);
        var first = assignmentCommand(publication, "finalize-disclosure-first");
        var second = assignmentCommand(publication, "finalize-disclosure-second");
        authenticate(passing.name());
        gradeFormal(randomStarts().startFormalExam(first, true), 12);
        gradeFormal(randomStarts().startFormalExam(second, true), 16);
        authenticate(failing.name());
        gradeFormal(randomStarts().startFormalExam(first, true), 12);
        gradeFormal(randomStarts().startFormalExam(second, true), 12);

        var mvc = formalOpportunityMvc();
        var reference = first.publication();
        var progress = readFormalOpportunity(mvc, reference, passing);
        assertThat(progress).isEqualTo(readFormalOpportunity(mvc, reference, failing));
        assertThat(progress.path("remainingAttempts").asInt()).isZero();
        assertThat(progress.has("canFinalize")).isFalse();
        String finality = """
                SELECT BIN_TO_UUID(participant_id) participant_id, finalized_at, finalization_reason, BIN_TO_UUID(finalize_key) finalize_key
                FROM formal_exam_opportunities WHERE assignment_id=UUID_TO_BIN(?) ORDER BY participant_id
                """;
        String assignment = reference.assignmentId().toString();
        var before = sql.queryForList(finality, assignment);
        assertThat(before).hasSize(2).anySatisfy(row -> {
            assertThat(row).containsEntry("participant_id", passing.id().toString())
                    .containsEntry("finalization_reason", "EXHAUSTED").containsEntry("finalize_key", null);
            assertThat(row.get("finalized_at")).isNotNull();
        }).anySatisfy(row -> assertThat(row).containsEntry("participant_id", failing.id().toString())
                .containsEntry("finalization_reason", null).containsEntry("finalized_at", null).containsEntry("finalize_key", null));

        var passingKey = UUID.randomUUID();
        var failingKey = UUID.randomUUID();
        var conflict = formalFinalizeConflict(mvc, reference, passing, passingKey);
        assertThat(formalFinalizeConflict(mvc, reference, failing, failingKey)).isEqualTo(conflict);
        assertThat(formalFinalizeConflict(mvc, reference, passing, passingKey)).isEqualTo(conflict);
        assertThat(formalFinalizeConflict(mvc, reference, failing, failingKey)).isEqualTo(conflict);
        assertThat(sql.queryForList(finality, assignment)).isEqualTo(before);
        assertThat(count("attempt_result_release")).isZero();
    }

    @Test void formalFinalizeHttpReplaysConfirmedCommandBeforeDisclosure() throws Exception {
        var participant = formalParticipant();
        var terms = new FormalExamPolicy.CertificateTerms(FormalExamPolicy.CompletionMode.LEARNER_CHOICE, 7200, false, null, false);
        var publication = certificateExam(participant, terms, false, 2);
        var command = assignmentCommand(publication, "finalize-replay-first");
        authenticate(participant.name());
        gradeFormal(randomStarts().startFormalExam(command, true), 16);

        var mvc = formalOpportunityMvc();
        var reference = command.publication();
        var key = UUID.randomUUID();
        var confirmed = JSON.readTree(postFormalFinalize(mvc, reference, participant, key).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(confirmed.path("closure").asText()).isEqualTo("LEARNER");
        assertThat(confirmed.path("remainingAttempts").asInt()).isOne();
        assertThat(confirmed.has("currentScoreBasisPoints")).isFalse();

        clock.at(StartClock.INITIAL.plusSeconds(terms.windowSeconds()));
        var replay = JSON.readTree(postFormalFinalize(mvc, reference, participant, key).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(replay).isEqualTo(confirmed);
        formalFinalizeConflict(mvc, reference, participant, UUID.randomUUID());
        assertThat(sql.queryForObject("""
                SELECT BIN_TO_UUID(finalize_key) FROM formal_exam_opportunities
                WHERE assignment_id=UUID_TO_BIN(?) AND participant_id=UUID_TO_BIN(?)
                """, String.class, reference.assignmentId().toString(), participant.id().toString())).isEqualTo(key.toString());
        assertThat(count("attempt_result_release")).isZero();
    }

    private MockMvc formalOpportunityMvc() {
        return MockMvcBuilders.standaloneSetup(new FormalExamOpportunityController(examOpportunities))
                .setControllerAdvice(new PublicPracticeStartErrorHandler()).build();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void formalRiskOfferHttpRequiresAnExamThatSupportsFreshStarts(boolean approvalRequired) throws Exception {
        var participant = formalParticipant();
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.LEARNER_CHOICE, 7200, true, null, false), true, 3);
        var key = UUID.randomUUID().toString();
        var command = assignmentCommand(publication, key);
        var reference = command.publication();
        var service = randomStarts();
        authenticate(participant.name());
        var original = service.startFormalExam(command, true);
        gradeFormal(original, 16);
        if (approvalRequired) retainExamFromBeforeApprovalStartGate(reference);

        var env = new org.springframework.mock.env.MockEnvironment().withProperty("quizmaker.attempt-expiry.enabled", "true");
        for (var name : List.of("formal-exam-start", "formal-exam-results", "flat-delivery", "participant-view",
                "navigation-commands", "response-acceptance", "submission")) {
            env.setProperty("quizmaker.attempts." + name + "-enabled", "true");
        }
        var mvc = MockMvcBuilders.standaloneSetup(new FormalExamOpportunityController(examOpportunities),
                        new FormalExamStartController(service, env))
                .setControllerAdvice(new PublicPracticeStartErrorHandler()).build();
        var payload = JSON.createObjectNode().put("publicationId", reference.snapshotId().toString())
                .put("publicationNumber", reference.assignmentVersion());
        String start = "/api/v2/attempts/assignments/{assignmentId}/formal";
        var replay = mvc.perform(post(start, reference.assignmentId()).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(payload.toString()))
                .andExpect(status().isOk()).andReturn().getResponse();
        var replayBody = JSON.readTree(replay.getContentAsString());
        assertThat(replayBody.path("replayed").asBoolean()).isTrue();
        assertThat(replayBody.path("attemptId").asText()).isEqualTo(original.attemptId().toString());
        assertThat(readFormalOpportunity(mvc, reference, participant).path("canContinue").asBoolean(true))
                .isEqualTo(!approvalRequired);

        var offer = mvc.perform(post(start + "/opportunity/risk-offers", reference.assignmentId())
                .contentType(MediaType.APPLICATION_JSON).content(payload.toString()));
        if (approvalRequired) {
            offer.andExpect(status().isUnprocessableEntity())
                    .andExpect(MockMvcResultMatchers.jsonPath("$.code").value("START_UNSUPPORTED_CAPABILITY"));
            assertThat(count("formal_exam_risk_offers")).isZero();
            assertThat(count("attempt_assignment_start_binding")).isOne();
        } else {
            var accepted = offer.andExpect(status().isOk()).andReturn().getResponse();
            var offerId = JSON.readTree(accepted.getContentAsString()).path("riskOffer").path("id").asText();
            assertThat(offerId).isNotBlank();
            assertThat(count("formal_exam_risk_offers")).isOne();
            payload.put("riskOfferId", offerId);
            mvc.perform(post(start, reference.assignmentId()).header("Idempotency-Key", UUID.randomUUID().toString())
                            .contentType(MediaType.APPLICATION_JSON).content(payload.toString()))
                    .andExpect(status().isOk());
            assertThat(count("attempt_assignment_start_binding")).isEqualTo(2);
        }
    }

    private static ResultActions postFormalFinalize(MockMvc mvc, Reference reference, AssignmentParticipant participant, UUID key)
            throws Exception {
        authenticate(participant.name());
        var payload = JSON.createObjectNode().put("publicationId", reference.snapshotId().toString())
                .put("publicationNumber", reference.assignmentVersion());
        return mvc.perform(post("/api/v2/attempts/assignments/{assignmentId}/formal/opportunity/finalize", reference.assignmentId())
                .header("Idempotency-Key", key.toString()).contentType(MediaType.APPLICATION_JSON).content(payload.toString()));
    }

    private static JsonNode formalFinalizeConflict(MockMvc mvc, Reference reference, AssignmentParticipant participant, UUID key)
            throws Exception {
        var response = postFormalFinalize(mvc, reference, participant, key).andExpect(status().isConflict())
                .andExpect(MockMvcResultMatchers.content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andReturn().getResponse();
        var problem = (ObjectNode) JSON.readTree(response.getContentAsString());
        assertThat(problem.path("code").asText()).isEqualTo("START_CONFLICT");
        assertThat(problem.remove("timestamp")).isNotNull();
        return problem;
    }

    private static JsonNode readFormalOpportunity(MockMvc mvc, Reference reference, AssignmentParticipant participant) throws Exception {
        authenticate(participant.name());
        var response = mvc.perform(get("/api/v2/attempts/assignments/{assignmentId}/formal/opportunity", reference.assignmentId())
                        .param("publicationId", reference.snapshotId().toString())
                        .param("publicationNumber", Integer.toString(reference.assignmentVersion())))
                .andExpect(status().isOk()).andReturn().getResponse();
        return JSON.readTree(response.getContentAsString());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void certificateProofWaitsForACompletedOrdinaryOrRiskRetakeToBeGradedAndPublished(boolean riskMode) {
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
        var next = grades.finalizeSubmission(submission);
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

    @Test
    void firstFormalReadBatchesSqlAcrossMultipleReleasedResults(TestReporter reporter) {
        var single = formalParticipant();
        var multiple = formalParticipant();
        var roster = List.of(single.id(), multiple.id());
        var publication = publishFormalDraft(formalDraft(formalBooleanBank(), roster, 4, 0, null, personal(),
                new Capacity(null, null), null, new FormalExamPolicy.CertificateTerms(
                        FormalExamPolicy.CompletionMode.LEARNER_CHOICE, 7200, false, null, false)), roster);
        var results = new ArrayList<uk.gegc.quizmaker.features.result.domain.model.AutomaticResult>();
        var reference = assignmentCommand(publication, "count-one").publication();
        authenticate(single.name());
        results.add(gradeFormal(randomStarts().startFormalExam(assignmentCommand(publication, "count-one"), true), 12));
        authenticate(multiple.name());
        for (int attempt = 0; attempt < 4; attempt++) {
            results.add(gradeFormal(randomStarts().startFormalExam(assignmentCommand(publication, "count-" + attempt), true), 12));
        }
        // Keep the first participant read cold even though release now wakes a background issuer.
        var attemptedIssuance = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("JOIN formal_exam_certificate_work")) {
                attemptedIssuance.set(true);
                throw new SQLException("Synthetic issuer outage during release");
            }
        };
        try {
            results.forEach(grade -> releaseFormalGrade(publication, grade));
        } finally {
            observer().reset();
        }
        assertThat(attemptedIssuance).isTrue();
        assertThat(count("result_selection_entry")).isZero();
        authenticate(single.name());
        long one = opportunitySelectCount(reference);
        long oneReplay = opportunitySelectCount(reference);
        authenticate(multiple.name());
        long four = opportunitySelectCount(reference);
        long fourReplay = opportunitySelectCount(reference);
        reporter.publishEntry(Map.of("oneCold", Long.toString(one), "fourCold", Long.toString(four),
                "oneWarm", Long.toString(oneReplay), "fourWarm", Long.toString(fourReplay)));
        assertThat(four).isEqualTo(one);
        assertThat(fourReplay).isEqualTo(oneReplay);
        assertThat(count("result_selection_entry")).isEqualTo(5);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void certificateProofSerializesWithConcurrentCorrectionAndTechnicalInvalidation(boolean proofFirst) throws Exception {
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

    private long opportunitySelectCount(Reference reference) {
        return tx.execute(status -> {
            long before = mysqlSelects();
            assertThat(examOpportunities.read(reference).currentScoreBasisPoints()).isEqualTo(6000);
            return mysqlSelects() - before;
        });
    }

    private long mysqlSelects() {
        return sql.queryForObject("SHOW SESSION STATUS LIKE 'Com_select'", (row, n) -> row.getLong(2));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void formalEarlyScoreIsAnExplicitOptInEvenWithoutCertificates(boolean early) {
        var participant = formalParticipant();
        var publication = publishFormalDraft(formalDraft(formalBooleanBank(), List.of(participant.id()), 1, 0,
                null, personal(), new Capacity(null, null), early ? Boolean.TRUE : null, null), List.of(participant.id()));
        var command = assignmentCommand(publication, "early-score");
        authenticate(participant.name());
        var grade = gradeFormal(randomStarts().startFormalExam(command, true), 16);
        var before = examOpportunities.read(command.publication());
        assertThat(before.currentScoreBasisPoints()).isEqualTo(early ? 8000 : null);
        assertThat(count("attempt_result_release")).isZero();
        assertThat(count("formal_exam_early_scores")).isEqualTo(early ? 1 : 0);
        assertThat(examOpportunities.read(command.publication()).currentScoreBasisPoints()).isEqualTo(before.currentScoreBasisPoints());
        assertThat(count("formal_exam_early_scores")).isEqualTo(early ? 1 : 0);
        assertThatThrownBy(() -> examSelection.projectReleased(grade.id())).isInstanceOfSatisfying(
                uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Failure.class,
                failure -> assertThat(failure.reason()).isEqualTo(uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Reason.NOT_READY));
        var foreign = formalParticipant();
        authenticate(foreign.name());
        denied(() -> examOpportunities.read(command.publication()), ACCESS_DENIED);
        authenticate(participant.name());
        releaseFormalGrade(publication, grade);
        assertThat(examOpportunities.read(command.publication()).currentScoreBasisPoints()).isEqualTo(8000);
    }

    @Test void realCertificateRetakesKeepTheComparableFormAndRestoreOnlyTheCurrentRiskPredecessor() {
        var participant = formalParticipant();
        var terms = new FormalExamPolicy.CertificateTerms(FormalExamPolicy.CompletionMode.LEARNER_CHOICE, 7200, true, null, false);
        var publication = certificateExam(participant, terms, true, 4);
        var command = assignmentCommand(publication, "certificate-first");
        authenticate(participant.name());
        var first = randomStarts().startFormalExam(command, true);
        // Cross-check the fixture's navigation shortcut against all twenty actual deliveries.
        var predecessor = grades.finalizeSubmission(submitAnswers(first, 16, true));
        clock.at(clock.instant().plusSeconds(30));
        var normal = randomStarts().startFormalExam(assignmentCommand(publication, "certificate-normal"), true);
        assertThat(sourceOccurrences(normal.formId())).containsExactlyElementsOf(sourceOccurrences(first.formId()));
        gradeFormal(normal, 12);
        var offered = examOpportunities.offerRisk(command.publication());
        assertThat(offered.currentScoreBasisPoints()).isEqualTo(8000);
        assertThat(offered.closesAt()).isEqualTo(StartClock.INITIAL.plusSeconds(7200));
        var risk = new AttemptStartService.AssignmentCommand(1, command.publication(),
                CommandReceipt.Key.from("certificate-risk"), offered.riskOffer().id());
        var riskStart = randomStarts().startFormalExam(risk, true);
        assertThat(timingRow(riskStart.attemptId()).effectiveDeadline()).isEqualTo(offered.riskOffer().deadline());
        assertThat(randomStarts().startFormalExam(risk, true).replayed()).isTrue();
        assertThat(count("result_selection_risk")).isOne();
        var riskGrade = gradeFormal(riskStart, 12);
        assertThat(examOpportunities.read(command.publication()).currentScoreBasisPoints()).isEqualTo(6000);
        releaseFormalGrade(publication, predecessor);
        releaseFormalGrade(publication, riskGrade);
        var invalidation = new uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Version(
                UUID.randomUUID(), riskGrade.id(), 2,
                uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Disposition.TECHNICALLY_INVALID, null);
        examSelection.projectVersion(invalidation);
        examSelection.projectVersion(new uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Version(
                UUID.randomUUID(), predecessor.id(), 2,
                uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Disposition.RELEASED, 8200));
        examSelection.projectVersion(invalidation);
        assertThat(examOpportunities.read(command.publication()).currentScoreBasisPoints()).isEqualTo(8200);
        assertThat(count("attempt_assignment_start_binding")).isEqualTo(3);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void certificateFinalizeAndStartSerializeOnTheRealAllowanceGuard(boolean finalizeFirst) throws Exception {
        var participant = formalParticipant();
        var terms = new FormalExamPolicy.CertificateTerms(FormalExamPolicy.CompletionMode.LEARNER_CHOICE, 7200, false, null, false);
        var publication = certificateExam(participant, terms, false, 3);
        var first = assignmentCommand(publication, "race-first");
        finishFormal(participant, asEntrant(randomStarts(), participant, first), "race-submit");
        var next = assignmentCommand(publication, "race-next");
        var key = UUID.randomUUID();
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var expected = finalizeFirst ? "UPDATE formal_exam_opportunities" : "INSERT INTO attempt_assignment_start_binding";
        var pool = Executors.newFixedThreadPool(2);
        try {
            observer().afterSql = (statement, connection) -> {
                if (statement.contains(expected)) {
                    reached.countDown();
                    awaitAssignmentGate(release);
                }
            };
            var winner = pool.submit(() -> {
                authenticate(participant.name());
                try {
                    if (finalizeFirst) examOpportunities.finalizeOpportunity(first.publication(), key);
                    else starts.startFormalExam(next, true);
                } finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
            var denied = pool.submit(() -> {
                authenticate(participant.name());
                try {
                    if (finalizeFirst) denied(() -> starts.startFormalExam(next, true), ENTRY_CLOSED);
                    else denied(() -> examOpportunities.finalizeOpportunity(first.publication(), key), CONFLICT);
                } finally { SecurityContextHolder.clearContext(); }
            });
            awaitAssignmentLock("attempt_formal_assignment_allowance_guard", denied);
            release.countDown();
            winner.get(20, TimeUnit.SECONDS);
            denied.get(20, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
            observer().reset();
        }
        authenticate(participant.name());
        var current = examOpportunities.read(first.publication());
        assertThat(current.closesAt()).isEqualTo(StartClock.INITIAL.plusSeconds(7200));
        assertThat(count("attempt_assignment_start_binding")).isEqualTo(finalizeFirst ? 1 : 2);
        if (finalizeFirst) assertThat(examOpportunities.finalizeOpportunity(first.publication(), key)).isEqualTo(current);
        else assertThat(current.finalizedAt()).isNull();
    }

    @Test void certificateProofRequiresCurrentApprovalAndOfficialReleaseEvenWithAnEarlyScore() {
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

    private void retainExamFromBeforeApprovalStartGate(Reference reference) {
        // Represent a publication with an admitted participant from before the new start gate.
        // The fixture owns its catalog and restores the production immutability trigger immediately.
        sql.execute("DROP TRIGGER assignment_version_no_update");
        try {
            assertThat(sql.update("""
                    UPDATE assignment_versions SET formal_exam=JSON_SET(formal_exam, '$.certificate.approvalRequired', CAST('true' AS JSON))
                    WHERE id=UUID_TO_BIN(?) AND assignment_id=UUID_TO_BIN(?)
                    """, reference.snapshotId().toString(), reference.assignmentId().toString())).isOne();
        } finally {
            sql.execute("""
                    CREATE TRIGGER assignment_version_no_update BEFORE UPDATE ON assignment_versions
                    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Published assignment is immutable'
                    """);
        }
    }

    @Test void certificateFinalizationRollsBackAtTheReachedWriteAndCanBeRetried() {
        var participant = formalParticipant();
        var publication = certificateExam(participant, new FormalExamPolicy.CertificateTerms(
                FormalExamPolicy.CompletionMode.LEARNER_CHOICE, 7200, false, null, false), false, 3);
        var command = assignmentCommand(publication, "rollback-start");
        finishFormal(participant, asEntrant(randomStarts(), participant, command), "rollback-submit");
        var key = UUID.randomUUID();
        var reached = new AtomicBoolean();
        authenticate(participant.name());
        try {
            observer().afterSql = (statement, connection) -> {
                if (statement.contains("UPDATE formal_exam_opportunities")) {
                    reached.set(true);
                    throw new SQLException("Synthetic post-write failure", "HY000");
                }
            };
            denied(() -> examOpportunities.finalizeOpportunity(command.publication(), key), PERSISTENCE_UNAVAILABLE);
        } finally {
            observer().reset();
        }
        assertThat(reached).isTrue();
        assertThat(examOpportunities.read(command.publication()).finalizedAt()).isNull();
        var committed = examOpportunities.finalizeOpportunity(command.publication(), key);
        assertThat(committed.finalizedAt()).isNotNull();
        assertThat(examOpportunities.finalizeOpportunity(command.publication(), key)).isEqualTo(committed);
        denied(() -> examOpportunities.finalizeOpportunity(command.publication(), UUID.randomUUID()), CONFLICT);
        assertThat(count("attempt_assignment_start_binding")).isOne();
    }

    private Optional<uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.Proof> proof(
            Reference reference, uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.Approval approval) {
        return tx.execute(status -> examOpportunities.proof(assignmentStartContexts.getObject()
                .lockPreviewPublication(reference, identity.resolveCurrent(UUID.randomUUID())), approval));
    }

    private List<UUID> sourceOccurrences(UUID formId) {
        return tx.execute(status -> formRepository.findByIds(ownerId, List.of(formId)).get(0).items()
                .stream().map(FixedForm.Item::sourceItemId).toList());
    }
}
