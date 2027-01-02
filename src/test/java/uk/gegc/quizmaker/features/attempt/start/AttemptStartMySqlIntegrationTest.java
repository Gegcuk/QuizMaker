package uk.gegc.quizmaker.features.attempt.start;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import com.fasterxml.jackson.databind.JsonNode;
import java.sql.SQLException;
import java.sql.*;
import java.time.*;
import java.util.function.Supplier;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.stream.IntStream;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAccommodationService;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.Operation;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.ReasonCode;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.Terms;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Code;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.features.assignment.application.*;
import uk.gegc.quizmaker.features.assignment.application.impl.AssignmentStopServiceImpl;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Scope;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAdministration;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentStop;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy;
import uk.gegc.quizmaker.features.attempt.support.OfflineRetentionTestInstallation;
import uk.gegc.quizmaker.features.attempt.api.AccommodatedExamController;
import uk.gegc.quizmaker.features.attempt.api.AccommodationInspectionController;
import uk.gegc.quizmaker.features.attempt.api.ParticipantAttemptViewController;
import uk.gegc.quizmaker.features.attempt.api.ParticipantAttemptViewErrorHandler;
import uk.gegc.quizmaker.features.attempt.api.OfflinePackageDownloadController;
import uk.gegc.quizmaker.features.attempt.api.OfflinePackageDownloadErrorHandler;
import uk.gegc.quizmaker.features.attempt.api.PublicPracticeStartErrorHandler;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.application.FixedFormMaterializer;
import uk.gegc.quizmaker.features.attempt.application.impl.*;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.*;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import uk.gegc.quizmaker.features.attempt.domain.model.submission.AttemptSubmissionException;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.*;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.Configuration;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StratifiedQuestionSelection.Allocation;
import uk.gegc.quizmaker.features.attempt.infra.selection.SelectionEvidenceJson;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FormMaterializationException;
import uk.gegc.quizmaker.features.result.domain.model.AutomaticResultException;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.StratifiedQuotas;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.StratifiedQuotas.Bucket;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.StratifiedQuotas.Share;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedFormException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.NavigationException;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.AuthoredQuestionOrder;
import uk.gegc.quizmaker.features.attempt.infra.repository.*;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Limits;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageCrypto;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageKeys;
import uk.gegc.quizmaker.features.attempt.config.OfflinePackageDownloadProperties;
import uk.gegc.quizmaker.features.attempt.infra.offline.AesGcmOfflinePackageCrypto;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.features.auth.infra.ratelimit.MySqlAuthRateLimitStore;
import uk.gegc.quizmaker.features.question.domain.model.*;
import uk.gegc.quizmaker.features.result.application.ScheduledResultReleaseService;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.*;

/** Real publication, assignment and start contracts, including competing commands. */
class AttemptStartMySqlIntegrationTest extends AttemptStartFixture {
    @BeforeEach void prepareQuiz() { createOwnerAndQuiz(); }

    @Test void cleanupChecksActualRowsAndStillResetsEmptyIdentityTables() {
        sql.execute("CREATE TABLE cleanup_empty(id INT PRIMARY KEY)");
        sql.execute("CREATE TABLE cleanup_identity(id INT AUTO_INCREMENT PRIMARY KEY)");
        try {
            sql.update("INSERT INTO cleanup_identity VALUES (50)");
            sql.update("DELETE FROM cleanup_identity");
            sql.update("INSERT INTO cleanup_empty VALUES (1)");
            truncateFixtureTables("cleanup_empty", "cleanup_identity");
            assertThat(count("cleanup_empty")).isZero();
            sql.update("INSERT INTO cleanup_identity VALUES (NULL)");
            assertThat(sql.queryForObject("SELECT id FROM cleanup_identity", Integer.class)).isOne();
            sql.update("DELETE FROM cleanup_identity");
            truncateFixtureTables("cleanup_empty", "cleanup_identity");
            sql.update("INSERT INTO cleanup_identity VALUES (NULL)");
            assertThat(sql.queryForObject("SELECT id FROM cleanup_identity", Integer.class)).isOne();
        } finally {
            sql.execute("DROP TABLE cleanup_identity, cleanup_empty");
        }
    }

    @Test void incompletePermissionSetRollsBackTheEntireRole() {
        int roles = count("roles");
        int grants = count("role_permissions");
        for (var missingOrRepeated : List.of("MISSING_FIXTURE_PERMISSION", "QUIZ_UPDATE")) {
            assertThatThrownBy(() -> grant(ownerId, "QUIZ_UPDATE", missingOrRepeated))
                    .isInstanceOf(AssertionError.class).hasMessageContaining("one grant per requested permission");
            assertThat(count("roles")).isEqualTo(roles);
            assertThat(count("role_permissions")).isEqualTo(grants);
        }
    }

    @ParameterizedTest @EnumSource(AnswerOrder.class)
    void realFiveFamilyPublicationStartsOneCoherentAttemptAndStableReplay(AnswerOrder order) throws Exception {
        var command = command(prepared(), order, "first");
        var first = starts.start(command);
        assertThat(first.replayed()).isFalse();
        assertCoherent(first, 5);
        var stored = targetSnapshot();
        var replay = restarted().start(command);
        assertThat(replay).isEqualTo(new AttemptStartService.Result(first.attemptId(), first.formId(), first.quizRevisionId(), 1, true));
        assertThat(targetSnapshot()).isEqualTo(stored);
        assertThat(JSON.writeValueAsString(first)).doesNotContain("correct", "answer", "explanation", "owner", "subject");
        var policy = sql.queryForObject("SELECT canonical_json FROM attempt_policy_snapshot", String.class);
        assertThat(policy).contains(order.name(), "FREE_PRACTICE", "ALL_AT_ONCE");
        assertThat(count("attempts")).isZero(); assertThat(count("answers")).isZero();
    }

    @Test void assignmentStartBindsThePublishedPolicyAndRevisionAndReplaysAfterSupersession() {
        var participant = assignmentParticipant();
        var question = draft(QuestionType.TRUE_FALSE);
        UUID originalRevision = publish(0, List.of(question));
        binding.bind(quizId, originalRevision);
        var first = publishAssignment(originalRevision, participant.id(), personal(), new Availability(null, null), null);
        UUID laterRevision = publish(1, List.of(question, draft(QuestionType.MCQ_SINGLE)));
        binding.bind(quizId, laterRevision);
        var requested = assignmentCommand(first, "assignment-original");

        // Even the author cannot substitute an ordinary practice command for an assignment policy.
        var override = new AttemptStartService.Command(1, quizId, content(laterRevision), 2,
                CommandReceipt.Key.from("assignment-override"), BuiltInPracticePreset.REFERENCE,
                LegacyPracticeRequest.LaunchContext.ASSIGNMENT, "ALL_AT_ONCE", AnswerOrder.SHUFFLED_PER_ATTEMPT);
        denied(() -> starts.start(override), UNSUPPORTED_CAPABILITY);
        authenticate(participant.name());
        denied(() -> starts.start(command(originalRevision, AnswerOrder.AUTHORED, "ordinary")), ACCESS_DENIED);
        var started = starts.startAssignment(requested);
        assertCoherent(started, 1);
        assertThat(started.quizRevisionId()).isEqualTo(originalRevision);
        assertThat(sql.queryForObject("SELECT canonical_json FROM attempt_policy_snapshot", String.class))
                .contains("FREE_PRACTICE", "AUTHORED", "ALL_AT_ONCE").doesNotContain("SHUFFLED_PER_ATTEMPT");
        assertAssignmentBinding(started, first, participant.id());
        assertThat(count("attempt_start_binding")).isZero();

        authenticate(username);
        var second = publishAssignment(laterRevision, participant.id(), personal(), new Availability(null, null), first);
        authenticate(participant.name());
        var state = targetSnapshot();
        assertThatThrownBy(() -> sql.update("""
                UPDATE attempt_assignment_start_binding SET assignment_version_id=UUID_TO_BIN(?)
                WHERE attempt_id=UUID_TO_BIN(?)
                """, second.captured().snapshot().id().toString(), started.attemptId().toString()))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("Assignment start binding is immutable");
        assertThatThrownBy(() -> sql.update("""
                DELETE FROM attempt_assignment_start_binding WHERE attempt_id=UUID_TO_BIN(?)
                """, started.attemptId().toString()))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("Assignment start binding is immutable");
        var replay = restarted().startAssignment(requested);
        assertThat(replay).isEqualTo(new AttemptStartService.Result(started.attemptId(), started.formId(), originalRevision, 1, true));
        long stale = assignmentStartCount("stale_publication");
        denied(() -> starts.startAssignment(assignmentCommand(first, "stale-version")), STALE_PUBLICATION);
        assertThat(assignmentStartCount("stale_publication")).isEqualTo(stale + 1);
        denied(() -> starts.startAssignment(assignmentCommand(second, "assignment-original")), CONFLICT);
        assertThat(targetSnapshot()).isEqualTo(state);
        assertAssignmentBinding(started, first, participant.id());
        assertAssignmentBinding(starts.startAssignment(assignmentCommand(second, "assignment-current")), second, participant.id());
    }

    @Test void assignmentStartRechecksAudienceScopeIdentityAndTheExactWindow() {
        var participant = assignmentParticipant();
        var outsider = assignmentParticipant();
        var scope = new Scope(ScopeKind.ORGANIZATION, UUID.randomUUID());
        UUID revision = prepared();
        var closed = publishAssignment(revision, participant.id(), scope,
                new Availability(clock.instant().minusSeconds(10), clock.instant()), null);
        var open = publishAssignment(revision, participant.id(), scope,
                new Availability(clock.instant(), clock.instant().plusSeconds(10)), null);
        grantAssignment(open, outsider.id());
        var command = assignmentCommand(open, "scoped-assignment");
        SecurityContextHolder.clearContext();
        denied(() -> starts.startAssignment(command), UNAUTHENTICATED);
        authenticate(outsider.name());
        long deniedCount = assignmentStartCount("access_denied");
        denied(() -> starts.startAssignment(command), ACCESS_DENIED);
        assertThat(assignmentStartCount("access_denied")).isEqualTo(deniedCount + 1);
        authenticate(participant.name());
        denied(() -> starts.startAssignment(assignmentCommand(closed, "closed-assignment")), ENTRY_CLOSED);
        var rr = new TransactionTemplate(manager);
        rr.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThatThrownBy(() -> rr.execute(s -> starts.startAssignment(command)))
                .isInstanceOf(uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException.class);
        for (String column : List.of("can_start", "visible", "member")) {
            changeAssignmentAccess(open, column, false);
            denied(() -> starts.startAssignment(command), ACCESS_DENIED);
            changeAssignmentAccess(open, column, true);
        }
        assertNoTargetRows();
        var started = starts.startAssignment(command);
        assertAssignmentBinding(started, open, participant.id());
        var committed = targetSnapshot();
        changeAssignmentAccess(open, "member", false);
        denied(() -> restarted().startAssignment(command), ACCESS_DENIED);
        assertThat(targetSnapshot()).isEqualTo(committed);
    }

    @Test void assignmentStartAndExactRetryWaitForTheSameReceiptAndCommitOnce() throws Exception {
        var participant = assignmentParticipant();
        var publication = publishAssignment(prepared(), participant.id(), personal(), new Availability(null, null), null);
        var command = assignmentCommand(publication, "exact-parallel-assignment");
        var storedBinding = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            observer().afterSql = (statement, connection) -> {
                if (statement.contains("INSERT INTO attempt_assignment_start_binding")) {
                    storedBinding.countDown();
                    awaitAssignmentGate(release);
                }
            };
            var first = pool.submit(() -> withAssignmentParticipant(participant, command));
            assertThat(storedBinding.await(15, TimeUnit.SECONDS)).isTrue();
            var duplicate = pool.submit(() -> withAssignmentParticipant(participant, command));
            awaitAssignmentLock("attempt_command_receipt", duplicate);
            release.countDown();
            var started = first.get(20, TimeUnit.SECONDS);
            var repeated = duplicate.get(20, TimeUnit.SECONDS);
            assertThat(started.replayed()).isFalse();
            assertThat(repeated).isEqualTo(new AttemptStartService.Result(
                    started.attemptId(), started.formId(), started.quizRevisionId(), started.stateVersion(), true));
            assertCoherent(started, 5);
            assertAssignmentBinding(started, publication, participant.id());
            assertThat(count("attempt_assignment_start_binding")).isEqualTo(1);
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void assignmentStartRetainsItsPublicationBindingAfterManagementTransfer() {
        var participant = assignmentParticipant();
        var recipient = assignmentParticipant();
        UUID revision = prepared();
        var publication = publishAssignment(revision, participant.id(), personal(), new Availability(null, null), null);
        var snapshot = publication.captured().snapshot();
        grant(ownerId, "ASSIGNMENT_TRANSFER");
        grant(recipient.id(), "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");

        var moved = administration.transfer(new AssignmentAdministration.Command(snapshot.assignmentId(),
                publication.version(), UUID.randomUUID()), recipient.id(), Set.of());
        assertThat(moved.ownerId()).isEqualTo(recipient.id());
        authenticate(recipient.name());
        assertThat(assignments.current(snapshot.assignmentId()).orElseThrow().captured()).isEqualTo(publication.captured());

        var command = assignmentCommand(publication, "published-before-management-transfer");
        var started = withAssignmentParticipant(participant, command);
        assertAssignmentBinding(started, publication, participant.id());
        assertThat(withAssignmentParticipant(participant, command).attemptId()).isEqualTo(started.attemptId());
        assertThat(count("attempt_assignment_start_binding")).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void unconfirmedManagementCommitConvergesWithTheOriginalCommand(boolean committed) {
        var participant = assignmentParticipant();
        var recipient = assignmentParticipant();
        var publication = publishAssignment(prepared(), participant.id(), personal(), new Availability(null, null), null);
        var id = publication.captured().snapshot().assignmentId();
        grant(ownerId, "ASSIGNMENT_TRANSFER");
        grant(recipient.id(), "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var command = new AssignmentAdministration.Command(id, publication.version(), UUID.randomUUID());
        var written = new AtomicBoolean();
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO execution_audit_delivery")) written.set(true);
        };
        if (committed) observer().afterCommit = connection -> {
            if (written.get() && reached.compareAndSet(false, true)) {
                throw new SQLException("Synthetic lost assignment management commit acknowledgement", "08006");
            }
        };
        else observer().beforeCommit = connection -> {
            if (written.get() && reached.compareAndSet(false, true)) {
                connection.rollback();
                throw new SQLException("Synthetic rejected assignment management commit", "08006");
            }
        };
        try {
            assertThatThrownBy(() -> administration.transfer(command, recipient.id(), Set.of()))
                    .isInstanceOfSatisfying(AssignmentPublicationException.class, failure -> assertThat(failure.reason())
                            .isEqualTo(AssignmentPublicationException.Reason.PERSISTENCE_UNAVAILABLE));
        } finally {
            observer().afterSql = null;
            observer().beforeCommit = null;
            observer().afterCommit = null;
        }
        assertThat(reached).isTrue();
        assertThat(sql.queryForObject("""
                SELECT BIN_TO_UUID(owner_id) FROM assignment_publication_heads WHERE assignment_id=UUID_TO_BIN(?)
                """, String.class, id.toString())).isEqualTo((committed ? recipient.id() : ownerId).toString());
        if (committed) {
            assertThatThrownBy(() -> administration.transfer(command, recipient.id(), Set.of()))
                    .isInstanceOfSatisfying(AssignmentPublicationException.class, failure -> assertThat(failure.reason())
                            .isEqualTo(AssignmentPublicationException.Reason.UNAVAILABLE));
        } else {
            assertThat(administration.transfer(command, recipient.id(), Set.of()).ownerId()).isEqualTo(recipient.id());
        }
        authenticate(recipient.name());
        assertThat(administration.access(id, null, 10).ownerId()).isEqualTo(recipient.id());
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM assignment_management_receipts r
                    JOIN execution_audit_fact f ON f.fact_id=r.audit_id
                    JOIN execution_audit_delivery d ON d.fact_id=f.fact_id
                WHERE r.assignment_id=UUID_TO_BIN(?) AND r.command_id=UUID_TO_BIN(?)
                """, Integer.class, id.toString(), command.commandId().toString())).isEqualTo(1);
    }

    @Test void assignmentStartWaitingForRepublishRejectsTheStaleVersionWithoutCommittingEvidence() throws Exception {
        var participant = assignmentParticipant();
        UUID revision = prepared();
        var first = publishAssignment(revision, participant.id(), personal(), new Availability(null, null), null);
        var updatedHead = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var updates = new AtomicInteger();
        var pool = Executors.newFixedThreadPool(2);
        try {
            observer().afterSql = (statement, connection) -> {
                if (statement.contains("UPDATE assignment_publication_heads") && updates.incrementAndGet() == 2) {
                    updatedHead.countDown();
                    awaitAssignmentGate(release);
                }
            };
            var publication = pool.submit(() -> {
                authenticate(username);
                try { return publishAssignment(revision, participant.id(), personal(),
                        new Availability(clock.instant().minusSeconds(1), null), first); }
                finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(updatedHead.await(15, TimeUnit.SECONDS)).isTrue();
            var start = pool.submit(() -> {
                authenticate(participant.name());
                try { denied(() -> starts.startAssignment(assignmentCommand(first, "raced-version")), STALE_PUBLICATION); }
                finally { SecurityContextHolder.clearContext(); }
            });
            awaitAssignmentLock("assignment_publication_heads", start);
            release.countDown();
            var second = publication.get(20, TimeUnit.SECONDS);
            start.get(20, TimeUnit.SECONDS);
            assertNoTargetRows();
            assertAssignmentBinding(withAssignmentParticipant(participant, assignmentCommand(second, "raced-version")),
                    second, participant.id());
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void otherParticipantsCanStartOnTheSameRevisionBeforeTheFirstCommit() throws Exception {
        var first = assignmentParticipant();
        var peer = assignmentParticipant();
        var other = assignmentParticipant();
        UUID revision = prepared();
        starts.start(command(revision, AnswerOrder.AUTHORED, "committed-shared-policy"));
        var window = new Availability(null, null);
        var shared = publishAssignmentForAudience(revision, List.of(first.id(), peer.id()), personal(), window, null);
        var separate = publishAssignment(revision, other.id(), personal(), window, null);
        var holderReachedBinding = new CountDownLatch(1);
        var releaseHolder = new CountDownLatch(1);
        var firstBind = new AtomicBoolean(true);
        var pool = Executors.newFixedThreadPool(3);
        try {
            observer().afterSql = (statement, connection) -> {
                if (statement.contains("INSERT INTO attempt_assignment_start_binding") && firstBind.getAndSet(false)) {
                    holderReachedBinding.countDown();
                    awaitAssignmentGate(releaseHolder);
                }
            };
            var held = pool.submit(() -> withAssignmentParticipant(first, assignmentCommand(shared, "held-assignment")));
            assertThat(holderReachedBinding.await(15, TimeUnit.SECONDS)).isTrue();
            var related = pool.submit(() -> withAssignmentParticipant(peer, assignmentCommand(shared, "shared-assignment")));
            var independent = pool.submit(() -> withAssignmentParticipant(other, assignmentCommand(separate, "other-assignment")));
            assertAssignmentBinding(related.get(20, TimeUnit.SECONDS), shared, peer.id());
            assertAssignmentBinding(independent.get(20, TimeUnit.SECONDS), separate, other.id());
            assertThat(count("attempt_assignment_start_binding")).isEqualTo(2);
            releaseHolder.countDown();
            assertAssignmentBinding(held.get(20, TimeUnit.SECONDS), shared, first.id());
            assertThat(count("attempt_assignment_start_binding")).isEqualTo(3);
        } finally {
            releaseHolder.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void assignmentStartRollsBackAfterTheBindingInsertAndWithItsOuterCaller() {
        var participant = assignmentParticipant();
        var publication = publishAssignment(prepared(), participant.id(), personal(), new Availability(null, null), null);
        var command = assignmentCommand(publication, "rollback-assignment");
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_assignment_start_binding")) {
                reached.set(true);
                throw new SQLException("Synthetic failure after assignment binding", "HY000");
            }
        };
        authenticate(participant.name());
        denied(() -> starts.startAssignment(command), PERSISTENCE_UNAVAILABLE);
        assertThat(reached).isTrue();
        observer().reset();
        assertNoTargetRows();
        tx.executeWithoutResult(status -> {
            var provisional = starts.startAssignment(command);
            assertAssignmentBinding(provisional, publication, participant.id());
            status.setRollbackOnly();
        });
        assertNoTargetRows();
        var retry = restarted().startAssignment(command);
        assertThat(retry.replayed()).isFalse();
        assertCoherent(retry, 5);
        assertAssignmentBinding(retry, publication, participant.id());
    }

    @ParameterizedTest @CsvSource({"0,PERSISTENCE_UNAVAILABLE", "1213,RETRYABLE", "1205,IN_PROGRESS"})
    void assignmentStartPreservesIdentityDatabaseFailureAfterReceiptReservation(
            int driverCode, AttemptStartException.Reason reason) {
        var participant = assignmentParticipant();
        var publication = publishAssignment(prepared(), participant.id(), personal(), new Availability(null, null), null);
        var command = assignmentCommand(publication, "identity-read-after-reserve");
        String marker = "synthetic-assignment-identity-diagnostic";
        var reserved = new AtomicBoolean();
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_command_receipt")) reserved.set(true);
            if (reserved.get() && statement.toLowerCase(Locale.ROOT).contains("from users ")
                    && reached.compareAndSet(false, true)) {
                throw assignmentDatabaseFailure(driverCode, marker);
            }
        };
        authenticate(participant.name());
        try (var hibernate = new RequestLogs(org.hibernate.engine.jdbc.spi.SqlExceptionHelper.class, Level.ERROR);
             var spring = new RequestLogs(org.springframework.transaction.interceptor.TransactionInterceptor.class, Level.TRACE)) {
            denied(() -> starts.startAssignment(command), reason);
            assertThat(reserved).isTrue();
            assertThat(reached).isTrue();
            assertThat(hibernate.events.list).isEmpty();
            assertThat(spring.events.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("AuthenticatedUserLookupImpl.findActiveUserId", "after exception:"));
            spring.assertNoDiagnostics(marker);
        } finally {
            observer().reset();
        }
        assertNoTargetRows();
        var started = restarted().startAssignment(command);
        assertThat(started.replayed()).isFalse();
        assertAssignmentBinding(started, publication, participant.id());
        assertThat(count("attempt_command_receipt")).isEqualTo(1);
    }

    @ParameterizedTest @CsvSource({"0,PERSISTENCE_UNAVAILABLE", "1213,RETRYABLE", "1205,IN_PROGRESS"})
    void assignmentStartSanitizesTheAuthorityFailureBeforeTransactionTrace(
            int driverCode, AttemptStartException.Reason reason) {
        var participant = assignmentParticipant();
        var publication = publishAssignment(prepared(), participant.id(), personal(), new Availability(null, null), null);
        var command = assignmentCommand(publication, "scoped-authority-failure");
        var marker = "synthetic-assignment-authority-diagnostic";
        var attempted = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("FROM assignment_start_test_access") && attempted.compareAndSet(false, true)) {
                var failure = assignmentDatabaseFailure(driverCode, marker);
                failure.initCause(new IllegalStateException(marker + "-cause"));
                failure.addSuppressed(new IllegalArgumentException(marker + "-suppressed"));
                failure.setNextException(new SQLException(marker + "-next"));
                throw failure;
            }
        };
        authenticate(participant.name());
        try (var spring = new RequestLogs(org.springframework.transaction.interceptor.TransactionInterceptor.class, Level.TRACE)) {
            denied(() -> starts.startAssignment(command), reason);
            assertThat(attempted).isTrue();
            assertThat(spring.events.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("TransactionalParticipantAuthority.lockAccess", "after exception:"));
            assertThat(spring.events.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("AssignmentStartContextServiceImpl.lockAuthorizedPublication", "after exception:"));
            spring.assertNoDiagnostics(marker, "assignment_start_test_access");
        } finally {
            observer().reset();
        }
        assertNoTargetRows();
        assertAssignmentBinding(restarted().startAssignment(command), publication, participant.id());
    }

    private static final class RequestLogs implements AutoCloseable {
        private final Logger logger;
        private final Level previous;
        private final ListAppender<ILoggingEvent> events;

        private RequestLogs(Class<?> source, Level level) {
            logger = (Logger) LoggerFactory.getLogger(source);
            previous = logger.getLevel();
            var thread = Thread.currentThread();
            events = new ListAppender<>() {
                @Override protected void append(ILoggingEvent event) {
                    if (Thread.currentThread() == thread) {
                        event.prepareForDeferredProcessing();
                        super.append(event);
                    }
                }
            };
            events.setContext(logger.getLoggerContext());
            events.start();
            logger.addAppender(events);
            logger.setLevel(level);
        }

        private void assertNoDiagnostics(String... diagnostics) {
            assertThat(events.list).allSatisfy(event -> {
                assertThat(event.getFormattedMessage()).doesNotContain(diagnostics);
                if (event.getThrowableProxy() != null)
                    assertThat(ThrowableProxyUtil.asString(event.getThrowableProxy())).doesNotContain(diagnostics);
            });
        }

        @Override public void close() {
            logger.detachAppender(events);
            logger.setLevel(previous);
            events.stop();
        }
    }

    private static SQLException assignmentDatabaseFailure(int driverCode, String message) {
        return new SQLException(message, switch (driverCode) {
            case 1213 -> "40001";
            case 1205 -> "HY000";
            default -> "08006";
        }, driverCode);
    }

    @Test void assignmentStartCountsCommitAndReplayOnlyAfterTheCallerCompletes() {
        var participant = assignmentParticipant();
        var publication = publishAssignment(prepared(), participant.id(), personal(), new Availability(null, null), null);
        var command = assignmentCommand(publication, "assignment-metric-completion");
        authenticate(participant.name());
        long success = assignmentStartCount("success");
        long replayed = assignmentStartCount("replayed");
        long rollback = assignmentStartCount("rolled_back");
        var eligible = metrics.counter("quizmaker.attempt.assignment.start.eligible", "version", "1");
        double eligibleBefore = eligible.count();

        tx.executeWithoutResult(status -> {
            assertThat(starts.startAssignment(command).replayed()).isFalse();
            assertThat(assignmentStartCount("success")).isEqualTo(success);
            assertThat(assignmentStartCount("rolled_back")).isEqualTo(rollback);
            status.setRollbackOnly();
        });
        assertNoTargetRows();
        assertThat(assignmentStartCount("success")).isEqualTo(success);
        assertThat(assignmentStartCount("rolled_back")).isEqualTo(rollback + 1);

        var committed = tx.execute(status -> {
            var provisional = starts.startAssignment(command);
            assertThat(provisional.replayed()).isFalse();
            assertThat(assignmentStartCount("success")).isEqualTo(success);
            return provisional;
        });
        assertAssignmentBinding(committed, publication, participant.id());
        assertThat(assignmentStartCount("success")).isEqualTo(success + 1);

        tx.executeWithoutResult(status -> {
            assertThat(starts.startAssignment(command).replayed()).isTrue();
            assertThat(assignmentStartCount("replayed")).isEqualTo(replayed);
            status.setRollbackOnly();
        });
        assertThat(assignmentStartCount("rolled_back")).isEqualTo(rollback + 2);
        assertThat(assignmentStartCount("replayed")).isEqualTo(replayed);
        tx.executeWithoutResult(status -> {
            assertThat(starts.startAssignment(command).attemptId()).isEqualTo(committed.attemptId());
            assertThat(assignmentStartCount("replayed")).isEqualTo(replayed);
        });
        assertThat(assignmentStartCount("replayed")).isEqualTo(replayed + 1);
        assertThat(eligible.count()).isEqualTo(eligibleBefore + 2);
        assertThat(count("attempt_assignment_start_binding")).isEqualTo(1);
    }

    @Test void assignmentStartReportsUncertainCommitUntilExactReplayReconcilesIt() {
        var participant = assignmentParticipant();
        var publication = publishAssignment(prepared(), participant.id(), personal(), new Availability(null, null), null);
        var command = assignmentCommand(publication, "assignment-metric-unknown");
        var bindingWritten = new AtomicBoolean();
        var commitReached = new AtomicBoolean();
        long success = assignmentStartCount("success");
        long unknown = assignmentStartCount("unknown_outcome");
        long replayed = assignmentStartCount("replayed");
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_assignment_start_binding")) bindingWritten.set(true);
        };
        observer().afterCommit = connection -> {
            if (bindingWritten.get() && commitReached.compareAndSet(false, true))
                throw new SQLException("Synthetic assignment commit acknowledgement failure", "08006");
        };
        authenticate(participant.name());
        try {
            denied(() -> starts.startAssignment(command), UNKNOWN_OUTCOME);
            assertThat(commitReached).isTrue();
        } finally {
            observer().reset();
        }
        assertThat(assignmentStartCount("success")).isEqualTo(success);
        assertThat(assignmentStartCount("unknown_outcome")).isEqualTo(unknown + 1);
        var replay = restarted().startAssignment(command);
        assertThat(replay.replayed()).isTrue();
        assertAssignmentBinding(replay, publication, participant.id());
        assertThat(assignmentStartCount("replayed")).isEqualTo(replayed + 1);
        assertThat(count("attempt_assignment_start_binding")).isEqualTo(1);
    }

    private long assignmentStartCount(String outcome) {
        var timer = metrics.find("quizmaker.attempt.assignment.start").tags("version", "1", "outcome", outcome).timer();
        return timer == null ? 0 : timer.count();
    }

    @Test void assignmentStartAndReplayUseBoundedReadsAcrossDifferentPublishedForms(TestReporter reporter) {
        var participant = assignmentParticipant();
        var startReads = new ArrayList<Integer>();
        var replayReads = new ArrayList<Integer>();
        for (int size : List.of(5, 10, 20)) {
            authenticate(username);
            quizId = newQuiz();
            UUID revision = publish(0, drafts(Collections.nCopies(size, QuestionType.TRUE_FALSE)));
            binding.bind(quizId, revision);
            var publication = publishAssignment(revision, participant.id(), personal(), new Availability(null, null), null);
            var command = assignmentCommand(publication, "measure-assignment-" + size);
            observer().selects.clear();
            var started = withAssignmentParticipant(participant, command);
            startReads.add(observer().selects.size());
            observer().selects.clear();
            assertThat(withAssignmentParticipant(participant, command).attemptId()).isEqualTo(started.attemptId());
            replayReads.add(observer().selects.size());
            assertThat(observer().selects).noneMatch(statement -> statement.contains("quiz_revision_items"));
        }
        assertThat(startReads).allMatch(n -> n > 0 && n.equals(startReads.get(0)));
        assertThat(replayReads).allMatch(n -> n > 0 && n < startReads.get(0) && n.equals(replayReads.get(0)));
        reporter.publishEntry("assignmentStartSelectCountsFor5_10_20Items", startReads.toString());
        reporter.publishEntry("assignmentReplaySelectCountsFor5_10_20Items", replayReads.toString());
    }

    @Test void ordinaryRevocationStopsNewStartsAndPreservesCommittedStartAndSubmission() {
        var anna = assignmentParticipantWithPracticeSourceAccess();
        var boris = assignmentParticipant();
        var publication = publishAssignmentForAudience(prepared(), List.of(anna.id(), boris.id()), personal(),
                new Availability(null, null), null);
        grant(ownerId, "ASSIGNMENT_REVOKE");
        var start = assignmentCommand(publication, "anna-start");
        var active = withAssignmentParticipant(anna, start);
        var revoke = stopCommand(publication, AssignmentStop.Operation.REVOKE, null);
        var revoked = asAssignmentOperator(revoke);
        assertThat(revoked).isEqualTo(new AssignmentStop.Outcome(publication.version() + 1, true, 0, 0));
        assertThat(asAssignmentOperator(revoke)).isEqualTo(revoked);
        assertThat(withAssignmentParticipant(anna, start).attemptId()).isEqualTo(active.attemptId());
        int bindings = count("attempt_assignment_start_binding");
        int receipts = count("attempt_command_receipt");
        denied(() -> withAssignmentParticipant(boris, assignmentCommand(publication, "boris-start")), ACCESS_DENIED);
        assertThat(count("attempt_assignment_start_binding")).isEqualTo(bindings);
        assertThat(count("attempt_command_receipt")).isEqualTo(receipts);
        assertThat(attemptExecution(active.attemptId())).isEqualTo("IN_PROGRESS");
        submitAssignment(anna, submission(active));
        assertThat(attemptExecution(active.attemptId())).isEqualTo("SUBMITTED");
        assertAssignmentBinding(active, publication, anna.id());
        assertThat(stopAudits(revoke.assignmentId(), "REVOKE_ASSIGNMENT")).isEqualTo(1);
    }

    @Test void currentOrganizationMembershipControlsARevocationEvenForTheSameOwner() {
        var anna = assignmentParticipant();
        var first = new Scope(ScopeKind.ORGANIZATION, UUID.randomUUID());
        var other = new Scope(ScopeKind.ORGANIZATION, UUID.randomUUID());
        UUID revision = prepared();
        var allowed = publishAssignment(revision, anna.id(), first, new Availability(null, null), null);
        var denied = publishAssignment(revision, anna.id(), other, new Availability(null, null), null);
        grant(ownerId, "ASSIGNMENT_REVOKE");
        sql.update("INSERT INTO assignment_stop_test_membership VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?))",
                first.organizationId().toString(), ownerId.toString());
        var allowedCommand = stopCommand(allowed, AssignmentStop.Operation.REVOKE, null);
        var deniedCommand = stopCommand(denied, AssignmentStop.Operation.REVOKE, null);
        assertThat(asAssignmentOperator(allowedCommand).complete()).isTrue();
        assertThatThrownBy(() -> asAssignmentOperator(deniedCommand)).isInstanceOfSatisfying(AssignmentPublicationException.class,
                failure -> assertThat(failure.reason()).isEqualTo(AssignmentPublicationException.Reason.UNAVAILABLE));
        assertThat(stopAudits(allowedCommand.assignmentId(), "REVOKE_ASSIGNMENT")).isEqualTo(1);
        assertThat(stopAudits(deniedCommand.assignmentId(), "REVOKE_ASSIGNMENT")).isZero();
        assertThat(count("assignment_stop_commands")).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void startAndRevocationSerializeOnTheAssignmentHead(boolean revokeFirst) throws Exception {
        var participant = assignmentParticipant();
        var publication = publishAssignment(prepared(), participant.id(), personal(), new Availability(null, null), null);
        grant(ownerId, "ASSIGNMENT_REVOKE");
        var revoke = stopCommand(publication, AssignmentStop.Operation.REVOKE, null);
        var start = assignmentCommand(publication, "raced-stop-start");
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        String checkpoint = revokeFirst ? "revoked_at=COALESCE" : "INSERT INTO attempt_assignment_start_binding";
        observer().afterSql = (statement, connection) -> {
            if (statement.contains(checkpoint)) { reached.countDown(); awaitAssignmentGate(release); }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            if (revokeFirst) {
                var first = pool.submit(() -> asAssignmentOperator(revoke));
                assertThat(reached.await(20, TimeUnit.SECONDS)).isTrue();
                var peer = pool.submit(() -> denied(() -> withAssignmentParticipant(participant, start), ACCESS_DENIED));
                awaitAssignmentLock("assignment_publication_heads", peer);
                release.countDown();
                first.get(20, TimeUnit.SECONDS);
                peer.get(20, TimeUnit.SECONDS);
                assertThat(count("attempt_assignment_start_binding")).isZero();
                assertThat(count("attempt_command_receipt")).isZero();
            } else {
                var first = pool.submit(() -> withAssignmentParticipant(participant, start));
                assertThat(reached.await(20, TimeUnit.SECONDS)).isTrue();
                var peer = pool.submit(() -> asAssignmentOperator(revoke));
                awaitAssignmentLock("assignment_publication_heads", peer);
                release.countDown();
                var bound = first.get(20, TimeUnit.SECONDS);
                peer.get(20, TimeUnit.SECONDS);
                assertAssignmentBinding(bound, publication, participant.id());
                assertThat(attemptExecution(bound.attemptId())).isEqualTo("IN_PROGRESS");
            }
        } finally {
            release.countDown();
            pool.shutdownNow();
            observer().afterSql = null;
        }
    }

    @ParameterizedTest @CsvSource({"false,false", "true,false", "false,true", "true,true"})
    void cancellationAndSubmissionSerializeWhileAPeerOnTheSamePublicationCommits(boolean cancelFirst, boolean formal) throws Exception {
        var anna = formal ? formalParticipant() : assignmentParticipantWithPracticeSourceAccess();
        var boris = formal ? formalParticipant() : assignmentParticipantWithPracticeSourceAccess();
        var roster = List.of(anna.id(), boris.id());
        var publication = formal ? publishFormal(formalBank(), roster, 1, 0, null)
                : publishAssignmentForAudience(prepared(), roster, personal(), new Availability(null, null), null);
        grant(ownerId, "ATTEMPT_EMERGENCY_CANCEL");
        var startService = formal ? randomStarts() : starts;
        var active = asEntrant(startService, anna, assignmentCommand(publication, "raced-submit-anna"));
        var independent = asEntrant(startService, boris, assignmentCommand(publication, "raced-submit-boris"));
        var cancel = stopCommand(publication, AssignmentStop.Operation.CANCEL_ONE, active.attemptId());
        var submit = submission(active);
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        String checkpoint = cancelFirst ? "INSERT INTO assignment_stop_attempts" : "INSERT INTO attempt_submission";
        var firstWorker = new AtomicReference<Thread>();
        observer().afterSql = (statement, connection) -> {
            if (Thread.currentThread() == firstWorker.get() && statement.contains(checkpoint)) {
                reached.countDown();
                awaitAssignmentGate(release);
            }
        };
        var pool = Executors.newFixedThreadPool(3);
        try {
            var winner = pool.submit(() -> {
                firstWorker.set(Thread.currentThread());
                if (cancelFirst) asAssignmentOperator(cancel);
                else submitAssignment(anna, submit);
            });
            assertThat(reached.await(20, TimeUnit.SECONDS)).isTrue();
            var loser = pool.submit(() -> {
                if (cancelFirst) {
                    assertThatThrownBy(() -> submitAssignment(anna, submit))
                            .isInstanceOfSatisfying(AttemptSubmissionException.class, failure ->
                                    assertThat(failure.reason()).isEqualTo(formal ? AttemptSubmissionException.Reason.NOT_FOUND
                                            : AttemptSubmissionException.Reason.INACTIVE));
                } else {
                    assertThatThrownBy(() -> asAssignmentOperator(cancel))
                            .isInstanceOfSatisfying(AssignmentPublicationException.class, failure ->
                                    assertThat(failure.reason()).isEqualTo(AssignmentPublicationException.Reason.CONFLICT));
                }
            });
            awaitAssignmentLock("attempt_lifecycle_state", loser);
            var peer = pool.submit(() -> submitAssignment(boris, submission(independent)));
            peer.get(20, TimeUnit.SECONDS);
            assertThat(attemptExecution(independent.attemptId())).isEqualTo("SUBMITTED");
            assertThat(attemptExecution(active.attemptId())).isEqualTo("IN_PROGRESS");
            release.countDown();
            winner.get(20, TimeUnit.SECONDS);
            loser.get(20, TimeUnit.SECONDS);
            assertThat(attemptExecution(active.attemptId())).isEqualTo(cancelFirst ? "CANCELLED" : "SUBMITTED");
            assertThat(stopAudits(active.attemptId(), "CANCEL_ATTEMPT")).isEqualTo(cancelFirst ? 1 : 0);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_submission WHERE attempt_id=UUID_TO_BIN(?)",
                    Integer.class, active.attemptId().toString())).isEqualTo(cancelFirst ? 0 : 1);
        } finally {
            release.countDown();
            pool.shutdownNow();
            observer().afterSql = null;
        }
    }

    @Test void cancellationRequiresExactAuthorityAndRollsBackWhenTheAuditOutboxFails() {
        var anna = assignmentParticipant();
        var outsider = assignmentParticipant();
        var publication = publishAssignment(prepared(), anna.id(), personal(), new Availability(null, null), null);
        var active = withAssignmentParticipant(anna, assignmentCommand(publication, "audit-cancellation"));
        var cancel = stopCommand(publication, AssignmentStop.Operation.CANCEL_ONE, active.attemptId());
        assertThatThrownBy(() -> assignmentStops.execute(cancel)).isInstanceOfSatisfying(AssignmentPublicationException.class,
                failure -> assertThat(failure.reason()).isEqualTo(AssignmentPublicationException.Reason.UNAUTHENTICATED));
        grant(outsider.id(), "ATTEMPT_EMERGENCY_CANCEL", "ASSIGNMENT_REVOKE");
        authenticate(outsider.name());
        assertThatThrownBy(() -> assignmentStops.execute(cancel)).isInstanceOfSatisfying(AssignmentPublicationException.class,
                failure -> assertThat(failure.reason()).isEqualTo(AssignmentPublicationException.Reason.UNAVAILABLE));
        grant(ownerId, "ATTEMPT_EMERGENCY_CANCEL");
        var all = stopCommand(publication, AssignmentStop.Operation.CANCEL_ALL, null);
        assertThatThrownBy(() -> asAssignmentOperator(all)).isInstanceOfSatisfying(AssignmentPublicationException.class,
                failure -> assertThat(failure.reason()).isEqualTo(AssignmentPublicationException.Reason.FORBIDDEN));
        assertThat(count("assignment_stop_commands")).isZero();

        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO execution_audit_delivery")) {
                reached.set(true);
                throw new SQLException("Forced failure after the state, trace, receipt and audit writes");
            }
        };
        try {
            assertThatThrownBy(() -> asAssignmentOperator(cancel)).isInstanceOfSatisfying(AssignmentPublicationException.class,
                    failure -> assertThat(failure.reason()).isEqualTo(AssignmentPublicationException.Reason.PERSISTENCE_UNAVAILABLE));
        } finally { observer().afterSql = null; }
        assertThat(reached).isTrue();
        assertThat(attemptExecution(active.attemptId())).isEqualTo("IN_PROGRESS");
        assertThat(count("assignment_stop_commands")).isZero();
        assertThat(count("assignment_stop_attempts")).isZero();
        assertThat(stopAudits(active.attemptId(), "CANCEL_ATTEMPT")).isZero();
        assertThat(cancellationTraces(active.attemptId())).isZero();

        var ack = asAssignmentOperator(cancel);
        assertThat(ack).isEqualTo(new AssignmentStop.Outcome(publication.version(), true, 1, 0));
        assertThat(asAssignmentOperator(cancel)).isEqualTo(ack);
        var changed = new AssignmentStop.Command(cancel.assignmentId(), cancel.commandId(), cancel.expectedVersion(),
                cancel.operation(), cancel.attemptId(), AssignmentStop.Reason.VERIFIED_TECHNICAL_FAILURE, true);
        assertThatThrownBy(() -> asAssignmentOperator(changed)).isInstanceOfSatisfying(AssignmentPublicationException.class,
                failure -> assertThat(failure.reason()).isEqualTo(AssignmentPublicationException.Reason.CONFLICT));
        assertThat(cancellationTraces(active.attemptId())).isEqualTo(1);
        assertThat(stopAudits(active.attemptId(), "CANCEL_ATTEMPT")).isEqualTo(1);
        assertThat(count("attempt_submission")).isZero();
        assertThat(count("attempt_automatic_result")).isZero();
        assertThat(attemptExecution(active.attemptId())).isEqualTo("CANCELLED");
        sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
        assertThatThrownBy(() -> asAssignmentOperator(cancel)).isInstanceOfSatisfying(AssignmentPublicationException.class,
                failure -> assertThat(failure.reason()).isEqualTo(AssignmentPublicationException.Reason.FORBIDDEN));
    }

    @Test void bulkCancellationResumesFromCommittedReceiptsAfterAFailedItem() {
        var roster = IntStream.range(0, 3).mapToObj(ignored -> assignmentParticipantWithPracticeSourceAccess()).toList();
        var publication = publishAssignmentForAudience(prepared(), roster.stream().map(AssignmentParticipant::id).toList(),
                personal(), new Availability(null, null), null);
        grant(ownerId, "ASSIGNMENT_REVOKE", "ATTEMPT_EMERGENCY_CANCEL");
        var started = roster.stream().map(participant -> withAssignmentParticipant(participant,
                assignmentCommand(publication, "bulk-start"))).toList();
        var ordered = started.stream().sorted(Comparator.comparing(attempt -> attempt.attemptId().toString())).toList();
        var completed = ordered.get(2);
        submitAssignment(roster.get(started.indexOf(completed)), submission(completed));
        var cancel = stopCommand(publication, AssignmentStop.Operation.CANCEL_ALL, null);
        var attempts = new AtomicInteger();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO assignment_stop_attempts") && attempts.incrementAndGet() == 2)
                throw new SQLException("Forced failure in the second item before its receipt could commit");
        };
        try {
            assertThatThrownBy(() -> asAssignmentOperator(cancel)).isInstanceOfSatisfying(AssignmentPublicationException.class,
                    failure -> assertThat(failure.reason()).isEqualTo(AssignmentPublicationException.Reason.PERSISTENCE_UNAVAILABLE));
        } finally { observer().afterSql = null; }
        assertThat(attempts).hasValue(2);
        assertThat(count("assignment_stop_attempts")).isEqualTo(1);
        assertThat(attemptExecution(ordered.get(0).attemptId())).isEqualTo("CANCELLED");
        assertThat(attemptExecution(ordered.get(1).attemptId())).isEqualTo("IN_PROGRESS");
        assertThat(cancellationTraces(ordered.get(1).attemptId())).isZero();
        assertThat(stopAudits(cancel.assignmentId(), "CANCEL_ASSIGNMENT")).isEqualTo(1);
        denied(() -> withAssignmentParticipant(roster.get(1), assignmentCommand(publication, "after-bulk-revoke")), ACCESS_DENIED);
        var restarted = applicationContext.getAutowireCapableBeanFactory().createBean(AssignmentStopServiceImpl.class);
        var result = asAssignmentOperator(restarted, cancel);
        assertThat(result).isEqualTo(new AssignmentStop.Outcome(publication.version() + 1, true, 2, 1));
        assertThat(asAssignmentOperator(cancel)).isEqualTo(result);
        assertThat(count("assignment_stop_attempts")).isEqualTo(3);
        assertThat(attemptExecution(completed.attemptId())).isEqualTo("SUBMITTED");
        for (var active : ordered.subList(0, 2)) {
            assertThat(attemptExecution(active.attemptId())).isEqualTo("CANCELLED");
            assertThat(cancellationTraces(active.attemptId())).isEqualTo(1);
            assertThat(stopAudits(active.attemptId(), "CANCEL_ATTEMPT")).isEqualTo(1);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void currentOwnerContinuesTheSameBulkOperationWhileTheLastParticipantSubmits(boolean cancelFirst) throws Exception {
        var roster = List.of(assignmentParticipantWithPracticeSourceAccess(), assignmentParticipantWithPracticeSourceAccess());
        var publication = publishAssignmentForAudience(prepared(), roster.stream().map(AssignmentParticipant::id).toList(),
                personal(), new Availability(null, null), null);
        grant(ownerId, "ASSIGNMENT_REVOKE", "ATTEMPT_EMERGENCY_CANCEL", "ASSIGNMENT_TRANSFER");
        var started = roster.stream().map(participant -> withAssignmentParticipant(participant,
                assignmentCommand(publication, "handoff-start"))).toList();
        var ordered = started.stream().sorted(Comparator.comparing(result -> result.attemptId().toString())).toList();
        UUID first = ordered.get(0).attemptId();
        var last = ordered.get(1);
        var pupil = roster.get(started.indexOf(last));
        var original = stopCommand(publication, AssignmentStop.Operation.CANCEL_ALL, null);
        var attempts = new AtomicInteger();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO assignment_stop_attempts") && attempts.incrementAndGet() == 2)
                throw new SQLException("Restart the bulk command after the first cancellation commits");
        };
        try {
            assertStopFailure(() -> asAssignmentOperator(original), AssignmentPublicationException.Reason.PERSISTENCE_UNAVAILABLE);
        } finally { observer().afterSql = null; }
        assertThat(attempts).hasValue(2);
        assertThat(attemptExecution(first)).isEqualTo("CANCELLED");
        assertThat(attemptExecution(last.attemptId())).isEqualTo("IN_PROGRESS");
        var firstReceipt = stopAttemptReceipt(first);
        assertThat(stopAttemptActors(first)).containsExactly(ownerId.toString());

        var replacement = assignmentParticipant();
        grant(replacement.id(), "ASSIGNMENT_CREATE", "ASSIGNMENT_REVOKE");
        authenticate(username);
        var transfer = administration.transfer(new AssignmentAdministration.Command(
                original.assignmentId(), publication.version() + 1, UUID.randomUUID()), replacement.id(), Set.of());
        assertStopFailure(() -> asAssignmentOperator(original), AssignmentPublicationException.Reason.UNAVAILABLE);
        var continuation = new AssignmentStop.Command(original.assignmentId(), UUID.randomUUID(), transfer.version(),
                original.operation(), null, AssignmentStop.Reason.VERIFIED_TECHNICAL_FAILURE, true);
        var restarted = applicationContext.getAutowireCapableBeanFactory().createBean(AssignmentStopServiceImpl.class);
        assertStopFailure(() -> asOperator(restarted, replacement.name(), continuation), AssignmentPublicationException.Reason.FORBIDDEN);
        grant(replacement.id(), "ATTEMPT_EMERGENCY_CANCEL");
        assertThat(count("assignment_stop_commands")).isEqualTo(1);

        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var firstWorker = new AtomicReference<Thread>();
        var resumer = new AtomicReference<Thread>();
        var progressWrites = new AtomicInteger();
        var acknowledgementLost = new AtomicBoolean();
        String checkpoint = cancelFirst ? "INSERT INTO assignment_stop_attempts" : "INSERT INTO attempt_submission";
        observer().afterSql = (statement, connection) -> {
            if (Thread.currentThread() == resumer.get() && statement.contains("UPDATE assignment_stop_commands SET last_attempt_id"))
                progressWrites.incrementAndGet();
            if (Thread.currentThread() == firstWorker.get() && statement.contains(checkpoint)) {
                reached.countDown();
                awaitAssignmentGate(release);
            }
        };
        observer().afterCommit = connection -> {
            if (Thread.currentThread() == resumer.get() && progressWrites.get() == 2
                    && acknowledgementLost.compareAndSet(false, true))
                throw new SQLException("Lost acknowledgement after completing the resumed bulk operation", "08006");
        };
        Runnable resume = () -> {
            resumer.set(Thread.currentThread());
            assertStopFailure(() -> asOperator(restarted, replacement.name(), continuation),
                    AssignmentPublicationException.Reason.PERSISTENCE_UNAVAILABLE);
        };
        var command = submission(last);
        Runnable submit = () -> {
            if (cancelFirst) {
                assertThatThrownBy(() -> submitAssignment(pupil, command))
                        .isInstanceOfSatisfying(AttemptSubmissionException.class, failure ->
                                assertThat(failure.reason()).isEqualTo(AttemptSubmissionException.Reason.INACTIVE));
            } else {
                submitAssignment(pupil, command);
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var winner = pool.submit(() -> {
                firstWorker.set(Thread.currentThread());
                (cancelFirst ? resume : submit).run();
            });
            assertThat(reached.await(20, TimeUnit.SECONDS)).isTrue();
            var waiter = pool.submit(cancelFirst ? submit : resume);
            awaitAssignmentLock("attempt_lifecycle_state", waiter);
            assertThat(attemptExecution(last.attemptId())).isEqualTo("IN_PROGRESS");
            release.countDown();
            winner.get(20, TimeUnit.SECONDS);
            waiter.get(20, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
            observer().reset();
        }
        assertThat(acknowledgementLost).isTrue();
        var outcome = new AssignmentStop.Outcome(transfer.version() + 1, true, cancelFirst ? 2 : 1, cancelFirst ? 0 : 1);
        assertThat(asOperator(restarted, replacement.name(), continuation)).isEqualTo(outcome);
        assertThat(asOperator(restarted, replacement.name(), continuation)).isEqualTo(outcome);
        var changedReason = new AssignmentStop.Command(original.assignmentId(), continuation.commandId(), transfer.version(),
                original.operation(), null, original.reason(), true);
        assertStopFailure(() -> asOperator(restarted, replacement.name(), changedReason), AssignmentPublicationException.Reason.CONFLICT);
        assertThat(count("assignment_stop_commands")).isEqualTo(2);
        assertThat(count("assignment_stop_attempts")).isEqualTo(2);
        assertThat(stopAttemptReceipt(first)).isEqualTo(firstReceipt);
        assertThat(stopAttemptReceipt(last.attemptId())).containsEntry("root_id", firstReceipt.get("root_id"))
                .containsEntry("cancelled", cancelFirst);
        assertThat(stopAttemptActors(first)).containsExactly(ownerId.toString());
        assertThat(stopAttemptActors(last.attemptId()))
                .containsExactlyElementsOf(cancelFirst ? List.of(replacement.id().toString()) : List.of());
        assertThat(stopAttemptReasons(first)).containsExactly(original.reason().name());
        assertThat(stopAttemptReasons(last.attemptId()))
                .containsExactlyElementsOf(cancelFirst ? List.of(continuation.reason().name()) : List.of());
        assertThat(attemptExecution(last.attemptId())).isEqualTo(cancelFirst ? "CANCELLED" : "SUBMITTED");
        assertThat(cancellationTraces(last.attemptId())).isEqualTo(cancelFirst ? 1 : 0);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_submission WHERE attempt_id=UUID_TO_BIN(?)",
                Integer.class, last.attemptId().toString())).isEqualTo(cancelFirst ? 0 : 1);
        assertThat(stopAudits(original.assignmentId(), "CANCEL_ASSIGNMENT")).isEqualTo(1);
        assertThat(stopAudits(original.assignmentId(), "RESUME_ASSIGNMENT_CANCELLATION")).isEqualTo(1);
        var afterCompletion = new AssignmentStop.Command(original.assignmentId(), UUID.randomUUID(),
                outcome.version(), original.operation(), null, original.reason(), true);
        assertStopFailure(() -> asOperator(restarted, replacement.name(), afterCompletion), AssignmentPublicationException.Reason.CONFLICT);
    }

    private static void assertStopFailure(Runnable action, AssignmentPublicationException.Reason expected) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AssignmentPublicationException.class,
                failure -> assertThat(failure.reason()).isEqualTo(expected));
    }

    private Map<String, Object> stopAttemptReceipt(UUID attempt) {
        return sql.queryForMap("""
                SELECT BIN_TO_UUID(stop_id) root_id,cancelled,state_version,BIN_TO_UUID(audit_id) audit_id
                FROM assignment_stop_attempts WHERE attempt_id=UUID_TO_BIN(?)
                """, attempt.toString());
    }

    private List<String> stopAttemptActors(UUID attempt) {
        return sql.queryForList("""
                SELECT BIN_TO_UUID(actor_id) FROM execution_audit_fact
                WHERE resource_id=UUID_TO_BIN(?) AND operation='CANCEL_ATTEMPT'
                """, String.class, attempt.toString());
    }

    private List<String> stopAttemptReasons(UUID attempt) {
        return sql.queryForList("""
                SELECT c.reason_code FROM assignment_stop_attempts a
                JOIN execution_audit_fact f ON f.fact_id=a.audit_id
                JOIN assignment_stop_commands c ON c.id=f.correlation_id
                WHERE a.attempt_id=UUID_TO_BIN(?)
                """, String.class, attempt.toString());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void cancellationReconcilesTheSameCommandAfterAnUnknownCommit(boolean committed) {
        var anna = assignmentParticipant();
        var publication = publishAssignment(prepared(), anna.id(), personal(), new Availability(null, null), null);
        var active = withAssignmentParticipant(anna, assignmentCommand(publication, "unknown-stop-start"));
        grant(ownerId, "ATTEMPT_EMERGENCY_CANCEL");
        var cancel = stopCommand(publication, AssignmentStop.Operation.CANCEL_ONE, active.attemptId());
        var receiptWritten = new AtomicBoolean();
        var commitReached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO assignment_stop_attempts")) receiptWritten.set(true);
        };
        if (committed) {
            observer().afterCommit = connection -> {
                if (receiptWritten.get() && commitReached.compareAndSet(false, true))
                    throw new SQLException("Lost commit acknowledgement", "08006");
            };
        } else {
            observer().beforeCommit = connection -> {
                if (receiptWritten.get() && commitReached.compareAndSet(false, true)) {
                    connection.rollback();
                    throw new SQLException("Unknown commit after server rolled back", "08006");
                }
            };
        }
        try {
            assertThatThrownBy(() -> asAssignmentOperator(cancel)).isInstanceOfSatisfying(AssignmentPublicationException.class,
                    failure -> assertThat(failure.reason()).isEqualTo(AssignmentPublicationException.Reason.PERSISTENCE_UNAVAILABLE));
        } finally { observer().reset(); }
        assertThat(receiptWritten).isTrue();
        assertThat(commitReached).isTrue();
        assertThat(attemptExecution(active.attemptId())).isEqualTo(committed ? "CANCELLED" : "IN_PROGRESS");
        assertThat(count("assignment_stop_attempts")).isEqualTo(committed ? 1 : 0);
        assertThat(asAssignmentOperator(cancel)).isEqualTo(new AssignmentStop.Outcome(publication.version(), true, 1, 0));
        assertThat(attemptExecution(active.attemptId())).isEqualTo("CANCELLED");
        assertThat(count("assignment_stop_attempts")).isEqualTo(1);
        assertThat(cancellationTraces(active.attemptId())).isEqualTo(1);
        assertThat(stopAudits(active.attemptId(), "CANCEL_ATTEMPT")).isEqualTo(1);
    }

    @Test void singleStopJoinsAnOuterRollbackAndBulkRequiresItsOwnTransaction() {
        var anna = assignmentParticipant();
        var publication = publishAssignment(prepared(), anna.id(), personal(), new Availability(null, null), null);
        var active = withAssignmentParticipant(anna, assignmentCommand(publication, "caller-stop-start"));
        grant(ownerId, "ASSIGNMENT_REVOKE", "ATTEMPT_EMERGENCY_CANCEL");
        var single = stopCommand(publication, AssignmentStop.Operation.CANCEL_ONE, active.attemptId());
        var bulk = stopCommand(publication, AssignmentStop.Operation.CANCEL_ALL, null);
        tx.executeWithoutResult(status -> {
            assertThatThrownBy(() -> asAssignmentOperator(bulk)).isInstanceOfSatisfying(AssignmentPublicationException.class,
                    failure -> assertThat(failure.reason()).isEqualTo(AssignmentPublicationException.Reason.UNSUPPORTED_TRANSACTION));
            assertThat(asAssignmentOperator(single).cancelledCount()).isEqualTo(1);
            assertThat(attemptExecution(active.attemptId())).isEqualTo("CANCELLED");
            status.setRollbackOnly();
        });
        assertThat(attemptExecution(active.attemptId())).isEqualTo("IN_PROGRESS");
        assertThat(count("assignment_stop_attempts")).isZero();
        assertThat(count("assignment_stop_commands")).isZero();
        assertThat(stopAudits(active.attemptId(), "CANCEL_ATTEMPT")).isZero();
        assertThat(asAssignmentOperator(single).cancelledCount()).isEqualTo(1);
    }

    private AttemptSubmissionService.Command submission(AttemptStartService.Result active) {
        return new AttemptSubmissionService.Command(active.attemptId(), active.stateVersion(), true, CommandReceipt.Key.from("assigned-submit"));
    }

    private void submitAssignment(AssignmentParticipant participant, AttemptSubmissionService.Command command) {
        authenticate(participant.name());
        try { submissions.submit(command); }
        finally { SecurityContextHolder.clearContext(); }
    }

    private String attemptExecution(UUID attempt) {
        return sql.queryForObject("SELECT execution_state FROM attempt_lifecycle_state WHERE attempt_id=UUID_TO_BIN(?)",
                String.class, attempt.toString());
    }

    private int cancellationTraces(UUID attempt) {
        return sql.queryForObject("SELECT COUNT(*) FROM attempt_trace_event WHERE attempt_id=UUID_TO_BIN(?) AND event_type='ATTEMPT_CANCELLED'",
                Integer.class, attempt.toString());
    }

    private int stopAudits(UUID resource, String operation) {
        return sql.queryForObject("SELECT COUNT(*) FROM execution_audit_fact WHERE resource_id=UUID_TO_BIN(?) AND operation=?",
                Integer.class, resource.toString(), operation);
    }

    @Test void practiceDoesNotExposeHintsOrImmediateGradesToAnAuthorTakingAnAssignment() {
        grant(ownerId, "ATTEMPT_READ", "ATTEMPT_CREATE");
        var question = draft(QuestionType.TRUE_FALSE);
        tx.executeWithoutResult(status -> questions.findById(question).orElseThrow().setHint("Private authored hint"));
        var revision = publish(0, List.of(question));
        binding.bind(quizId, revision);
        var assignment = publishAssignment(revision, ownerId, personal(), new Availability(null, null), null);
        var attempt = starts.startAssignment(assignmentCommand(assignment, "assigned")).attemptId();
        var facts = tx.execute(status -> readFacts.read(attempt, AttemptReadFactsService.Purpose.ACCEPT_RESPONSE));
        var item = facts.form().items().get(0).id();
        assertThat(facts.visible(item)).isTrue();
        assertThat(facts.revision().items().get(0).question().hint()).isEqualTo("Private authored hint");
        var before = count("attempt_trace_event");
        var request = new PracticeHintService.Command(attempt, item, 1, CommandReceipt.Key.from("assigned-hint"));
        assertThatThrownBy(() -> hints.request(request))
                .isInstanceOfSatisfying(uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException.class,
                        failure -> assertThat(failure.reason().name()).isEqualTo("NOT_FOUND"));
        assertThat(count("attempt_trace_event")).isEqualTo(before);
        var answer = new ResponseAcceptanceService.Command(attempt, item, 1, CommandReceipt.Key.from("assigned-answer"),
                QuestionType.TRUE_FALSE, JSON.createObjectNode().put("answer", true));
        assertThat(responseAcceptance.accept(answer).feedback()).isNull();
        assertThat(responseAcceptance.accept(answer).feedback()).isNull();
        assertThat(count("attempt_accepted_response")).isOne();
        assertThat(count("attempt_practice_feedback")).isZero();
    }

    @Test void formalD38StartsWithCapturedPolicyFormAndDeadlineAndReplaysItsOriginalBinding() throws Exception {
        var anna = assignmentParticipant();
        var revision = formalBank();
        var publication = publishFormal(revision, List.of(anna.id()), 1, 0, null);
        var command = assignmentCommand(publication, "d38-first-start");
        var result = asEntrant(randomStarts(), anna, command);
        assertAssignmentBinding(result, publication, anna.id());
        var form = tx.execute(s -> formRepository.findByIds(ownerId, List.of(result.formId())).get(0));
        assertThat(form.items()).hasSize(20).extracting(FixedForm.Item::sourceItemId).doesNotHaveDuplicates();
        assertThat(sql.queryForObject("SELECT BIN_TO_UUID(current_item_id) FROM attempt_navigation", String.class))
                .isEqualTo(form.items().get(0).id().toString());
        var stored = tx.execute(s -> {
            var id = sql.queryForObject("SELECT BIN_TO_UUID(policy_snapshot_id) FROM attempt_trace_stream", String.class);
            return snapshots.readCurrent(ownerId, UUID.fromString(id)).resolution();
        });
        var policy = stored.policy();
        assertThat(stored.preset()).isEqualTo(FormalExamPolicy.REFERENCE);
        assertThat(policy.questionSelection().configuration()).isEqualTo(Configuration.randomCount(20));
        var selectionEvidence = tx.execute(s -> formRepository.findSelection(ownerId, result.formId()).orElseThrow());
        assertThat(selectionEvidence.configuration()).isEqualTo(Configuration.randomCount(20));
        assertThat(selectionEvidence.allocation()).isNull();
        assertThat(policy.delivery().mode()).isEqualTo(DeliveryMode.ONE_AT_A_TIME);
        assertThat(policy.navigation()).isEqualTo(new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, false, false)));
        assertThat(policy.results().passThresholdBasisPoints()).isEqualTo(7_000);
        assertThat(policy.review().availability()).isEqualTo(ReviewAvailability.DISABLED);
        assertThat(policy.disclosure().rules()).allMatch(rule -> rule.when() == ReleaseMoment.NEVER);
        var timing = timingRow(result.attemptId());
        assertThat(timing.effectiveDeadline()).isEqualTo(clock.instant().plusSeconds(1_800));
        assertThat(timing.policy().overallDeadline()).isEqualTo(formalClose());
        var captured = publication.captured().snapshot().definition().policy().formalExam();
        assertThat(captured.release().rule().schedule().instant()).isEqualTo(formalClose());
        var next = publishFormal(revision, List.of(anna.id()), 1, 0, publication);
        var afterReplacement = targetSnapshot();
        clock.at(formalClose());
        assertThat(asEntrant(restarted(), anna, command))
                .isEqualTo(new AttemptStartService.Result(result.attemptId(), result.formId(), revision, result.stateVersion(), true));
        assertThatThrownBy(() -> asEntrant(randomStarts(), anna, assignmentCommand(next, "d38-first-start")))
                .isInstanceOfSatisfying(AttemptStartException.class, error -> assertThat(error.reason()).isEqualTo(CONFLICT));
        denied(() -> asEntrant(randomStarts(), anna, assignmentCommand(next, "now-closed")), ENTRY_CLOSED);
        assertThat(targetSnapshot()).isEqualTo(afterReplacement);
        changeAssignmentAccess(publication, "can_start", false);
        denied(() -> asEntrant(restarted(), anna, command), ACCESS_DENIED);
    }

    @Test void rosteredLearnerResumesCapturedExamAfterRepublicationAndRevokeThenSeesOnlyReleasedScore() {
        var anna = formalParticipant();
        var roster = List.of(anna.id());
        var revision = formalBooleanBank();
        var publication = publishFormal(revision, roster, 1, 0, null);
        var start = asEntrant(randomStarts(), anna, assignmentCommand(publication, "learner-first"));
        authenticate(anna.name());
        var initial = delivery.read(start.attemptId());
        assertThat(initial.form().items()).hasSize(1);
        assertThat(initial.form().id()).isEqualTo(start.formId());

        authenticate(username);
        var replacement = publishFormal(correctFormalBank(revision), roster, 1, 0, publication);
        grant(ownerId, "ASSIGNMENT_REVOKE");
        asAssignmentOperator(stopCommand(replacement, AssignmentStop.Operation.REVOKE, null));
        denied(() -> asEntrant(randomStarts(), anna, assignmentCommand(replacement, "learner-new")), ACCESS_DENIED);
        authenticate(anna.name());
        var resumed = delivery.read(start.attemptId());
        assertThat(resumed.form()).isEqualTo(initial.form());
        assertThat(resumed.navigation()).isEqualTo(initial.navigation());
        var answer = formalAnswer(resumed);
        var accepted = responseAcceptance.accept(answer);
        assertThat(accepted.feedback()).isNull();
        assertThat(responseAcceptance.accept(answer).acceptedResponseId()).isEqualTo(accepted.acceptedResponseId());
        var move = new NavigationService.NextCommand(start.attemptId(), accepted.stateVersion(), resumed.navigation().version(),
                CommandReceipt.Key.from("learner-next"), null);
        var next = navigation.next(move);
        assertThat(next.formItemId()).isNotEqualTo(resumed.form().items().get(0).id());
        assertThat(delivery.read(start.attemptId()).form().items()).singleElement()
                .satisfies(item -> assertThat(item.id()).isEqualTo(next.formItemId()));
        var submit = new AttemptSubmissionService.Command(start.attemptId(), next.stateVersion(), true,
                CommandReceipt.Key.from("learner-submit"));
        var submitted = submissions.submit(submit);
        assertThat(submissions.submit(submit).submissionId()).isEqualTo(submitted.submissionId());
        assertAssignmentBinding(start, publication, anna.id());
        assertThat(count("attempt_assignment_start_binding")).isOne();
        assertThat(count("attempt_accepted_response")).isOne();
        assertThat(count("attempt_submission")).isOne();

        var grade = grades.finalizeSubmission(submitted.submissionId());
        var release = publication.captured().snapshot().definition().policy().formalExam().release();
        scheduledRelease.register(submitted.submissionId(), grade.id(), release.configurationId());
        clock.at(formalClose().minusSeconds(1));
        assertThat(scheduledRelease.execute(submitted.submissionId()).outcome())
                .isEqualTo(ScheduledResultReleaseService.Outcome.NOT_DUE);
        var beforeRelease = tx.execute(s -> participantResults.read(readFacts.read(start.attemptId(),
                AttemptReadFactsService.Purpose.PARTICIPANT_VIEW)));
        assertThat(beforeRelease).isEmpty();
        clock.at(formalClose());
        assertThat(scheduledRelease.execute(submitted.submissionId()).outcome())
                .isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
        var visible = tx.execute(s -> participantResults.read(readFacts.read(start.attemptId(),
                AttemptReadFactsService.Purpose.PARTICIPANT_VIEW))).orElseThrow();
        assertThat(visible.totalScore()).isEqualTo(new uk.gegc.quizmaker.features.result.api.dto.ParticipantResultView.Score(1, 20, 500));
        assertThat(visible.items()).isNull();
        assertThat(visible.reviewAvailable()).isNull();
        assertThat(count("attempt_result_release")).isOne();
    }

    @Test void formalPostStartDeniesForeignSubjectMissingPermissionAndMembershipLossWithoutWrites() throws Exception {
        var anna = assignmentParticipant();
        grant(anna.id(), "ATTEMPT_READ");
        var roster = List.of(anna.id());
        var scope = new Scope(ScopeKind.ORGANIZATION, UUID.randomUUID());
        var publication = publishFormalDraft(formalDraft(formalBooleanBank(), roster, 1, 0, null, scope), roster);
        var start = asEntrant(randomStarts(), anna, assignmentCommand(publication, "formal-auth-negatives"));
        authenticate(anna.name());
        var answer = formalAnswer(delivery.read(start.attemptId()));
        var before = targetSnapshot();
        assertThatThrownBy(() -> responseAcceptance.accept(answer)).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                error -> assertThat(error.reason()).isEqualTo(ResponseAcceptanceException.Reason.NOT_FOUND));
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> delivery.read(start.attemptId())).isInstanceOfSatisfying(AttemptDeliveryException.class,
                error -> assertThat(error.reason()).isEqualTo(AttemptDeliveryException.Reason.UNAUTHENTICATED));
        grant(ownerId, "ATTEMPT_CREATE", "ATTEMPT_READ", "QUESTION_UPDATE", "QUIZ_MODERATE");
        authenticate(username);
        formalFormDenied(start.attemptId());
        grant(anna.id(), "ATTEMPT_CREATE");
        changeAssignmentAccess(publication, "member", false);
        authenticate(anna.name());
        formalFormDenied(start.attemptId());
        assertThatThrownBy(() -> responseAcceptance.accept(answer)).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                error -> assertThat(error.reason()).isEqualTo(ResponseAcceptanceException.Reason.NOT_FOUND));
        assertThat(targetSnapshot()).isEqualTo(before);
        changeAssignmentAccess(publication, "member", true);
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_accepted_response")) {
                reached.countDown();
                awaitAssignmentGate(release);
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var accepted = pool.submit(() -> {
                authenticate(anna.name());
                try { return responseAcceptance.accept(answer); }
                finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(reached.await(20, TimeUnit.SECONDS)).isTrue();
            var membershipLoss = pool.submit(() -> changeAssignmentAccess(publication, "member", false));
            awaitAssignmentLock("assignment_start_test_access", membershipLoss);
            assertThat(count("attempt_accepted_response")).isZero();
            release.countDown();
            assertThat(accepted.get(20, TimeUnit.SECONDS).replayed()).isFalse();
            membershipLoss.get(20, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            observer().afterSql = null;
            pool.shutdownNow();
        }
        assertThat(count("attempt_accepted_response")).isOne();
        var committed = targetSnapshot();
        assertThatThrownBy(() -> responseAcceptance.accept(answer)).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                error -> assertThat(error.reason()).isEqualTo(ResponseAcceptanceException.Reason.NOT_FOUND));
        assertThat(targetSnapshot()).isEqualTo(committed);
    }

    @Test void cancelledFormalAttemptRejectsExactAnswerAndNavigationReplays() {
        var anna = formalParticipant();
        var publication = publishFormal(formalBooleanBank(), List.of(anna.id()), 1, 0, null);
        var start = asEntrant(randomStarts(), anna, assignmentCommand(publication, "cancel-formal-replay"));
        authenticate(anna.name());
        var first = delivery.read(start.attemptId());
        var answer = formalAnswer(first);
        var accepted = responseAcceptance.accept(answer);
        var move = new NavigationService.NextCommand(start.attemptId(), accepted.stateVersion(), first.navigation().version(),
                CommandReceipt.Key.from("formal-before-cancel"), null);
        assertThat(navigation.next(move).replayed()).isFalse();
        grant(ownerId, "ATTEMPT_EMERGENCY_CANCEL");
        asAssignmentOperator(stopCommand(publication, AssignmentStop.Operation.CANCEL_ONE, start.attemptId()));
        authenticate(anna.name());
        var committed = targetSnapshot();
        assertThatThrownBy(() -> responseAcceptance.accept(answer)).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                error -> assertThat(error.reason()).isEqualTo(ResponseAcceptanceException.Reason.NOT_FOUND));
        assertThatThrownBy(() -> navigation.next(move)).isInstanceOfSatisfying(NavigationException.class,
                error -> assertThat(error.reason()).isEqualTo(NavigationException.Reason.NOT_FOUND));
        assertThat(targetSnapshot()).isEqualTo(committed);
        assertThat(attemptExecution(start.attemptId())).isEqualTo("CANCELLED");
    }

    @Test void formalPolicyWithoutItsBindingCannotFallBackToPracticeEditorAccess() {
        var anna = assignmentParticipantWithPracticeSourceAccess();
        grant(anna.id(), "ATTEMPT_READ");
        var publication = publishFormal(formalBooleanBank(), List.of(anna.id()), 1, 0, null);
        var start = asEntrant(randomStarts(), anna, assignmentCommand(publication, "formal-missing-binding"));
        authenticate(anna.name());
        assertThat(delivery.read(start.attemptId()).form().id()).isEqualTo(start.formId());
        // Simulate incomplete restored evidence in this disposable catalog. The immutable
        // binding's normal writers cannot delete it, and its trigger remains installed.
        assertThat(count("attempt_assignment_start_binding")).isOne();
        truncateFixtureTables("attempt_assignment_start_binding");
        assertThat(count("attempt_assignment_start_binding")).isZero();
        formalFormDenied(start.attemptId());
    }

    private void formalFormDenied(UUID attemptId) {
        assertThatThrownBy(() -> delivery.read(attemptId)).isInstanceOfSatisfying(AttemptDeliveryException.class,
                error -> assertThat(error.reason()).isEqualTo(AttemptDeliveryException.Reason.NOT_FOUND));
    }

    private ResponseAcceptanceService.Command formalAnswer(AttemptDeliveryService.View view) {
        var item = view.form().items().get(0);
        assertThat(item.type()).isEqualTo(QuestionType.TRUE_FALSE);
        return new ResponseAcceptanceService.Command(view.attemptId(), item.id(), view.stateVersion(),
                CommandReceipt.Key.from("formal-boolean-answer"), item.type(), JSON.createObjectNode().put("answer", true));
    }

    @Test void formalPersonalLimitAndCooldownFollowTheAssignmentWhileEachAttemptKeepsItsVersion() {
        var anna = assignmentParticipantWithPracticeSourceAccess();
        var boris = assignmentParticipant();
        var roster = List.of(anna.id(), boris.id());
        var revision = formalBank();
        var draft = publishFormal(revision, roster, 1, 0, null);
        var first = publishFormal(revision, roster, 3, 3600, draft);
        denied(() -> asEntrant(randomStarts(), anna, assignmentCommand(draft, "old-terms")), STALE_PUBLICATION);
        var a = asEntrant(randomStarts(), anna, assignmentCommand(first, "anna-A"));
        assertAssignmentBinding(a, first, anna.id());
        clock.at(StartClock.INITIAL.plusSeconds(1_200));
        finishFormal(anna, a, "formal-submit-A");
        clock.at(StartClock.INITIAL.plusSeconds(6_000));
        var b = asEntrant(randomStarts(), anna, assignmentCommand(first, "anna-B"));
        var correctedRevision = correctFormalBank(revision);
        var replacement = publishFormal(correctedRevision, roster, 3, 3600, first);
        assertAssignmentBinding(b, first, anna.id());
        denied(() -> asEntrant(randomStarts(), anna, assignmentCommand(replacement, "anna-C")), ACTIVE_ATTEMPT);
        var secondTerminal = StartClock.INITIAL.plusSeconds(7_200);
        clock.at(secondTerminal);
        finishFormal(anna, b, "formal-submit-B");
        var nextEligible = secondTerminal.plusSeconds(3_600);
        clock.at(nextEligible.minusSeconds(1));
        var request = assignmentCommand(replacement, "anna-C");
        assertThatThrownBy(() -> asEntrant(randomStarts(), anna, request)).isInstanceOfSatisfying(
                AttemptStartException.class, error -> {
                    assertThat(error.reason()).isEqualTo(COOLDOWN);
                    assertThat(error.nextEligibleAt()).isEqualTo(nextEligible);
                });
        clock.at(nextEligible);
        var last = asEntrant(randomStarts(), anna, request);
        assertAssignmentBinding(last, replacement, anna.id());
        finishFormal(anna, last, "formal-submit-C");
        assertThatThrownBy(() -> asEntrant(randomStarts(), anna, assignmentCommand(replacement, "anna-D")))
                .isInstanceOfSatisfying(AttemptStartException.class, error -> {
                    assertThat(error.reason()).isEqualTo(LIMIT_EXHAUSTED);
                    assertThat(error.nextEligibleAt()).isNull();
                });
        assertAssignmentBinding(asEntrant(randomStarts(), boris, assignmentCommand(replacement, "boris-A")), replacement, boris.id());
        authenticate(username);
        var separate = publishFormal(revision, roster, 1, 0, null);
        assertAssignmentBinding(asEntrant(randomStarts(), anna, assignmentCommand(separate, "anna-independent")), separate, anna.id());
        assertThat(count("attempt_assignment_start_binding")).isEqualTo(5);
        assertThat(count("attempt_start_binding")).isZero();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void formalLastAttemptSerializesSameEntrantWhileAnIndependentEntrantCommits(boolean sameKey) throws Exception {
        var entrants = java.util.stream.Stream.of(assignmentParticipant(), assignmentParticipant())
                .sorted(Comparator.comparing(entrant -> entrant.id().toString())).toList();
        // The peer's receipt key sorts in the gap before the holder's key.
        var boris = entrants.get(0);
        var anna = entrants.get(1);
        var publication = publishFormal(formalBank(), List.of(anna.id(), boris.id()), 1, 0, null);
        var original = assignmentCommand(publication, "formal-last-A");
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = new AtomicBoolean(true);
        var pool = Executors.newFixedThreadPool(3);
        try {
            observer().afterSql = (statement, connection) -> {
                if (statement.contains("INSERT INTO attempt_assignment_start_binding") && first.getAndSet(false)) {
                    reached.countDown();
                    awaitAssignmentGate(release);
                }
            };
            var held = pool.submit(() -> asEntrant(randomStarts(), anna, original));
            assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
            var contender = pool.submit(() -> {
                if (sameKey) return asEntrant(randomStarts(), anna, original);
                denied(() -> asEntrant(randomStarts(), anna, assignmentCommand(publication, "formal-last-B")), ACTIVE_ATTEMPT);
                return null;
            });
            awaitAssignmentLock("attempt_formal_assignment_allowance_guard", contender);
            var peer = pool.submit(() -> asEntrant(randomStarts(), boris, assignmentCommand(publication, "formal-peer")));
            try {
                assertAssignmentBinding(peer.get(15, TimeUnit.SECONDS), publication, boris.id());
            } catch (TimeoutException timeout) {
                var waits = admin.queryForList("""
                        SELECT l.OBJECT_NAME, l.INDEX_NAME, l.LOCK_MODE
                        FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                        WHERE l.OBJECT_SCHEMA=?
                        """, schema);
                throw new AssertionError("Independent formal entrant did not commit. Lock waits: " + waits, timeout);
            }
            assertThat(count("attempt_assignment_start_binding")).isOne();
            release.countDown();
            var winner = held.get(20, TimeUnit.SECONDS);
            var retried = contender.get(20, TimeUnit.SECONDS);
            if (sameKey) {
                assertThat(retried.replayed()).isTrue();
                assertThat(retried.attemptId()).isEqualTo(winner.attemptId());
            }
            assertThat(count("attempt_assignment_start_binding")).isEqualTo(2);
            assertThat(count("attempt_command_receipt")).isEqualTo(2);
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void formalFirstStartAndSettingsCorrectionSerializeAtThePublicationHead(boolean publicationFirst) throws Exception {
        var anna = assignmentParticipant();
        var roster = List.of(anna.id());
        var revision = formalBank();
        var initial = publishFormal(revision, roster, 1, 0, null);
        var correction = formalDraft(revision, roster, 3, 3600, initial);
        var original = assignmentCommand(initial, "formal-start-publish-race");
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var gateSql = publicationFirst ? "UPDATE assignment_publication_heads" : "INSERT INTO attempt_assignment_start_binding";
        var pool = Executors.newFixedThreadPool(2);
        try {
            observer().afterSql = (statement, connection) -> {
                if (statement.contains(gateSql)) {
                    reached.countDown();
                    awaitAssignmentGate(release);
                }
            };
            if (publicationFirst) {
                var published = pool.submit(() -> publishFormalDraftAsOwner(correction, roster));
                assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
                var waiting = pool.submit(() -> denied(() -> asEntrant(randomStarts(), anna, original), STALE_PUBLICATION));
                awaitAssignmentLock("assignment_publication_heads", waiting);
                release.countDown();
                var next = published.get(20, TimeUnit.SECONDS);
                waiting.get(20, TimeUnit.SECONDS);
                assertNoTargetRows();
                assertAssignmentBinding(asEntrant(randomStarts(), anna, assignmentCommand(next, "formal-start-publish-race")), next, anna.id());
            } else {
                var started = pool.submit(() -> asEntrant(randomStarts(), anna, original));
                assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
                var waiting = pool.submit(() -> assertThatThrownBy(() -> publishFormalDraftAsOwner(correction, roster))
                        .isInstanceOfSatisfying(AssignmentPublicationException.class, error -> assertThat(error.finding())
                                .isEqualTo(AssignmentPublicationException.FormalFinding.ATTEMPT_POLICY_FIXED)));
                awaitAssignmentLock("assignment_publication_heads", waiting);
                release.countDown();
                assertAssignmentBinding(started.get(20, TimeUnit.SECONDS), initial, anna.id());
                waiting.get(20, TimeUnit.SECONDS);
                assertThat(assignments.current(initial.captured().snapshot().assignmentId()).orElseThrow().captured()).isEqualTo(initial.captured());
            }
            assertThat(count("attempt_assignment_start_binding")).isOne();
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void formalCommitAcknowledgementLossReconcilesTheExactOriginalCommand(boolean committed) {
        var anna = assignmentParticipant();
        var publication = publishFormal(formalBank(), List.of(anna.id()), 1, 0, null);
        var request = assignmentCommand(publication, "formal-uncertain");
        var reached = new AtomicBoolean();
        var written = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("UPDATE attempt_command_receipt SET")) written.set(true);
        };
        if (committed) observer().afterCommit = connection -> {
            if (written.get()) { reached.set(true); throw new SQLException("Synthetic lost acknowledgement", "08006"); }
        };
        else observer().beforeCommit = connection -> {
            if (written.get()) { connection.rollback(); reached.set(true); throw new SQLException("Synthetic lost acknowledgement", "08006"); }
        };
        try {
            denied(() -> asEntrant(randomStarts(), anna, request), UNKNOWN_OUTCOME);
            assertThat(reached).isTrue();
        } finally {
            observer().reset();
        }
        if (committed) assertThat(count("attempt_assignment_start_binding")).isOne();
        else assertNoTargetRows();
        var recovered = asEntrant(randomStarts(), anna, request);
        assertThat(recovered.replayed()).isEqualTo(committed);
        assertAssignmentBinding(recovered, publication, anna.id());
        assertThat(count("attempt_assignment_start_binding")).isOne();
        assertThat(count("attempt_command_receipt")).isOne();
    }

    @Test void formalRollbackAfterBindingSpendsNothingAndLeavesSharedTermsEditable() {
        var anna = assignmentParticipant();
        var roster = List.of(anna.id());
        var revision = formalBank();
        var publication = publishFormal(revision, roster, 1, 0, null);
        var request = assignmentCommand(publication, "formal-write-failure");
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_assignment_start_binding")) {
                reached.set(true);
                throw new SQLException("Synthetic error after the formal start binding", "HY000");
            }
        };
        try { denied(() -> asEntrant(randomStarts(), anna, request), PERSISTENCE_UNAVAILABLE); }
        finally { observer().reset(); }
        assertThat(reached).isTrue();
        assertNoTargetRows();
        tx.executeWithoutResult(status -> {
            var retried = asEntrant(randomStarts(), anna, request);
            assertThat(retried.replayed()).isFalse();
            assertAssignmentBinding(retried, publication, anna.id());
            status.setRollbackOnly();
        });
        assertNoTargetRows();
        var corrected = publishFormal(revision, roster, 2, 3600, publication);
        denied(() -> asEntrant(randomStarts(), anna, request), STALE_PUBLICATION);
        assertAssignmentBinding(asEntrant(randomStarts(), anna, assignmentCommand(corrected, "formal-write-failure")), corrected, anna.id());
    }

    @Test void formalAdmissionChecksCurrentOrganizationAndRejectsUnclassifiedBindings() {
        var anna = assignmentParticipant();
        var boris = assignmentParticipant();
        var outsider = assignmentParticipant();
        var roster = List.of(anna.id(), boris.id());
        var revision = formalBank();
        var scope = new Scope(ScopeKind.ORGANIZATION, UUID.randomUUID());
        var publication = publishFormalDraft(formalDraft(revision, roster, 1, 0, null, scope), roster);
        var request = assignmentCommand(publication, "formal-current-access");
        changeAssignmentAccess(publication, "member", false);
        denied(() -> asEntrant(randomStarts(), anna, request), ACCESS_DENIED);
        changeAssignmentAccess(publication, "member", true);
        grantAssignment(publication, outsider.id());
        denied(() -> asEntrant(randomStarts(), outsider, request), ACCESS_DENIED);
        assertNoTargetRows();
        assertAssignmentBinding(asEntrant(randomStarts(), anna, request), publication, anna.id());

        // Simulate pre-upgrade evidence lacking classification. The older supported writer
        // never created formal attempts; a missing binding field must not imply an empty history.
        var otherAttempt = starts.start(command(revision, AnswerOrder.AUTHORED, "unclassified-evidence"));
        var snapshot = publication.captured().snapshot();
        sql.update("""
                INSERT INTO attempt_assignment_start_binding (attempt_id, assignment_id, assignment_version_id)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?))
                """, otherAttempt.attemptId().toString(), snapshot.assignmentId().toString(), snapshot.id().toString());
        var before = targetSnapshot();
        denied(() -> asEntrant(randomStarts(), boris, assignmentCommand(publication, "unclassified-history")), ELIGIBILITY_UNAVAILABLE);
        assertThat(targetSnapshot()).isEqualTo(before);
    }

    @Test void formalCancellationKeepsTheStartConsumedAndStartsCooldownAtCancellation() {
        var anna = assignmentParticipant();
        var publication = publishFormal(formalBank(), List.of(anna.id()), 2, 600, null);
        grant(ownerId, "ATTEMPT_EMERGENCY_CANCEL");
        var first = asEntrant(randomStarts(), anna, assignmentCommand(publication, "formal-cancel-A"));
        var cancelledAt = StartClock.INITIAL.plusSeconds(60);
        clock.at(cancelledAt);
        asAssignmentOperator(stopCommand(publication, AssignmentStop.Operation.CANCEL_ONE, first.attemptId()));
        assertThat(attemptExecution(first.attemptId())).isEqualTo("CANCELLED");
        var next = assignmentCommand(publication, "formal-cancel-B");
        clock.at(cancelledAt.plusSeconds(599));
        assertThatThrownBy(() -> asEntrant(randomStarts(), anna, next)).isInstanceOfSatisfying(AttemptStartException.class,
                error -> {
                    assertThat(error.reason()).isEqualTo(COOLDOWN);
                    assertThat(error.nextEligibleAt()).isEqualTo(cancelledAt.plusSeconds(600));
                });
        clock.at(cancelledAt.plusSeconds(600));
        var second = asEntrant(randomStarts(), anna, next);
        finish(second.attemptId());
        denied(() -> asEntrant(randomStarts(), anna, assignmentCommand(publication, "formal-cancel-C")), LIMIT_EXHAUSTED);
        assertThat(count("attempt_assignment_start_binding")).isEqualTo(2);
    }

    @Test void formalDelayedExpiryStartsCooldownAtTheSavedDeadline() {
        var anna = assignmentParticipant();
        var publication = publishFormal(formalBank(), List.of(anna.id()), 2, 600, null);
        var first = asEntrant(randomStarts(), anna, assignmentCommand(publication, "formal-expiry-first"));
        var deadline = StartClock.INITIAL.plus(Duration.ofMinutes(30));
        assertThat(timingRow(first.attemptId()).effectiveDeadline()).isEqualTo(deadline);

        var processedAt = deadline.plus(Duration.ofMinutes(5));
        clock.at(processedAt);
        SecurityContextHolder.clearContext();
        var expired = expiry.expire(first.attemptId());
        assertThat(expired.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
        assertThat(expired.acknowledgement().attemptId()).isEqualTo(first.attemptId());
        tx.executeWithoutResult(status -> {
            assertThat(sql.queryForMap("""
                    SELECT l.execution_state, l.submitted_at, r.recorded_at, s.completion_cause
                    FROM attempt_lifecycle_state l
                    JOIN attempt_expiry_receipt r ON r.attempt_id=l.attempt_id
                    JOIN attempt_submission s ON s.id=r.submission_id AND s.attempt_id=l.attempt_id
                    WHERE l.attempt_id=UUID_TO_BIN(?)
                    """, first.attemptId().toString()))
                    .containsEntry("execution_state", "SUBMITTED")
                    .containsEntry("submitted_at", LocalDateTime.ofInstant(deadline, ZoneOffset.UTC))
                    .containsEntry("recorded_at", LocalDateTime.ofInstant(processedAt, ZoneOffset.UTC))
                    .containsEntry("completion_cause", "EXPIRY");
        });

        var next = assignmentCommand(publication, "formal-expiry-next");
        var nextEligible = deadline.plus(Duration.ofMinutes(10));
        clock.at(nextEligible.minusSeconds(1));
        assertThatThrownBy(() -> asEntrant(randomStarts(), anna, next)).isInstanceOfSatisfying(AttemptStartException.class,
                error -> {
                    assertThat(error.reason()).isEqualTo(COOLDOWN);
                    assertThat(error.nextEligibleAt()).isEqualTo(nextEligible);
                });
        assertThat(count("attempt_assignment_start_binding")).isOne();
        clock.at(nextEligible);
        var second = asEntrant(randomStarts(), anna, next);
        assertThat(second.attemptId()).isNotEqualTo(first.attemptId());
        assertAssignmentBinding(second, publication, anna.id());
        assertThat(count("attempt_assignment_start_binding")).isEqualTo(2);
    }

    @Test void formalHistoryReadsTheEntrantsBindingsWithOneIndexedQueryAcrossHistorySizes(TestReporter reporter) {
        var anna = assignmentParticipant();
        var peers = IntStream.range(0, 4).mapToObj(i -> assignmentParticipant()).toList();
        var roster = new ArrayList<>(peers.stream().map(AssignmentParticipant::id).toList());
        roster.add(anna.id());
        var publication = publishFormal(formalBank(), roster, 6, 0, null);
        finish(asEntrant(randomStarts(), anna, assignmentCommand(publication, "formal-history-0")).attemptId());
        var counts = new ArrayList<Integer>();
        for (int historySize : List.of(1, 3)) {
            if (historySize == 3) {
                for (int i = 0; i < peers.size(); i++) {
                    asEntrant(randomStarts(), peers.get(i), assignmentCommand(publication, "formal-peer-history-" + i));
                }
                finish(asEntrant(randomStarts(), anna, assignmentCommand(publication, "formal-history-extra")).attemptId());
            }
            observer().selects.clear();
            var attempt = asEntrant(randomStarts(), anna, assignmentCommand(publication, "formal-history-" + historySize));
            counts.add(observer().selects.size());
            var historySql = observer().selects.stream().filter(statement -> statement.contains("l.lifecycle_version, l.activity_kind")).toList();
            assertThat(historySql).hasSize(1);
            var assignmentId = publication.captured().snapshot().assignmentId();
            var plan = sql.queryForObject("EXPLAIN ANALYZE " + historySql.get(0), String.class,
                    mysqlUuid(assignmentId), mysqlUuid(anna.id()));
            // The analyzed query also sees the just-committed start. The peers' bindings are
            // present but are outside this assignment/learner range.
            assertThat(plan.lines().filter(line -> line.contains("ix_formal_assignment_participant"))).anySatisfy(
                    line -> assertThat(line).contains("rows=" + (historySize + 1) + " loops=1"));
            finish(attempt.attemptId());
        }
        assertThat(counts).hasSize(2).containsOnly(counts.get(0));
        reporter.publishEntry("formalStartSelectCountsWith1And3PriorStarts", counts.toString());
    }

    private static final String TIMING_API = "/api/v2/attempts/assignments/{assignmentId}/formal/accommodation/";
    private static final String EXAM_DETAILS = "/api/v2/attempts/{attemptId}";
    private static final String INSPECT = EXAM_DETAILS + "/accommodation";

    private MockMvc accommodationMvc(boolean enabled) {
        var env = new org.springframework.mock.env.MockEnvironment().withProperty("quizmaker.attempt-expiry.enabled", "true");
        for (var name : List.of("formal-exam-results", "flat-delivery", "participant-view", "navigation-commands",
                "response-acceptance", "submission")) env.setProperty("quizmaker.attempts." + name + "-enabled", "true");
        env.setProperty("quizmaker.attempts.formal-exam-start-enabled", Boolean.toString(enabled));
        return MockMvcBuilders.standaloneSetup(new AccommodatedExamController(randomStarts(), env),
                        new ParticipantAttemptViewController(participantViews, Optional.empty()),
                        new AccommodationInspectionController(inspections))
                .setControllerAdvice(new PublicPracticeStartErrorHandler(), new ParticipantAttemptViewErrorHandler()).build();
    }

    private ResultActions requestTime(MockMvc mvc, Reference exam, UUID key, String offer) throws Exception {
        var body = JSON.createObjectNode().put("publicationId", exam.snapshotId().toString())
                .put("publicationNumber", exam.assignmentVersion());
        if (offer != null) body.put("offerReference", offer);
        return mvc.perform(post(TIMING_API + (offer == null ? "preview" : "start"), exam.assignmentId())
                        .header("Idempotency-Key", key.toString()).contentType("application/json").content(body.toString()))
                .andExpect(MockMvcResultMatchers.header().string("Cache-Control", "no-store"));
    }

    private static JsonNode okBody(ResultActions response) throws Exception {
        return JSON.readTree(response.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    @Test void accommodationHttpRequiresExplicitAgreementAfterRevocationAndReplaysDuringPause() throws Exception {
        var learner = formalParticipant();
        var exam = publishFormal(formalBooleanBank(), List.of(learner.id()), 1, 0, null);
        var key = UUID.randomUUID();
        var reference = assignmentCommand(exam, key.toString()).publication();
        var grant = extraTime(exam, learner, Code.EXTRA_TIME_50, formalClose());
        var mvc = accommodationMvc(true);
        authenticate(learner.name());
        var preview = okBody(requestTime(mvc, reference, key, null));
        assertThat(preview.at("/timing/nominalSeconds").asInt()).isEqualTo(2700);
        assertThat(preview.path("previousIncreaseEnded").booleanValue()).isFalse();
        assertNoAccommodationStart();

        revokeExtraTime(exam, grant);
        var first = preview.path("offerReference").asText();
        var revised = okBody(requestTime(mvc, reference, key, first));
        assertThat(revised.fieldNames()).toIterable().containsExactlyInAnyOrder("status", "offer");
        assertThat(revised.path("status").asText()).isEqualTo("CONFIRMATION_REQUIRED");
        assertThat(revised.at("/offer/previousIncreaseEnded").booleanValue()).isTrue();
        assertThat(revised.at("/offer/timing/nominalSeconds").asInt()).isEqualTo(1800);
        var next = revised.at("/offer/offerReference").asText();
        assertThat(next).isNotEqualTo(first);
        assertNoAccommodationStart();
        var paused = accommodationMvc(false);
        requestTime(paused, reference, key, next).andExpect(status().isServiceUnavailable())
                .andExpect(MockMvcResultMatchers.header().string("Retry-After", "900"));
        assertNoAccommodationStart();
        var accepted = okBody(requestTime(mvc, reference, key, next));
        assertThat(accepted.path("status").asText()).isEqualTo("STARTED");
        assertThat(accepted.path("timing")).isEqualTo(revised.at("/offer/timing"));
        var id = UUID.fromString(accepted.at("/start/attemptId").asText());
        var replay = okBody(requestTime(paused, reference, key, next));
        assertThat(replay.at("/start/replayed").booleanValue()).isTrue();
        assertThat(replay.at("/start/attemptId").asText()).isEqualTo(id.toString());
        requestTime(mvc, reference, key, first).andExpect(status().isConflict());
        assertThat(count("attempt_assignment_start_binding")).isOne();
        assertThat(count("attempt_accommodation_grant")).isZero();
        var details = okBody(mvc.perform(get(EXAM_DETAILS, id)));
        assertThat(details.path("timingDetails").has("accommodation")).isFalse();
        permitInspection(id, learner.id(), reference);
        authenticate(username);
        var ordinary = okBody(mvc.perform(get(INSPECT, id)));
        assertThat(ordinary.path("source").asText()).isEqualTo("FORMAL_EXAM");
        assertThat(ordinary.has("overlayVersion")).isFalse();
    }

    private void permitInspection(UUID attempt, UUID learner, Reference reference) {
        sql.update("INSERT INTO inspection_test_permission VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), NULL)",
                attempt.toString(), ownerId.toString(), learner.toString(), reference.snapshotId().toString());
    }

    @Test void accommodationHttpShowsTheCapturedCapAfterRevocationAndAuditsScopedSupportOnly() throws Exception {
        var learner = formalParticipant();
        var peer = formalParticipant();
        var exam = publishFormal(formalBooleanBank(), List.of(learner.id(), peer.id()), 1, 0, null);
        var key = UUID.randomUUID();
        var reference = assignmentCommand(exam, key.toString()).publication();
        extraTime(exam, learner, Code.EXTRA_TIME_25, formalClose());
        var grant = extraTime(exam, learner, Code.EXTRA_TIME_50, formalClose());
        clock.at(formalClose().minusSeconds(1500));
        var mvc = accommodationMvc(true);
        authenticate(learner.name());
        var preview = okBody(requestTime(mvc, reference, key, null));
        var timing = preview.get("timing");
        assertThat(timing.fieldNames()).toIterable().containsExactlyInAnyOrder("version", "nominalSeconds",
                "availableSeconds", "deadline", "cappedByClose");
        assertThat(timing.get("availableSeconds").decimalValue()).isEqualByComparingTo("1500");
        assertThat(timing.get("nominalSeconds").asInt()).isEqualTo(2700);
        assertThat(timing.get("cappedByClose").asBoolean()).isTrue();
        var offer = preview.path("offerReference").asText();
        clock.at(clock.instant().plusNanos(123_456_000));
        var start = okBody(requestTime(mvc, reference, key, offer));
        assertThat(start.at("/timing/availableSeconds").decimalValue()).isEqualByComparingTo("1499.876544");
        var id = UUID.fromString(start.at("/start/attemptId").asText());
        revokeExtraTime(exam, grant);
        clock.at(clock.instant().plusSeconds(15));
        var details = okBody(mvc.perform(get(EXAM_DETAILS, id)));
        assertThat(details.at("/timingDetails/accommodation")).isEqualTo(start.path("timing"));
        assertThat(okBody(requestTime(mvc, reference, key, offer)).path("timing")).isEqualTo(start.path("timing"));
        for (var body : List.of(preview, start, details)) {
            assertThat(body.toString()).doesNotContain(grant.grantId().toString(), learner.id().toString(),
                    "APPROVED_ADJUSTMENT", "EXTRA_TIME", "grantVersion", "overlayHash", "reasonCode");
        }
        authenticate(peer.name());
        mvc.perform(get(EXAM_DETAILS, id)).andExpect(status().isNotFound());
        authenticate(username);
        // Grant administration by itself never opens the support route.
        mvc.perform(get(INSPECT, id)).andExpect(status().isNotFound());
        permitInspection(id, learner.id(), reference);
        sql.update("UPDATE inspection_test_permission SET organization_id=UUID_TO_BIN(UUID())");
        var denied = mvc.perform(get(INSPECT, id)).andExpect(status().isNotFound()).andReturn().getResponse();
        assertThat(denied.getContentAsString()).doesNotContain("nominalSeconds", "overlayVersion", learner.id().toString());
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM execution_audit_fact WHERE resource_id=UUID_TO_BIN(?) AND outcome='DENIED'",
                Integer.class, id.toString())).isEqualTo(2);
        sql.update("UPDATE inspection_test_permission SET organization_id=NULL");
        var view = okBody(mvc.perform(get(INSPECT, id)).andExpect(MockMvcResultMatchers.header().string("Cache-Control", "no-store")));
        assertThat(view.fieldNames()).toIterable().containsExactlyInAnyOrder("version", "source", "overlayVersion", "nominalSeconds", "effectiveDeadline");
        assertThat(view.get("overlayVersion").asInt()).isOne();
        assertThat(view.get("source").asText()).isEqualTo("ACCOMMODATION");
        assertThat(view.get("nominalSeconds").asInt()).isEqualTo(2700);
        assertThat(view.get("effectiveDeadline")).isEqualTo(details.at("/timingDetails/effectiveDeadline"));
        assertThat(stopAudits(id, "PROTECTED_INVESTIGATION")).isEqualTo(3);
        assertThatThrownBy(() -> tx.execute(status -> inspections.inspect(id)))
                .isInstanceOfSatisfying(AttemptDeliveryException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(AttemptDeliveryException.Reason.UNAVAILABLE));
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO execution_audit_delivery")) {
                reached.set(true);
                throw new SQLException("Fixture audit failure");
            }
        };
        try {
            var failure = mvc.perform(get(INSPECT, id)).andExpect(status().isServiceUnavailable()).andReturn().getResponse();
            assertThat(failure.getContentAsString()).doesNotContain("overlayVersion", "nominalSeconds", "Fixture audit failure");
        } finally { observer().afterSql = null; }
        assertThat(reached).isTrue();
        assertThat(stopAudits(id, "PROTECTED_INVESTIGATION")).isEqualTo(3);
        assertThat(okBody(mvc.perform(get(INSPECT, id)))).isEqualTo(view);
        sql.update("DELETE FROM inspection_test_permission");
        mvc.perform(get(INSPECT, id)).andExpect(status().isNotFound());
        mvc.perform(get(INSPECT, UUID.randomUUID())).andExpect(status().isNotFound());
        changeAssignmentAccess(exam, "visible", false);
        authenticate(learner.name());
        mvc.perform(get(EXAM_DETAILS, id)).andExpect(status().isNotFound());
        requestTime(mvc, reference, key, offer).andExpect(status().isNotFound());
    }

    @ParameterizedTest
    @CsvSource({"target,FROM attempt_assignment_start_binding b", "captured,FROM attempt_accommodation_grant c"})
    void accommodationInspectionSanitizesJdbcFailuresBeforeTransactionTrace(String method, String query) throws Exception {
        var learner = formalParticipant();
        var exam = publishFormal(formalBooleanBank(), List.of(learner.id()), 1, 0, null);
        var command = assignmentCommand(exam, "inspection-read-failure");
        extraTime(exam, learner, Code.EXTRA_TIME_50, formalClose());
        var offer = asAccommodationActor(learner.name(), () -> starts.previewAccommodatedExam(command));
        var id = accommodated(randomStarts(), learner, command, offer.reference()).start().attemptId();
        permitInspection(id, learner.id(), command.publication());
        var mvc = accommodationMvc(true);
        var deliveries = count("execution_audit_delivery");
        var completion = new AtomicInteger(-1);
        var marker = "synthetic-inspection-driver-diagnostic";
        observer().afterSql = (statement, connection) -> {
            if (!statement.contains(query)) return;
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) { completion.set(status); }
            });
            var failure = assignmentDatabaseFailure(0, marker);
            failure.initCause(new IllegalStateException(marker + "-cause"));
            failure.addSuppressed(new IllegalArgumentException(marker + "-suppressed"));
            failure.setNextException(new SQLException(marker + "-next"));
            throw failure;
        };
        try (var spring = new RequestLogs(org.springframework.transaction.interceptor.TransactionInterceptor.class, Level.TRACE)) {
            var response = mvc.perform(get(INSPECT, id)).andExpect(status().isServiceUnavailable()).andReturn().getResponse();
            assertThat(response.getContentAsString()).doesNotContain(marker, query, "nominalSeconds", "overlayVersion");
            assertThat(completion.get()).isEqualTo(TransactionSynchronization.STATUS_ROLLED_BACK);
            assertThat(spring.events.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("JdbcAccommodationInspectionRepository." + method, "after exception:"));
            spring.assertNoDiagnostics(marker, query, "PreparedStatementCallback");
        } finally {
            observer().reset();
        }
        assertThat(stopAudits(id, "PROTECTED_INVESTIGATION")).isZero();
        assertThat(count("execution_audit_delivery")).isEqualTo(deliveries);
        var retry = okBody(mvc.perform(get(INSPECT, id)));
        assertThat(retry.path("nominalSeconds").asInt()).isEqualTo(2700);
        assertThat(stopAudits(id, "PROTECTED_INVESTIGATION")).isOne();
        assertThat(count("execution_audit_delivery")).isEqualTo(deliveries + 1);
    }

    @Test void accommodationInspectionKeepsMalformedGrantCodeOutOfTransactionTrace() throws Exception {
        var learner = formalParticipant();
        var exam = publishFormal(formalBooleanBank(), List.of(learner.id()), 1, 0, null);
        var command = assignmentCommand(exam, "inspection-malformed-code");
        var grant = extraTime(exam, learner, Code.EXTRA_TIME_25, formalClose());
        var offer = asAccommodationActor(learner.name(), () -> starts.previewAccommodatedExam(command));
        var id = accommodated(randomStarts(), learner, command, offer.reference()).start().attemptId();
        permitInspection(id, learner.id(), command.publication());
        var mvc = accommodationMvc(true);
        var deliveries = count("execution_audit_delivery");

        // MySQL's case-insensitive CHECK accepts this spelling. Keep the original immutable row for recovery.
        var malformed = "extra_time_25";
        appendGrantVersion(exam, grant, 2, Operation.SUPERSEDE, malformed);
        var bindVersion = "UPDATE attempt_accommodation_grant SET grant_version=? WHERE attempt_id=UUID_TO_BIN(?)";
        assertThat(sql.update(bindVersion, 2, id.toString())).isOne();
        try (var spring = new RequestLogs(org.springframework.transaction.interceptor.TransactionInterceptor.class, Level.TRACE)) {
            var response = mvc.perform(get(INSPECT, id)).andExpect(status().isServiceUnavailable()).andReturn().getResponse();
            assertThat(response.getContentAsString()).doesNotContain(malformed, "nominalSeconds", "overlayVersion");
            spring.assertNoDiagnostics(malformed, "No enum constant", "FROM attempt_accommodation_grant");
            assertThat(spring.events.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("JdbcAccommodationInspectionRepository.captured", "after exception:", "UNAVAILABLE"));
        }
        assertThat(stopAudits(id, "PROTECTED_INVESTIGATION")).isZero();
        assertThat(count("execution_audit_delivery")).isEqualTo(deliveries);

        assertThat(sql.update(bindVersion, grant.version(), id.toString())).isOne();
        var retry = okBody(mvc.perform(get(INSPECT, id)));
        assertThat(retry.path("nominalSeconds").asInt()).isEqualTo(2250);
        assertThat(stopAudits(id, "PROTECTED_INVESTIGATION")).isOne();
        assertThat(count("execution_audit_delivery")).isEqualTo(deliveries + 1);
    }

    @Test void accommodationInspectionChecksAllCapturedWinnersWithBoundedReadsAndFailsClosedOnDrift() throws Exception {
        var first = formalParticipant();
        var second = formalParticipant();
        var exam = publishFormal(formalBooleanBank(), List.of(first.id(), second.id()), 1, 0, null);
        var mvc = accommodationMvc(true);
        var counts = new ArrayList<Integer>();
        UUID last = null;
        for (var learner : List.of(first, second)) {
            int winners = learner == first ? 1 : 4;
            for (int i = 0; i < winners; i++)
                extraTime(exam, learner, Code.EXTRA_TIME_50, formalClose().plusSeconds(i));
            var command = assignmentCommand(exam, UUID.randomUUID().toString());
            var preview = asAccommodationActor(learner.name(), () -> starts.previewAccommodatedExam(command));
            last = accommodated(randomStarts(), learner, command, preview.reference()).start().attemptId();
            permitInspection(last, learner.id(), command.publication());
            observer().selects.clear();
            assertThat(okBody(mvc.perform(get(INSPECT, last))).get("source").asText()).isEqualTo("ACCOMMODATION");
            counts.add(observer().selects.size());
            assertThat(observer().selects.stream().filter(q -> q.contains("FROM attempt_accommodation_grant c"))).hasSize(1);
        }
        assertThat(counts.get(0)).isPositive().isEqualTo(counts.get(1));
        assertThat(sql.update("UPDATE attempt_accommodation_grant SET overlay_version=2 WHERE attempt_id=UUID_TO_BIN(?)",
                last.toString())).isEqualTo(4);
        mvc.perform(get(INSPECT, last)).andExpect(status().isUnprocessableEntity());
        sql.update("UPDATE attempt_accommodation_grant SET overlay_version=1 WHERE attempt_id=UUID_TO_BIN(?)", last.toString());
        assertThat(sql.update("UPDATE attempt_accommodation_grant SET overlay_hash=REPEAT('0',64) WHERE attempt_id=UUID_TO_BIN(?) LIMIT 1",
                last.toString())).isOne();
        mvc.perform(get(INSPECT, last)).andExpect(status().isServiceUnavailable());
        assertThat(sql.update("DELETE FROM attempt_accommodation_grant WHERE attempt_id=UUID_TO_BIN(?)", last.toString())).isEqualTo(4);
        mvc.perform(get(INSPECT, last)).andExpect(status().isServiceUnavailable());
        assertThat(stopAudits(last, "PROTECTED_INVESTIGATION")).isOne();
        // The A31 retention boundary leaves independently verified effective timing usable.
        authenticate(second.name());
        assertThat(okBody(mvc.perform(get(EXAM_DETAILS, last))).at("/timingDetails/accommodation/nominalSeconds").asInt()).isEqualTo(2700);
    }

    @Test void accommodationInspectionHoldsCurrentOperatorAuthorityUntilAuditCommit() throws Exception {
        var learner = formalParticipant();
        var exam = publishFormal(formalBooleanBank(), List.of(learner.id()), 1, 0, null);
        var command = assignmentCommand(exam, "lock-support");
        extraTime(exam, learner, Code.EXTRA_TIME_25, formalClose());
        var preview = asAccommodationActor(learner.name(), () -> starts.previewAccommodatedExam(command));
        var id = accommodated(randomStarts(), learner, command, preview.reference()).start().attemptId();
        permitInspection(id, learner.id(), command.publication());
        var pool = Executors.newFixedThreadPool(2);
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO execution_audit_delivery")) {
                reached.countDown();
                awaitAssignmentGate(release);
            }
        };
        try {
            var reader = pool.submit(() -> asAccommodationActor(username, () -> inspections.inspect(id)));
            assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
            var revoke = pool.submit(() -> sql.update("DELETE FROM inspection_test_permission WHERE attempt_id=UUID_TO_BIN(?)", id.toString()));
            awaitAssignmentLock("inspection_test_permission", revoke);
            assertThat(stopAudits(id, "PROTECTED_INVESTIGATION")).isZero();
            release.countDown();
            assertThat(reader.get(20, TimeUnit.SECONDS).nominalSeconds()).isEqualTo(2250);
            assertThat(revoke.get(20, TimeUnit.SECONDS)).isOne();
            accommodationMvc(true).perform(get(INSPECT, id)).andExpect(status().isNotFound());
            assertThat(stopAudits(id, "PROTECTED_INVESTIGATION")).isEqualTo(2);
        } finally {
            release.countDown();
            pool.shutdownNow();
            observer().afterSql = null;
        }
    }

    @Test void accommodationStartCapturesTiedWinnersAndKeepsOriginalTimingOnAuthorizedReplay() {
        var anna = formalParticipant();
        var peer = formalParticipant();
        var exam = publishFormal(formalBooleanBank(), List.of(anna.id(), peer.id()), 1, 0, null);
        var request = assignmentCommand(exam, "accommodation-tie");
        var outsider = formalParticipant();
        extraTime(exam, anna, Code.EXTRA_TIME_25, formalClose());
        var first = extraTime(exam, anna, Code.EXTRA_TIME_50, formalClose());
        var second = extraTime(exam, anna, Code.EXTRA_TIME_50, formalClose().plusSeconds(1));
        extraTime(exam, peer, Code.EXTRA_TIME_100, formalClose());
        clock.at(formalClose().minus(Duration.ofMinutes(25)));
        observer().selects.clear();
        var preview = asAccommodationActor(anna.name(), () -> starts.previewAccommodatedExam(request));
        assertThat(observer().selects.stream().filter(query -> query.contains("previous_increase_ended"))).hasSize(1);
        denied(() -> accommodated(randomStarts(), outsider, request, preview.reference()), ACCESS_DENIED);
        assertThat(preview.timing()).isEqualTo(new AttemptStartService.ExamTiming(
                Duration.ofMinutes(45), Duration.ofMinutes(25), formalClose(), true));
        assertNoAccommodationStart();

        clock.at(clock.instant().plusSeconds(1));
        var started = accommodated(randomStarts(), anna, request, preview.reference());
        var result = started.start();
        assertThat(started.timing().availableAtStart()).isEqualTo(Duration.ofMinutes(25).minusSeconds(1));
        var saved = timingRow(result.attemptId());
        assertThat(saved.startedAt()).isEqualTo(clock.instant());
        assertThat(saved.policy().duration()).isEqualTo(Duration.ofMinutes(45));
        assertThat(saved.effectiveDeadline()).isEqualTo(formalClose());
        var snapshot = snapshots.readCurrent(ownerId, saved.policySnapshotId());
        assertThat(snapshot.resolution().canonicalVersion()).isEqualTo(2);
        assertThat(snapshot.resolution().policy().timing()).isEqualTo(saved.policy());
        assertThat(sql.queryForList("""
                SELECT BIN_TO_UUID(grant_id) FROM attempt_accommodation_grant
                WHERE attempt_id=UUID_TO_BIN(?) AND grant_version=1 AND overlay_version=1
                """, String.class, result.attemptId().toString()))
                .containsExactlyInAnyOrder(first.grantId().toString(), second.grantId().toString());
        assertThat(asAccommodationActor(anna.name(), () -> delivery.read(result.attemptId())).form().id())
                .isEqualTo(result.formId());

        revokeExtraTime(exam, first);
        revokeExtraTime(exam, second);
        var replay = (AttemptStartService.AccommodatedExamStarted) asAccommodationActor(anna.name(),
                () -> restarted().startAccommodatedExam(new AttemptStartService.AccommodatedExamCommand(
                        request, preview.reference()), false));
        assertThat(replay.start().replayed()).isTrue();
        assertThat(replay.start().attemptId()).isEqualTo(result.attemptId());
        assertThat(replay.timing()).isEqualTo(started.timing());
        assertThat(count("attempt_assignment_start_binding")).isOne();
        changeAssignmentAccess(exam, "can_start", false);
        denied(() -> accommodated(restarted(), anna, request, preview.reference()), ACCESS_DENIED);
        changeAssignmentAccess(exam, "can_start", true);
        var grade = asAccommodationActor(anna.name(), () -> gradeFormal(result, 16));
        releaseFormalGrade(exam, grade);
        var released = asAccommodationActor(anna.name(), () -> tx.execute(status ->
                participantResults.read(readFacts.read(result.attemptId(), AttemptReadFactsService.Purpose.PARTICIPANT_VIEW))))
                .orElseThrow();
        assertThat(released.totalScore()).isNotNull();
        assertThat(released.items()).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void accommodationStartOffersThirtyMinutesAfterExpiryOrRevocationWithoutSpendingAnAttempt(boolean revoked) {
        var anna = formalParticipant();
        var roster = List.of(anna.id());
        var exam = publishFormalDraft(formalDraft(formalBank(), roster, 1, 0, null, personal(),
                new Capacity(1, CapacityEnforcement.HARD)), roster);
        var original = assignmentCommand(exam, "accommodation-expired");
        var expiry = StartClock.INITIAL.plusSeconds(30);
        var grant = extraTime(exam, anna, Code.EXTRA_TIME_50, expiry);
        var preview = asAccommodationActor(anna.name(), () -> starts.previewAccommodatedExam(original));
        assertThat(preview.timing().nominalDuration()).isEqualTo(Duration.ofMinutes(45));
        clock.at(revoked ? expiry.minusSeconds(1) : expiry);
        if (revoked) revokeExtraTime(exam, grant);
        var outcome = asAccommodationActor(anna.name(), () -> tx.execute(status ->
                starts.startAccommodatedExam(new AttemptStartService.AccommodatedExamCommand(original, preview.reference()), true)));
        var changed = ((AttemptStartService.ExamTimingConfirmationRequired) outcome).offer();
        assertThat(changed.timing().nominalDuration()).isEqualTo(Duration.ofMinutes(30));
        assertThat(changed.previousIncreaseEnded()).isTrue();
        assertNoAccommodationStart();
        assertThat(count("assignment_capacity_state")).isZero();

        // Decline by discarding this offer. Another preview creates no attempt or receipt.
        var later = assignmentCommand(exam, "accommodation-return-after-decline");
        var ordinary = asAccommodationActor(anna.name(), () -> starts.previewAccommodatedExam(later));
        assertThat(ordinary.previousIncreaseEnded()).isTrue();
        assertNoAccommodationStart();
        var accepted = accommodated(randomStarts(), anna, later, ordinary.reference());
        assertThat(accepted.timing().nominalDuration()).isEqualTo(Duration.ofMinutes(30));
        assertThat(count("attempt_accommodation_grant")).isZero();
        var saved = timingRow(accepted.start().attemptId());
        assertThat(snapshots.readCurrent(ownerId, saved.policySnapshotId()).resolution().canonicalVersion()).isOne();
    }

    @Test void accommodationStartSerializesConfirmationAndRejectsFurtherChangesAndClosing() throws Exception {
        var anna = formalParticipant();
        var peer = formalParticipant();
        var exam = publishFormal(formalBank(), List.of(anna.id(), peer.id()), 1, 0, null);
        var request = assignmentCommand(exam, "accommodation-confirm");
        extraTime(exam, anna, Code.EXTRA_TIME_50, StartClock.INITIAL.plusSeconds(1));
        var remaining = extraTime(exam, anna, Code.EXTRA_TIME_25, formalClose());
        var preview = asAccommodationActor(anna.name(), () -> starts.previewAccommodatedExam(request));
        clock.at(StartClock.INITIAL.plusSeconds(1));
        var lower = revisedAccommodation(anna, request, preview.reference());
        assertThat(lower.timing().nominalDuration()).isEqualTo(Duration.ofSeconds(2250));
        revokeExtraTime(exam, remaining);
        assertThat(revisedAccommodation(anna, request, lower.reference()).timing().nominalDuration())
                .isEqualTo(Duration.ofMinutes(30));
        assertNoAccommodationStart();

        var peerRequest = assignmentCommand(exam, "accommodation-original-ordinary");
        var foreign = revisedAccommodation(peer, peerRequest, lower.reference());
        assertThat(foreign.previousIncreaseEnded()).isFalse();
        assertThat(count("attempt_formal_assignment_allowance_guard")).isOne();
        var peerStart = accommodated(randomStarts(), peer, peerRequest, null);
        assertThat(peerStart.timing().nominalDuration()).isEqualTo(Duration.ofMinutes(30));

        var current = asAccommodationActor(anna.name(), () -> starts.previewAccommodatedExam(request));
        var reached = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            observer().afterSql = (statement, connection) -> {
                if (statement.contains("INSERT INTO attempt_assignment_start_binding")) {
                    reached.countDown();
                    awaitAssignmentGate(proceed);
                }
            };
            var first = pool.submit(() -> accommodated(randomStarts(), anna, request, current.reference()));
            assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
            var second = pool.submit(() -> accommodated(randomStarts(), anna, request, current.reference()));
            awaitAssignmentLock("attempt_formal_assignment_allowance_guard", second);
            proceed.countDown();
            var committed = first.get(15, TimeUnit.SECONDS);
            var replay = second.get(15, TimeUnit.SECONDS);
            assertThat(replay.start().attemptId()).isEqualTo(committed.start().attemptId());
            assertThat(replay.start().replayed()).isTrue();
            assertThat(count("attempt_assignment_start_binding")).isEqualTo(2);
        } finally {
            proceed.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
            observer().reset();
        }

        var separate = publishFormal(exam.captured().snapshot().definition().quizRevisionId(),
                List.of(anna.id()), 1, 0, null);
        var closes = assignmentCommand(separate, "accommodation-closing");
        var extra = extraTime(separate, anna, Code.EXTRA_TIME_50, formalClose());
        var previous = asAccommodationActor(anna.name(), () -> starts.previewAccommodatedExam(closes));
        clock.at(clock.instant().plusSeconds(1));
        revokeExtraTime(separate, extra);
        var revised = revisedAccommodation(anna, closes, previous.reference());
        clock.at(formalClose());
        denied(() -> accommodated(randomStarts(), anna, closes, revised.reference()), ENTRY_CLOSED);
        assertThat(count("attempt_assignment_start_binding")).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void accommodationStartAndRevocationSerializeOnTheRealLearnerGuard(boolean startFirst) throws Exception {
        var anna = formalParticipant();
        var exam = publishFormal(formalBank(), List.of(anna.id()), 1, 0, null);
        var request = assignmentCommand(exam, "accommodation-revocation-race");
        var grant = extraTime(exam, anna, Code.EXTRA_TIME_50, formalClose());
        var preview = asAccommodationActor(anna.name(), () -> starts.previewAccommodatedExam(request));
        clock.at(clock.instant().plusSeconds(1));
        var reached = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            String checkpoint = startFirst ? "INSERT INTO attempt_accommodation_grant"
                    : "INSERT INTO assignment_accommodation_grant_versions";
            observer().afterSql = (statement, connection) -> {
                if (statement.contains(checkpoint)) {
                    reached.countDown();
                    awaitAssignmentGate(proceed);
                }
            };
            Callable<AttemptStartService.AccommodatedExamOutcome> start = () -> asAccommodationActor(anna.name(),
                    () -> randomStarts().startAccommodatedExam(
                            new AttemptStartService.AccommodatedExamCommand(request, preview.reference()), true));
            Callable<AssignmentAccommodationService.Result> revoke = () -> revokeExtraTime(exam, grant);
            var first = startFirst ? pool.submit(start) : pool.submit(revoke);
            assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
            var second = startFirst ? pool.submit(revoke) : pool.submit(start);
            awaitAssignmentLock("attempt_formal_assignment_allowance_guard", second);
            proceed.countDown();
            Object earlier = first.get(15, TimeUnit.SECONDS);
            Object later = second.get(15, TimeUnit.SECONDS);
            if (startFirst) {
                var committed = (AttemptStartService.AccommodatedExamStarted) earlier;
                assertThat(timingRow(committed.start().attemptId()).policy().duration()).isEqualTo(Duration.ofMinutes(45));
                assertThat(count("attempt_accommodation_grant")).isOne();
            } else {
                var revised = ((AttemptStartService.ExamTimingConfirmationRequired) later).offer();
                assertThat(revised.timing().nominalDuration()).isEqualTo(Duration.ofMinutes(30));
                assertNoAccommodationStart();
            }
        } finally {
            proceed.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
            observer().reset();
        }
    }

    @Test void accommodationStartRollsBackLateWritesAndFailsClosedWhenGrantsAreUnavailable() {
        var anna = formalParticipant();
        var exam = publishFormal(formalBank(), List.of(anna.id()), 1, 0, null);
        var request = assignmentCommand(exam, "accommodation-fault");
        var grant = extraTime(exam, anna, Code.EXTRA_TIME_50, formalClose());
        var preview = asAccommodationActor(anna.name(), () -> starts.previewAccommodatedExam(request));
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_assignment_start_binding")) {
                reached.set(true);
                throw new SQLException("Synthetic failure after start and grant evidence writes", "45000");
            }
        };
        denied(() -> accommodated(randomStarts(), anna, request, preview.reference()), PERSISTENCE_UNAVAILABLE);
        assertThat(reached).isTrue();
        observer().reset();
        assertNoAccommodationStart();

        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("previous_increase_ended")) throw new SQLException("Synthetic grant read failure", "45000");
        };
        denied(() -> accommodated(randomStarts(), anna, request, preview.reference()), PERSISTENCE_UNAVAILABLE);
        observer().reset();
        assertNoAccommodationStart();
        var written = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("UPDATE attempt_command_receipt SET")) written.set(true);
        };
        observer().afterCommit = connection -> {
            if (written.get()) throw new SQLException("Synthetic lost commit acknowledgement", "08006");
        };
        try {
            denied(() -> accommodated(randomStarts(), anna, request, preview.reference()), UNKNOWN_OUTCOME);
            assertThat(written).isTrue();
        } finally { observer().reset(); }
        clock.at(clock.instant().plusSeconds(60));
        revokeExtraTime(exam, grant);
        var recovered = accommodated(restarted(), anna, request, preview.reference());
        assertThat(recovered.start().replayed()).isTrue();
        assertThat(recovered.timing().nominalDuration()).isEqualTo(Duration.ofMinutes(45));
        assertThat(count("attempt_assignment_start_binding")).isOne();
        assertThat(recovered.timing().deadline()).isEqualTo(StartClock.INITIAL.plus(Duration.ofMinutes(45)));
        assertThat(count("attempt_accommodation_grant")).isOne();
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 1})
    void accommodationStartRollsBackWhenTheWindowClosesDuringPreparation(long secondsAfterClose) {
        var anna = formalParticipant();
        var roster = List.of(anna.id());
        var exam = publishFormalDraft(formalDraft(formalBank(), roster, 1, 0, null, personal(),
                new Capacity(1, CapacityEnforcement.HARD)), roster);
        var command = assignmentCommand(exam, "accommodation-close-during-preparation");
        extraTime(exam, anna, Code.EXTRA_TIME_50, formalClose());
        clock.at(formalClose().minusSeconds(2));
        var preview = asAccommodationActor(anna.name(), () -> starts.previewAccommodatedExam(command));
        assertThat(preview.timing().availableAtStart()).isEqualTo(Duration.ofSeconds(2));
        var crossed = advanceClockBeforeAttemptInitialization(formalClose().plusSeconds(secondsAfterClose));
        try {
            denied(() -> accommodated(randomStarts(), anna, command, preview.reference()), ENTRY_CLOSED);
            assertThat(crossed).isTrue();
        } finally { observer().reset(); }
        assertNoAccommodationStart();
        assertThat(count("assignment_capacity_state")).isZero();
    }

    @Test void accommodationStartReturnsFreshTermsWhenTheIncreaseExpiresDuringPreparation() {
        var anna = formalParticipant();
        var roster = List.of(anna.id());
        var revision = formalBank();
        var exam = publishFormalDraft(formalDraft(revision, roster, 1, 0, null, personal(),
                new Capacity(1, CapacityEnforcement.HARD)), roster);
        var differentRevision = correctFormalBank(revision);
        var command = assignmentCommand(exam, "accommodation-expires-during-preparation");
        var expiry = clock.instant().plusSeconds(60);
        extraTime(exam, anna, Code.EXTRA_TIME_50, expiry);
        var preview = asAccommodationActor(anna.name(), () -> starts.previewAccommodatedExam(command));
        var crossed = advanceClockBeforeAttemptInitialization(expiry);
        AttemptStartService.ExamTimingOffer revised;
        try {
            revised = asAccommodationActor(anna.name(), () -> tx.execute(status -> {
                var request = new AttemptStartService.AccommodatedExamCommand(command, preview.reference());
                var outcome = randomStarts().startAccommodatedExam(request, true);
                assertThat(outcome).isInstanceOf(AttemptStartService.ExamTimingConfirmationRequired.class);
                var changed = ((AttemptStartService.ExamTimingConfirmationRequired) outcome).offer();
                assertThat(changed.timing().nominalDuration()).isEqualTo(Duration.ofMinutes(30));
                assertThat(changed.previousIncreaseEnded()).isTrue();
                assertThat(status.isRollbackOnly()).isFalse();
                // The deferred work must not leave the first revision's scope bound to an outer transaction.
                contracts.declareScope(ownerId, Set.of(differentRevision));
                return changed;
            }));
            assertThat(crossed).isTrue();
        } finally { observer().reset(); }
        assertNoAccommodationStart();
        assertThat(count("assignment_capacity_state")).isZero();

        var accepted = accommodated(randomStarts(), anna, command, revised.reference());
        assertThat(accepted.timing().nominalDuration()).isEqualTo(Duration.ofMinutes(30));
        assertThat(timingRow(accepted.start().attemptId()).startedAt()).isEqualTo(expiry);
        assertThat(count("attempt_assignment_start_binding")).isOne();
        assertThat(count("attempt_command_receipt")).isOne();
        assertThat(count("attempt_accommodation_grant")).isZero();
    }

    @Test void accommodationStartCapturesFreshTimeAndWinningVersionsWhenNominalTermsStayEqual() {
        var anna = formalParticipant();
        var exam = publishFormal(formalBank(), List.of(anna.id()), 1, 0, null);
        var command = assignmentCommand(exam, "accommodation-same-time-new-winner");
        var expiry = clock.instant().plusSeconds(60);
        extraTime(exam, anna, Code.EXTRA_TIME_50, expiry);
        var replacement = extraTime(exam, anna, Code.EXTRA_TIME_25, formalClose());
        var supersede = new AssignmentAccommodationService.Command(exam.captured().snapshot().assignmentId(),
                replacement.grantId(), null, UUID.randomUUID(), replacement.version(), Operation.SUPERSEDE,
                new Terms(Code.EXTRA_TIME_50, clock.instant(), formalClose()), ReasonCode.ADMINISTRATIVE_CORRECTION);
        asAccommodationActor(username, () -> accommodationCommands.change(supersede));
        var preview = asAccommodationActor(anna.name(), () -> starts.previewAccommodatedExam(command));
        var crossed = advanceClockBeforeAttemptInitialization(expiry);
        AttemptStartService.AccommodatedExamStarted started;
        try {
            started = accommodated(randomStarts(), anna, command, preview.reference());
            assertThat(crossed).isTrue();
        } finally { observer().reset(); }
        assertThat(started.timing().deadline()).isEqualTo(expiry.plus(Duration.ofMinutes(45)));
        assertThat(timingRow(started.start().attemptId()).startedAt()).isEqualTo(expiry);
        assertThat(sql.queryForList("""
                SELECT BIN_TO_UUID(grant_id) FROM attempt_accommodation_grant
                WHERE attempt_id=UUID_TO_BIN(?) AND grant_version=2
                """, String.class, started.start().attemptId().toString())).containsExactly(replacement.grantId().toString());
        assertThat(count("attempt_accommodation_grant")).isOne();
    }

    @ParameterizedTest
    @CsvSource({"false,3,SUPERSEDE", "true,3,SUPERSEDE", "false,2,REVOKE"})
    void accommodationStartRejectsCorruptGrantHistory(boolean revokeFirst, long version, Operation operation) {
        var anna = formalParticipant();
        var exam = publishFormal(formalBank(), List.of(anna.id()), 1, 0, null);
        var command = assignmentCommand(exam, "accommodation-corrupt-history");
        var grant = extraTime(exam, anna, Code.EXTRA_TIME_50, formalClose());
        var preview = asAccommodationActor(anna.name(), () -> starts.previewAccommodatedExam(command));
        if (revokeFirst) revokeExtraTime(exam, grant);
        appendGrantVersion(exam, grant, version, operation, "EXTRA_TIME_100");

        denied(() -> asAccommodationActor(anna.name(), () -> starts.previewAccommodatedExam(command)),
                PERSISTENCE_UNAVAILABLE);
        denied(() -> accommodated(randomStarts(), anna, command, preview.reference()), PERSISTENCE_UNAVAILABLE);
        assertNoAccommodationStart();
    }

    private void appendGrantVersion(AssignmentPublication.Result exam, AssignmentAccommodationService.Result grant,
                                    long version, Operation operation, String code) {
        assertThat(sql.update("""
                INSERT INTO assignment_accommodation_grant_versions
                    (grant_id, grant_version, assignment_id, publication_id, quiz_revision_id, organization_id,
                     learner_id, actor_id, command_id, command_fingerprint, operation, overlay_version,
                     overlay_code, effective_from, expires_at, reason_code, recorded_at)
                SELECT grant_id, ?, assignment_id, publication_id, quiz_revision_id, organization_id,
                       learner_id, actor_id, UUID_TO_BIN(?), command_fingerprint, ?, overlay_version,
                       ?, effective_from, expires_at, reason_code, recorded_at
                FROM assignment_accommodation_grant_versions
                WHERE assignment_id=UUID_TO_BIN(?) AND grant_id=UUID_TO_BIN(?) AND grant_version=1
                """, version, UUID.randomUUID().toString(), operation.name(), code,
                exam.captured().snapshot().assignmentId().toString(), grant.grantId().toString())).isOne();
    }

    private AtomicBoolean advanceClockBeforeAttemptInitialization(Instant at) {
        var crossed = new AtomicBoolean();
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_lifecycle_state") && crossed.compareAndSet(false, true)) {
                clock.at(at);
            }
        };
        return crossed;
    }

    private AssignmentAccommodationService.Result extraTime(AssignmentPublication.Result exam,
            AssignmentParticipant learner, Code code, Instant expires) {
        var assignment = exam.captured().snapshot().assignmentId();
        grant(ownerId, "ASSIGNMENT_MANAGE_ACCOMMODATIONS");
        var command = new AssignmentAccommodationService.Command(assignment, null, learner.id(), UUID.randomUUID(),
                exam.version(), Operation.GRANT, new Terms(code, clock.instant(), expires), ReasonCode.APPROVED_ADJUSTMENT);
        return asAccommodationActor(username, () -> accommodationCommands.change(command));
    }

    private AssignmentAccommodationService.Result revokeExtraTime(AssignmentPublication.Result exam,
            AssignmentAccommodationService.Result grant) {
        var command = new AssignmentAccommodationService.Command(exam.captured().snapshot().assignmentId(), grant.grantId(),
                null, UUID.randomUUID(), grant.version(), Operation.REVOKE, null, ReasonCode.NO_LONGER_APPLICABLE);
        return asAccommodationActor(username, () -> accommodationCommands.change(command));
    }

    private <T> T asAccommodationActor(String actor, Supplier<T> action) {
        var previous = SecurityContextHolder.getContext();
        SecurityContextHolder.setContext(SecurityContextHolder.createEmptyContext());
        try {
            authenticate(actor);
            return action.get();
        } finally { SecurityContextHolder.setContext(previous); }
    }

    private AttemptStartService.AccommodatedExamStarted accommodated(AttemptStartService service,
            AssignmentParticipant participant, AttemptStartService.AssignmentCommand command, String reference) {
        return (AttemptStartService.AccommodatedExamStarted) asAccommodationActor(participant.name(),
                () -> service.startAccommodatedExam(new AttemptStartService.AccommodatedExamCommand(command, reference), true));
    }

    private AttemptStartService.ExamTimingOffer revisedAccommodation(AssignmentParticipant participant,
            AttemptStartService.AssignmentCommand command, String reference) {
        var revised = (AttemptStartService.ExamTimingConfirmationRequired) asAccommodationActor(participant.name(),
                () -> starts.startAccommodatedExam(new AttemptStartService.AccommodatedExamCommand(command, reference), true));
        return revised.offer();
    }

    private void assertNoAccommodationStart() {
        for (String table : List.of("attempt_assignment_start_binding", "attempt_accommodation_grant",
                "attempt_lifecycle_state", "attempt_form", "attempt_command_receipt", "attempt_policy_snapshot",
                "attempt_participant_subject", "attempt_trace_stream", "attempt_timing", "attempt_expiry_work",
                "assignment_capacity_seat")) {
            assertThat(count(table)).as(table).isZero();
        }
    }

    private static byte[] mysqlUuid(UUID id) {
        return HexFormat.of().parseHex(id.toString().replace("-", ""));
    }

    @Test
    void capacityRetakesKeepOneSeatAcrossPublishedVersionsAndDoNotFreeIt() {
        var anna = formalParticipant();
        var boris = assignmentParticipant();
        var outsider = assignmentParticipant();
        var roster = List.of(anna.id(), boris.id());
        var revision = formalBank();
        var capacity = new Capacity(1, CapacityEnforcement.HARD);
        var first = publishFormalDraft(formalDraft(revision, roster, 3, 0, null, personal(), capacity), roster);
        var request = assignmentCommand(first, "capacity-first");
        var started = asEntrant(randomStarts(), anna, request);
        assertThat(started.warning()).isNull();
        assertAssignmentBinding(started, first, anna.id());
        assertThat(occupiedSeats(first)).isOne();
        finishFormal(anna, started, "capacity-first-finish");

        var changed = formalDraft(revision, roster, 3, 0, first, personal(), new Capacity(2, CapacityEnforcement.HARD));
        assertThatThrownBy(() -> publishFormalDraft(changed, roster)).isInstanceOfSatisfying(
                AssignmentPublicationException.class,
                failure -> assertThat(failure.reason()).isEqualTo(AssignmentPublicationException.Reason.CAPACITY_FIXED));
        assertThat(assignments.current(first.captured().snapshot().assignmentId()).orElseThrow().captured().snapshot().id())
                .isEqualTo(first.captured().snapshot().id());

        var corrected = publishFormalDraft(formalDraft(revision, roster, 3, 0, changed, personal(), capacity), roster);
        assertThat(asEntrant(restarted(), anna, request).attemptId()).isEqualTo(started.attemptId());
        var second = asEntrant(randomStarts(), anna, assignmentCommand(corrected, "capacity-retake"));
        assertAssignmentBinding(second, corrected, anna.id());
        finishFormal(anna, second, "capacity-retake-finish");
        var third = asEntrant(randomStarts(), anna, assignmentCommand(corrected, "capacity-third"));
        finishFormal(anna, third, "capacity-third-finish");
        assertThat(occupiedSeats(corrected)).isOne();
        assertThat(count("assignment_capacity_seat")).isOne();
        var before = targetSnapshot();
        denied(() -> asEntrant(randomStarts(), anna, assignmentCommand(corrected, "capacity-fourth")), LIMIT_EXHAUSTED);
        denied(() -> asEntrant(randomStarts(), boris, assignmentCommand(corrected, "capacity-denied")), CAPACITY_EXHAUSTED);
        denied(() -> asEntrant(randomStarts(), outsider, assignmentCommand(corrected, "capacity-outsider")), ACCESS_DENIED);
        assertThat(targetSnapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void capacityLastSeatSerializesOnlyCompetingAdmissions(boolean exactRetry) throws Exception {
        var participants = java.util.stream.Stream.of(assignmentParticipant(), assignmentParticipant(), assignmentParticipant())
                .sorted(Comparator.comparing(person -> person.id().toString())).toList();
        var peer = participants.get(0);
        var contender = participants.get(1);
        var first = participants.get(2);
        var revision = formalBank();
        var roster = List.of(first.id(), contender.id());
        var capacity = new Capacity(1, CapacityEnforcement.HARD);
        var shared = publishFormalDraft(formalDraft(revision, roster, 1, 0, null, personal(), capacity), roster);
        var independent = publishFormalDraft(formalDraft(revision, List.of(peer.id()), 1, 0, null, personal(), capacity),
                List.of(peer.id()));
        var original = assignmentCommand(shared, "capacity-race-first");
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var firstWrite = new AtomicBoolean(true);
        var pool = Executors.newFixedThreadPool(3);
        try {
            observer().afterSql = (statement, connection) -> {
                if (statement.contains("UPDATE assignment_capacity_state SET occupied=occupied+1") && firstWrite.getAndSet(false)) {
                    reached.countDown();
                    awaitAssignmentGate(release);
                }
            };
            var held = pool.submit(() -> asEntrant(randomStarts(), first, original));
            assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
            var waiting = pool.submit(() -> {
                if (exactRetry) return asEntrant(randomStarts(), first, original);
                denied(() -> asEntrant(randomStarts(), contender, assignmentCommand(shared, "capacity-race-other")),
                        CAPACITY_EXHAUSTED);
                return null;
            });
            awaitAssignmentLock(exactRetry ? "attempt_formal_assignment_allowance_guard" : "assignment_capacity_state", waiting);
            var other = pool.submit(() -> asEntrant(randomStarts(), peer, assignmentCommand(independent, "capacity-race-peer")));
            assertAssignmentBinding(other.get(15, TimeUnit.SECONDS), independent, peer.id());
            assertThat(occupiedSeats(independent)).isOne();
            assertThat(count("attempt_assignment_start_binding")).isOne();
            release.countDown();
            var winningStart = held.get(20, TimeUnit.SECONDS);
            var retried = waiting.get(20, TimeUnit.SECONDS);
            if (exactRetry) {
                assertThat(retried.replayed()).isTrue();
                assertThat(retried.attemptId()).isEqualTo(winningStart.attemptId());
            }
            assertThat(occupiedSeats(shared)).isOne();
            assertThat(count("assignment_capacity_seat")).isEqualTo(2);
            assertThat(count("attempt_assignment_start_binding")).isEqualTo(2);
            assertThat(count("attempt_command_receipt")).isEqualTo(2);
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void capacityOverageSurvivesExactRetryAndUncertainCommitWithoutAnotherSeat(boolean committed) {
        var anna = assignmentParticipant();
        var boris = assignmentParticipant();
        var roster = List.of(anna.id(), boris.id());
        var revision = formalBank();
        var capacity = new Capacity(1, CapacityEnforcement.SOFT);
        var publication = publishFormalDraft(formalDraft(revision, roster, 2, 0, null, personal(), capacity), roster);
        var first = assignmentCommand(publication, "soft-first");
        double freshOverages = capacityMetric("over_capacity");
        double replayedOverages = capacityMetric("over_capacity_replayed");
        assertThat(asEntrant(randomStarts(), anna, first).warning()).isNull();
        assertThat(asEntrant(restarted(), anna, first).replayed()).isTrue();
        assertThat(capacityMetric("over_capacity")).isEqualTo(freshOverages);
        assertThat(capacityMetric("over_capacity_replayed")).isEqualTo(replayedOverages);
        var request = assignmentCommand(publication, "soft-overage");
        var written = new AtomicBoolean();
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("UPDATE assignment_capacity_state SET occupied=occupied+1")) written.set(true);
        };
        if (committed) observer().afterCommit = connection -> {
            if (written.get()) { reached.set(true); throw new SQLException("Synthetic lost acknowledgement", "08006"); }
        };
        else observer().beforeCommit = connection -> {
            if (written.get()) { connection.rollback(); reached.set(true); throw new SQLException("Synthetic lost acknowledgement", "08006"); }
        };
        try {
            denied(() -> asEntrant(randomStarts(), boris, request), UNKNOWN_OUTCOME);
            assertThat(reached).isTrue();
        } finally {
            observer().reset();
        }
        assertThat(occupiedSeats(publication)).isEqualTo(committed ? 2 : 1);
        assertThat(count("attempt_command_receipt")).isEqualTo(committed ? 2 : 1);
        assertThat(capacityMetric("over_capacity")).isEqualTo(freshOverages);
        assertThat(capacityMetric("over_capacity_replayed")).isEqualTo(replayedOverages);
        var recovered = asEntrant(randomStarts(), boris, request);
        assertThat(recovered.replayed()).isEqualTo(committed);
        assertThat(recovered.warning()).isEqualTo(AttemptStartService.Warning.ASSIGNMENT_CAPACITY_EXCEEDED);
        assertAssignmentBinding(recovered, publication, boris.id());
        double confirmedStarts = freshOverages + (committed ? 0 : 1);
        double observedReplays = replayedOverages + (committed ? 1 : 0);
        assertThat(capacityMetric("over_capacity")).isEqualTo(confirmedStarts);
        assertThat(capacityMetric("over_capacity_replayed")).isEqualTo(observedReplays);
        tx.executeWithoutResult(status -> {
            assertThat(asEntrant(restarted(), boris, request).warning()).isEqualTo(recovered.warning());
            assertThat(capacityMetric("over_capacity_replayed")).isEqualTo(observedReplays);
            status.setRollbackOnly();
        });
        assertThat(capacityMetric("over_capacity_replayed")).isEqualTo(observedReplays);
        var replay = tx.execute(status -> {
            var result = asEntrant(restarted(), boris, request);
            assertThat(capacityMetric("over_capacity_replayed")).isEqualTo(observedReplays);
            return result;
        });
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.attemptId()).isEqualTo(recovered.attemptId());
        assertThat(replay.warning()).isEqualTo(recovered.warning());
        var next = publishFormalDraft(formalDraft(revision, roster, 2, 0, publication, personal(), capacity), roster);
        denied(() -> asEntrant(randomStarts(), boris, assignmentCommand(next, "soft-overage")), CONFLICT);
        changeAssignmentAccess(publication, "can_start", false);
        denied(() -> asEntrant(restarted(), boris, request), ACCESS_DENIED);
        assertThat(capacityMetric("over_capacity")).isEqualTo(confirmedStarts);
        assertThat(capacityMetric("over_capacity_replayed")).isEqualTo(observedReplays + 1);
        var assignmentId = next.captured().snapshot().assignmentId().toString();
        assertThat(sql.queryForMap("""
                SELECT c.occupied, COUNT(s.participant_id) AS seat_count,
                       COUNT(s.overage_attempt_id) AS committed_overages
                FROM assignment_capacity_state c
                LEFT JOIN assignment_capacity_seat s ON s.assignment_id = c.assignment_id
                WHERE c.assignment_id = UUID_TO_BIN(?)
                GROUP BY c.assignment_id, c.occupied
                """, assignmentId)).containsEntry("occupied", 2L).containsEntry("seat_count", 2L)
                .containsEntry("committed_overages", 1L);
        assertThat(sql.queryForList("""
                SELECT BIN_TO_UUID(overage_attempt_id) FROM assignment_capacity_seat
                WHERE assignment_id=UUID_TO_BIN(?) AND overage_attempt_id IS NOT NULL
                """, String.class, assignmentId))
                .containsExactly(recovered.attemptId().toString());
        assertThat(count("attempt_command_receipt")).isEqualTo(2);
    }

    private double capacityMetric(String outcome) {
        var counter = metrics.find("quizmaker.attempt.assignment.capacity").tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void capacityWriteFailureRollsBackSeatAndAttemptAndTheOriginalCommandCanRetry() {
        var anna = assignmentParticipant();
        var roster = List.of(anna.id());
        var publication = publishFormalDraft(formalDraft(formalBank(), roster, 1, 0, null, personal(),
                new Capacity(1, CapacityEnforcement.HARD)), roster);
        var request = assignmentCommand(publication, "capacity-write-fault");
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("UPDATE assignment_capacity_state SET occupied=occupied+1")) {
                reached.set(true);
                throw new SQLException("Synthetic failure after the occupied count write", "HY000");
            }
        };
        try {
            denied(() -> asEntrant(randomStarts(), anna, request), PERSISTENCE_UNAVAILABLE);
            assertThat(reached).isTrue();
        } finally {
            observer().reset();
        }
        assertNoTargetRows();
        assertThat(count("assignment_capacity_state")).isZero();
        assertThat(count("assignment_capacity_seat")).isZero();
        tx.executeWithoutResult(status -> {
            assertAssignmentBinding(asEntrant(randomStarts(), anna, request), publication, anna.id());
            assertThat(occupiedSeats(publication)).isOne();
            status.setRollbackOnly();
        });
        assertNoTargetRows();
        assertThat(count("assignment_capacity_seat")).isZero();
        assertAssignmentBinding(asEntrant(randomStarts(), anna, request), publication, anna.id());
        assertThat(occupiedSeats(publication)).isOne();
    }

    @Test
    void capacityReadsUseTheSamePointLookupsAsRosterAndOccupancyGrow(TestReporter reporter) {
        var revision = formalBooleanBank();
        var queryCounts = new ArrayList<Integer>();
        for (int size : List.of(2, 10)) {
            var participants = IntStream.range(0, size).mapToObj(i -> assignmentParticipant()).toList();
            var roster = participants.stream().map(AssignmentParticipant::id).toList();
            var publication = publishFormalDraft(formalDraft(revision, roster, 1, 0, null, personal(),
                    new Capacity(10_000, CapacityEnforcement.HARD)), roster);
            for (int i = 0; i < size - 1; i++) {
                asEntrant(randomStarts(), participants.get(i), assignmentCommand(publication, "capacity-history-" + i));
            }
            var last = participants.get(size - 1);
            observer().selects.clear();
            asEntrant(randomStarts(), last, assignmentCommand(publication, "capacity-history-last"));
            var queries = observer().selects.stream().filter(statement -> statement.contains("FROM assignment_capacity_")).toList();
            assertThat(queries).hasSize(3);
            queryCounts.add(queries.size());
            String assignment = publication.captured().snapshot().assignmentId().toString();
            for (String query : queries.stream().distinct().toList()) {
                var args = query.contains("participant_id") ? new Object[]{assignment, last.id().toString()}
                        : new Object[]{assignment};
                assertThat(sql.queryForMap("EXPLAIN " + query, args)).containsEntry("key", "PRIMARY");
                var plan = sql.queryForObject("EXPLAIN ANALYZE " + query, String.class, args);
                assertThat(plan).contains("rows=1 loops=1");
            }
            assertThat(occupiedSeats(publication)).isEqualTo(size);
        }
        reporter.publishEntry("capacitySelectCountsForTwoAndTenParticipants", queryCounts.toString());
    }

    private long occupiedSeats(AssignmentPublication.Result publication) {
        return sql.queryForObject("SELECT occupied FROM assignment_capacity_state WHERE assignment_id=UUID_TO_BIN(?)",
                Long.class, publication.captured().snapshot().assignmentId().toString());
    }

    private UUID formalBank() {
        var bank = mixedDrafts(40);
        var revision = publish(0, bank);
        binding.bind(quizId, revision);
        return revision;
    }

    private UUID correctFormalBank(UUID previous) {
        var bank = tx.execute(s -> revisions.findById(ownerId, previous).orElseThrow().items().stream()
                .map(item -> item.question().questionId()).toList());
        tx.executeWithoutResult(s -> questions.findById(bank.get(0)).orElseThrow().setQuestionText("Corrected exam question"));
        var revision = publish(1, bank);
        binding.bind(quizId, revision);
        return revision;
    }

    private AssignmentPublication.Result publishFormal(UUID revision, List<UUID> roster, long limit, long cooldown,
            AssignmentPublication.Result previous) {
        var draft = formalDraft(revision, roster, limit, cooldown, previous);
        return publishFormalDraft(draft, roster);
    }

    private AssignmentPublication.Result publishFormalDraftAsOwner(AssignmentPublication.Result draft, List<UUID> roster) {
        authenticate(username);
        try { return publishFormalDraft(draft, roster); }
        finally { SecurityContextHolder.clearContext(); }
    }

    private AssignmentParticipant assignmentParticipantWithPracticeSourceAccess() {
        var participant = assignmentParticipant();
        // The delivered flat practice reader independently requires existing source access.
        // Formal participant authority belongs to its separately gated composition.
        grant(participant.id(), "ATTEMPT_CREATE", "QUESTION_UPDATE", "QUIZ_MODERATE");
        return participant;
    }

    private AssignmentPublication.Result publishAssignment(UUID revision, UUID participant, Scope scope,
            Availability window, AssignmentPublication.Result previous) {
        return publishAssignmentForAudience(revision, List.of(participant), scope, window, previous);
    }

    private AssignmentPublication.Result publishAssignmentForAudience(UUID revision, List<UUID> participants, Scope scope,
            Availability window, AssignmentPublication.Result previous) {
        if (previous == null) grant(ownerId, "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        UUID id = previous == null ? UUID.randomUUID() : previous.captured().snapshot().assignmentId();
        var definition = new Definition(revision, 1, new PolicyReference(1, BuiltInPracticePreset.REFERENCE),
                new Audience(1, AudienceKind.ROSTER, UUID.randomUUID(), participants), window,
                new Capacity(null, null), new GuestAccess(false, DisplayNameRequirement.NONE, EmailRequirement.NONE));
        var save = new AssignmentPublication.Save(id, previous == null ? 0 : previous.version(),
                UUID.randomUUID(), scope, definition);
        var draft = previous == null ? assignments.create(save) : assignments.save(save);
        var result = assignments.publish(new AssignmentPublication.Publish(id, draft.version(), UUID.randomUUID()));
        participants.forEach(participant -> grantAssignment(result, participant));
        return result;
    }

    private void changeAssignmentAccess(AssignmentPublication.Result result, String column, boolean enabled) {
        assertThat(sql.update("UPDATE assignment_start_test_access SET " + column + "=? WHERE publication_id=UUID_TO_BIN(?)",
                enabled, result.captured().snapshot().id().toString())).isPositive();
    }

    private void assertAssignmentBinding(AttemptStartService.Result result, AssignmentPublication.Result publication, UUID participant) {
        var snapshot = publication.captured().snapshot();
        assertThat(sql.queryForMap("""
                SELECT BIN_TO_UUID(b.assignment_id) assignment_id, BIN_TO_UUID(b.assignment_version_id) version_id,
                       BIN_TO_UUID(s.user_id) participant_id
                FROM attempt_assignment_start_binding b
                JOIN attempt_participant_subject s ON s.attempt_id=b.attempt_id
                WHERE b.attempt_id=UUID_TO_BIN(?)
                """, result.attemptId().toString()))
                .containsEntry("assignment_id", snapshot.assignmentId().toString())
                .containsEntry("version_id", snapshot.id().toString()).containsEntry("participant_id", participant.toString());
        assertThat(result.quizRevisionId()).isEqualTo(snapshot.definition().quizRevisionId());
    }

    private AttemptStartService.Result withAssignmentParticipant(AssignmentParticipant participant,
            AttemptStartService.AssignmentCommand command) {
        authenticate(participant.name());
        try { return starts.startAssignment(command); }
        finally { SecurityContextHolder.clearContext(); }
    }

    @Test void freshStartUsesCurrentPublicationWhileCommittedReplayKeepsOriginalAfterDraftEditAndRepublish() {
        UUID question = draft(QuestionType.TRUE_FALSE);
        UUID oldRevision = publish(0, List.of(question)); binding.bind(quizId, oldRevision);
        var command = command(oldRevision, AnswerOrder.AUTHORED, "original");
        var first = starts.start(command);
        tx.executeWithoutResult(s -> {
            var q = questions.findById(question).orElseThrow(); q.setQuestionText("Later draft"); questions.saveAndFlush(q);
        });
        assertThat(starts.start(command).attemptId()).isEqualTo(first.attemptId());
        UUID next = publish(1, List.of(question)); binding.bind(quizId, next);
        assertThat(starts.start(command).attemptId()).isEqualTo(first.attemptId());
        denied(() -> starts.start(command(oldRevision, AnswerOrder.AUTHORED, "stale")), STALE_PUBLICATION);
        var nextCommand = new AttemptStartService.Command(1, quizId, content(next), 2, CommandReceipt.Key.from("new"),
                BuiltInPracticePreset.REFERENCE, LegacyPracticeRequest.LaunchContext.ORDINARY, "ALL_AT_ONCE", AnswerOrder.AUTHORED);
        assertThat(starts.start(nextCommand).quizRevisionId()).isEqualTo(next);
        assertThat(count("attempt_lifecycle_state")).isEqualTo(2);
        assertThat(revisions.findById(ownerId, oldRevision).orElseThrow().items().get(0).question().questionText()).isEqualTo("Frozen TRUE_FALSE");
    }

    @Test void keyConflictsAndFreshKeysCannotCreateAnotherActiveAttempt() {
        var original = command(prepared(), AnswerOrder.AUTHORED, "shared-key");
        starts.start(original);
        denied(() -> starts.start(command(original.content().quizRevisionId(), AnswerOrder.SHUFFLED_PER_ATTEMPT, "shared-key")), CONFLICT);
        assertThat(count("attempt_lifecycle_state")).isEqualTo(1);
        denied(() -> starts.start(command(original.content().quizRevisionId(), AnswerOrder.AUTHORED, "different-key")), ACTIVE_ATTEMPT);
        assertThat(count("attempt_lifecycle_state")).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(strings = {"INSERT INTO attempt_policy_snapshot", "INSERT INTO attempt_form (",
            "INSERT INTO attempt_participant_subject", "INSERT INTO attempt_lifecycle_state", "UPDATE attempt_lifecycle_state",
            "INSERT INTO attempt_trace_event", "INSERT INTO attempt_allowance_scope", "INSERT INTO attempt_start_binding", "UPDATE attempt_allowance_scope SET", "UPDATE attempt_command_receipt SET"})
    void reachedFailureRollsBackEveryStartWriteThenFreshRetrySucceeds(String checkpoint) {
        var command = command(prepared(), AnswerOrder.AUTHORED, "fault");
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains(checkpoint) && reached.compareAndSet(false, true)) throw new SQLException("Synthetic reached write failure", "08006");
        };
        denied(() -> starts.start(command), PERSISTENCE_UNAVAILABLE);
        observer().reset(); assertThat(reached).isTrue();
        assertNoTargetRows();
        assertThat(count("quiz_publications")).isEqualTo(1);
        assertThat(count("question_revision_contract_bindings")).isEqualTo(5);
        assertCoherent(restarted().start(command), 5);
    }

    /** Fault injection proves propagation at each real SQL boundary; tests below force real InnoDB conflicts. */
    @ParameterizedTest @org.junit.jupiter.params.provider.MethodSource("databaseFailureBoundaries")
    void nestedSqlFailuresRetainSafeReasonsAndRollBackEveryWrite(String checkpoint, int occurrence, int code) {
        var command = command(prepared(), AnswerOrder.AUTHORED, "nested-sql-failure");
        var seen = new AtomicInteger(); var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains(checkpoint) && seen.incrementAndGet() == occurrence) {
                reached.set(true);
                throw new SQLException("Synthetic private SQL diagnostic", code == 1213 ? "40001" : code == 1205 ? "HY000" : "08006", code);
            }
        };
        var expected = code == 1213 ? RETRYABLE : code == 1205 ? IN_PROGRESS : PERSISTENCE_UNAVAILABLE;
        denied(() -> starts.start(command), expected);
        assertThat(reached).isTrue(); assertThat(seen).hasValue(occurrence);
        observer().reset(); assertNoTargetRows();
        assertCoherent(restarted().start(command), 5);
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> databaseFailureBoundaries() {
        record Boundary(String sql, int occurrence) { }
        return List.of(
                new Boundary("SELECT BIN_TO_UUID(user_id) FROM users WHERE username=", 1), // AuthenticatedSubjectResolver.
                new Boundary("LEFT JOIN quiz_revision_items i ON i.quiz_revision_id=r.id", 1), // Contract scope.
                new Boundary("FROM question_revision_contract_bindings b", 1), // Contract resolution.
                new Boundary("INSERT INTO attempt_policy_snapshot", 1),
                new Boundary("SELECT * FROM quiz_revisions WHERE owner_id", 2), // Materializer's read.
                new Boundary("SELECT * FROM quiz_revisions WHERE owner_id", 3), // Option-order service's read.
                new Boundary("INSERT INTO attempt_form (", 1),
                new Boundary("INSERT INTO attempt_form_option_order", 1),
                new Boundary("INSERT INTO attempt_participant_subject", 1),
                new Boundary("INSERT INTO attempt_lifecycle_state", 1),
                new Boundary("UPDATE attempt_lifecycle_state", 1),
                new Boundary("INSERT INTO attempt_trace_event", 1),
                new Boundary("UPDATE attempt_command_receipt SET", 1))
                .stream().flatMap(point -> IntStream.of(1213, 1205, 0).mapToObj(code ->
                        org.junit.jupiter.params.provider.Arguments.of(point.sql(), point.occurrence(), code)));
    }

    @Test void outerJpaRollbackCannotLeaveAReceiptOrAnyTargetEvidence() {
        var command = command(prepared(), AnswerOrder.AUTHORED, "outer");
        tx.executeWithoutResult(status -> {
            var result = starts.start(command);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_trace_event", Integer.class)).isEqualTo(2);
            assertThat(result.replayed()).isFalse();
            status.setRollbackOnly();
        });
        assertNoTargetRows();
        assertCoherent(starts.start(command), 5);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void unknownCommitOutcomeIsReconciledFromDurableStateAfterRestart(boolean committed) {
        var command = command(prepared(), AnswerOrder.AUTHORED, "lost-response");
        var reached = new AtomicBoolean();
        var written = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("UPDATE attempt_command_receipt SET")) written.set(true);
        };
        if (committed) observer().afterCommit = connection -> {
            if (written.get()) { reached.set(true); throw new SQLException("Synthetic lost commit acknowledgement", "08006"); }
        };
        else observer().beforeCommit = connection -> {
            if (written.get()) { connection.rollback(); reached.set(true); throw new SQLException("Synthetic rejected commit", "08006"); }
        };
        denied(() -> starts.start(command), UNKNOWN_OUTCOME);
        observer().reset(); assertThat(written).isTrue(); assertThat(reached).isTrue();
        var durable = targetSnapshot();
        if (!committed) assertNoTargetRows();
        var replay = restarted().start(command);
        assertThat(replay.replayed()).isEqualTo(committed);
        assertCoherent(replay, 5);
        if (committed) assertThat(targetSnapshot()).isEqualTo(durable);
    }

    @ParameterizedTest @CsvSource({"2,false", "2,true"})
    void independentTransactionsHaveARealWinnerAndDeterministicDuplicateOutcome(int isolation, boolean conflicting) throws Exception {
        var original = command(prepared(), AnswerOrder.AUTHORED, "race");
        var other = command(original.content().quizRevisionId(), conflicting ? AnswerOrder.SHUFFLED_PER_ATTEMPT : AnswerOrder.AUTHORED, "race");
        var both = new CyclicBarrier(2);
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_command_receipt")) {
                try { both.await(10, TimeUnit.SECONDS); } catch (Exception failure) { throw new SQLException("Start barrier failed", failure); }
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> raced(original, isolation));
            var b = pool.submit(() -> raced(other, isolation));
            var outcomes = List.of(a.get(25, TimeUnit.SECONDS), b.get(25, TimeUnit.SECONDS));
            observer().reset();
            var successes = outcomes.stream().filter(AttemptStartService.Result.class::isInstance).map(AttemptStartService.Result.class::cast).toList();
            assertThat(successes).hasSize(conflicting ? 1 : 2);
            assertThat(successes.stream().filter(r -> !r.replayed()).count()).isEqualTo(1);
            if (conflicting) assertThat(outcomes).contains(CONFLICT);
            else assertThat(successes.get(0).attemptId()).isEqualTo(successes.get(1).attemptId());
            assertCoherent(successes.get(0), 5);
        } finally { observer().reset(); pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }

    @Test void unauthenticatedForeignPrivateMetadataOnlyAndRoleNamesCannotStart() {
        var command = command(prepared(), AnswerOrder.AUTHORED, "access");
        var positive = starts.start(command); assertCoherent(positive, 5);
        var before = targetSnapshot();
        SecurityContextHolder.clearContext(); denied(() -> starts.start(command), UNAUTHENTICATED);
        String other = "start-other"; UUID id = user(other, true); authenticate(other);
        denied(() -> starts.start(command), ACCESS_DENIED); // QUIZ_UPDATE is only metadata authority.
        grant(id, "QUESTION_UPDATE"); denied(() -> starts.start(command), ACCESS_DENIED);
        tx.executeWithoutResult(s -> {
            sql.update("INSERT INTO roles(role_name,is_default) VALUES ('ADMIN',FALSE) ON DUPLICATE KEY UPDATE is_default=FALSE");
            sql.update("INSERT INTO user_roles(user_id,role_id) SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name='ADMIN'", id.toString());
        });
        // This isolated catalogue's ADMIN role deliberately has no permissions: a name grants none.
        tx.executeWithoutResult(s -> sql.update("DELETE rp FROM role_permissions rp JOIN roles r ON r.role_id=rp.role_id WHERE r.role_name='ADMIN'"));
        denied(() -> starts.start(command), ACCESS_DENIED);
        grant(id, "ATTEMPT_CREATE"); denied(() -> starts.start(command), ACCESS_DENIED);
        grant(id, "QUIZ_ADMIN"); denied(() -> starts.start(command), ACCESS_DENIED);
        assertThat(targetSnapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"QUESTION_ADMIN", "QUIZ_MODERATE"})
    void effectiveFullQuestionEditingAuthorityPermitsPracticeAndRevocationBlocksReplay(String permission) {
        var command = command(prepared(), AnswerOrder.AUTHORED, "editor");
        String editor = "start-editor"; UUID id = user(editor, false); grant(id, "QUESTION_UPDATE", permission);
        authenticate(editor);
        var result = starts.start(command);
        assertThat(sql.queryForObject("SELECT BIN_TO_UUID(user_id) FROM attempt_participant_subject", String.class)).isEqualTo(id.toString());
        var stored = targetSnapshot();
        tx.executeWithoutResult(s -> sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", id.toString()));
        denied(() -> starts.start(command), ACCESS_DENIED);
        assertThat(targetSnapshot()).isEqualTo(stored);
        assertThat(result.attemptId()).isNotNull();
    }

    @ParameterizedTest @ValueSource(strings = {"deactivate", "delete-user", "delete-quiz", "transfer-quiz"})
    void changedCurrentAccessDeniesReplayWithoutDisclosingOrChangingTheOriginal(String change) {
        var command = command(prepared(), AnswerOrder.AUTHORED, "current-access"); starts.start(command);
        UUID other = user("start-recipient", true);
        var stored = targetSnapshot();
        tx.executeWithoutResult(s -> {
            switch (change) {
                case "deactivate" -> sql.update("UPDATE users SET is_active=FALSE WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
                case "delete-user" -> sql.update("UPDATE users SET is_deleted=TRUE WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
                case "delete-quiz" -> sql.update("UPDATE quizzes SET is_deleted=TRUE WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString());
                case "transfer-quiz" -> sql.update("UPDATE quizzes SET creator_id=UUID_TO_BIN(?) WHERE quiz_id=UUID_TO_BIN(?)", other.toString(), quizId.toString());
            }
        });
        denied(() -> starts.start(command), ACCESS_DENIED);
        assertThat(targetSnapshot()).isEqualTo(stored);
    }

    @ParameterizedTest @ValueSource(strings = {"ONE_BY_ONE", "TIMED", "SECTIONS", "UNKNOWN"})
    void unsupportedModesHaveExactReasonsAndNoTargetEffects(String mode) {
        UUID revision = prepared();
        tx.executeWithoutResult(s -> sql.update("UPDATE quizzes SET is_timer_enabled=TRUE,timer_duration_min=10 WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString()));
        var request = new AttemptStartService.Command(1, quizId, content(revision), 1, CommandReceipt.Key.from(mode),
                BuiltInPracticePreset.REFERENCE, LegacyPracticeRequest.LaunchContext.ORDINARY, mode, AnswerOrder.AUTHORED);
        denied(() -> starts.start(request), List.of("SECTIONS", "UNKNOWN").contains(mode) ? UNSUPPORTED_LEGACY_MODE : UNSUPPORTED_CAPABILITY);
        assertNoTargetRows();
        assertCoherent(starts.start(command(revision, AnswerOrder.AUTHORED, "positive")), 5);
    }

    @Test void assignmentUnknownPresetAndUnboundOrUnknownContractsNeverFallBackToMutableQuestions() {
        UUID revision = prepared();
        var assignment = new AttemptStartService.Command(1, quizId, content(revision), 1, CommandReceipt.Key.from("assignment"),
                BuiltInPracticePreset.REFERENCE, LegacyPracticeRequest.LaunchContext.ASSIGNMENT, "ALL_AT_ONCE", AnswerOrder.AUTHORED);
        denied(() -> starts.start(assignment), UNSUPPORTED_CAPABILITY);
        var future = new AttemptStartService.Command(1, quizId, content(revision), 1, CommandReceipt.Key.from("future"),
                new PresetReference("FREE_PRACTICE", 2), LegacyPracticeRequest.LaunchContext.ORDINARY, "ALL_AT_ONCE", AnswerOrder.AUTHORED);
        denied(() -> starts.start(future), UNSUPPORTED_PRESET);
        tx.executeWithoutResult(s -> sql.update("DELETE FROM question_revision_contract_bindings"));
        var good = command(revision, AnswerOrder.AUTHORED, "contracts");
        denied(() -> starts.start(good), CONTRACT_UNAVAILABLE); assertNoTargetRows();
        binding.bind(quizId, revision);
        tx.executeWithoutResult(s -> sql.update("UPDATE question_revision_contract_bindings SET scoring_contract_version=99"));
        denied(() -> starts.start(good), CONTRACT_UNAVAILABLE); assertNoTargetRows();
        tx.executeWithoutResult(s -> sql.update("UPDATE question_revision_contract_bindings SET scoring_contract_version=1"));
        assertCoherent(starts.start(good), 5);
    }

    @Test void disabledLegacyTimerKeepsTheCapturedUntimedPolicy() throws Exception {
        UUID revision = prepared();
        tx.executeWithoutResult(s -> sql.update("UPDATE quizzes SET is_timer_enabled=FALSE,timer_duration_min=10 WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString()));
        var command = new AttemptStartService.Command(1, quizId, content(revision), 1, CommandReceipt.Key.from("disabled"),
                BuiltInPracticePreset.REFERENCE, LegacyPracticeRequest.LaunchContext.ORDINARY, "TIMED", AnswerOrder.AUTHORED);
        var result = starts.start(command);
        tx.executeWithoutResult(s -> sql.update("UPDATE quizzes SET is_timer_enabled=TRUE WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString()));
        assertThat(starts.start(command).attemptId()).isEqualTo(result.attemptId());
        var policy = JSON.readTree(sql.queryForObject("SELECT canonical_json FROM attempt_policy_snapshot", String.class));
        assertThat(policy.at("/policy/timing/mode").asText()).isEqualTo("NONE");
    }

    private List<UUID> mixedDrafts(int size) {
        return drafts(IntStream.range(0, size).mapToObj(i -> FAMILIES.get(i % FAMILIES.size())).toList());
    }

    @Test
    void draftBanksCommitOnceAndLoadTheQuizOnceRegardlessOfSize() {
        for (int size : List.of(5, 40)) {
            quizId = newQuiz();
            var commits = new AtomicInteger();
            observer().reset();
            observer().afterCommit = connection -> commits.incrementAndGet();
            List<UUID> ids;
            try {
                ids = mixedDrafts(size);
                assertThat(commits.get()).isOne();
                assertThat(observer().selects.stream()
                        .filter(statement -> statement.toLowerCase(Locale.ROOT).contains(" from quizzes "))).hasSize(1);
            } finally {
                observer().reset();
            }
            assertThat(ids).hasSize(size).doesNotHaveDuplicates();
            var saved = questions.findBatchQuestions(quizId, ids).stream()
                    .collect(java.util.stream.Collectors.toMap(Question::getId, question -> question));
            assertThat(saved).hasSize(size);
            for (int i = 0; i < ids.size(); i++) {
                var question = saved.get(ids.get(i));
                assertThat(question.getType()).isEqualTo(FAMILIES.get(i % FAMILIES.size()));
                assertThat(question.getSourceOwnerId()).isEqualTo(ownerId);
            }
        }
    }

    @Test void sourceAndRelationshipReadsStayBoundedAcrossSeveralQuizzesAndLargerForms(TestReporter reporter) {
        List<Integer> reads = new ArrayList<>();
        List<Integer> replayReads = new ArrayList<>();
        for (int size : List.of(5, 10, 20)) {
            quizId = newQuiz();
            var ids = mixedDrafts(size);
            UUID revision = publish(0, ids); binding.bind(quizId, revision);
            var command = command(revision, AnswerOrder.AUTHORED, "measure-" + size);
            observer().selects.clear();
            starts.start(command);
            reads.add(observer().selects.size());
            observer().selects.clear(); starts.start(command);
            replayReads.add(observer().selects.size());
        }
        assertThat(reads.get(0)).isPositive();
        assertThat(reads).allMatch(n -> n.equals(reads.get(0)));
        assertThat(replayReads).allMatch(n -> n > 0 && n <= 7 && n.equals(replayReads.get(0)));
        reporter.publishEntry("startSelectCountsFor5_10_20Items", reads.toString());
        reporter.publishEntry("replaySelectCountsFor5_10_20Items", replayReads.toString());
    }
    @ParameterizedTest @CsvSource({"2,false", "2,true"})
    void freshPublicationIsVisibleToStartInsideExistingSnapshot(int isolation, boolean rollback) throws Exception {
        var questions = drafts(FAMILIES);
        UUID oldRevision = publish(0, questions); binding.bind(quizId, oldRevision);
        var pool = Executors.newSingleThreadExecutor();
        var outer = new TransactionTemplate(manager); outer.setIsolationLevel(isolation);
        var request = new AtomicReference<AttemptStartService.Command>();
        try {
            var result = outer.execute(status -> {
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM quiz_revisions", Integer.class)).isEqualTo(1);
                UUID next;
                try {
                    next = pool.submit(() -> {
                        authenticate(username);
                        try {
                            tx.executeWithoutResult(s -> questions.forEach(id -> {
                                var changed = this.questions.findById(id).orElseThrow();
                                changed.setQuestionText("New publication " + changed.getType());
                                this.questions.saveAndFlush(changed);
                            }));
                            UUID revision = publish(1, questions); binding.bind(quizId, revision);
                            return revision;
                        } finally { SecurityContextHolder.clearContext(); }
                    }).get(20, TimeUnit.SECONDS);
                } catch (Exception error) { throw new AssertionError(error); }
                assertThat(next).isNotEqualTo(oldRevision);
                var access = sources.lockAccess(ownerId, quizId);
                assertThat(access.currentRevisionId()).isEqualTo(next);
                assertThat(access.publicationVersion()).isEqualTo(2);
                request.set(new AttemptStartService.Command(1, quizId, content(next), 2, CommandReceipt.Key.from("fresh-after-snapshot"),
                        BuiltInPracticePreset.REFERENCE, LegacyPracticeRequest.LaunchContext.ORDINARY, "ALL_AT_ONCE", AnswerOrder.SHUFFLED_PER_ATTEMPT));
                var started = starts.start(request.get());
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_trace_event", Integer.class)).isEqualTo(2);
                if (rollback) status.setRollbackOnly();
                return started;
            });
            if (rollback) {
                assertNoTargetRows();
                var retry = restarted().start(request.get());
                assertThat(retry.replayed()).isFalse(); assertCoherent(retry, 5);
            } else {
                assertCoherent(result, 5);
                assertThat(restarted().start(request.get()).attemptId()).isEqualTo(result.attemptId());
            }
        } finally { pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }

    @ParameterizedTest @ValueSource(ints = {2})
    void differentKeysConcurrentStartHaveOneActiveWinner(int isolation) throws Exception {
        UUID revision = prepared();
        var a = command(revision, AnswerOrder.AUTHORED, "independent-A");
        var b = command(revision, AnswerOrder.AUTHORED, "independent-B");
        var barrier = new CyclicBarrier(2);
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_command_receipt")) {
                try { barrier.await(10, TimeUnit.SECONDS); }
                catch (Exception e) { throw new SQLException("Start barrier failed", e); }
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> raced(a, isolation)); var second = pool.submit(() -> raced(b, isolation));
            var outcomes = List.of(first.get(25, TimeUnit.SECONDS), second.get(25, TimeUnit.SECONDS));
            assertThat(outcomes.stream().filter(AttemptStartService.Result.class::isInstance)).hasSize(1);
            assertThat(outcomes).contains(ACTIVE_ATTEMPT);
            assertThat(observer().sqlErrorCodes).isEmpty();
            assertThat(count("attempt_lifecycle_state")).isEqualTo(1);
            assertThat(count("attempt_command_receipt")).isEqualTo(1);
            assertThat(count("attempt_start_binding")).isEqualTo(1);
            assertThat(count("attempt_trace_event")).isEqualTo(2);
        } finally { observer().reset(); pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }

    @ParameterizedTest @ValueSource(ints = {-1, 2})
    void realAuthorizationDeadlockRetainsRetryableReasonAndNoPartialWrites(int isolation) throws Exception {
        var command = command(prepared(), AnswerOrder.AUTHORED, "deadlock");
        sql.execute("CREATE TABLE start_deadlock_weight (id INT PRIMARY KEY, value INT) ENGINE=InnoDB");
        var quizLocked = new CountDownLatch(1); var actorLocked = new CountDownLatch(1);
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("username <> 'anonymous' FOR SHARE")) actorLocked.countDown();
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var editor = pool.submit(() -> tx.executeWithoutResult(status -> {
                for (int i = 0; i < 100; i++) sql.update("INSERT INTO start_deadlock_weight VALUES (?,0)", i);
                sql.update("UPDATE quizzes SET title='Concurrent edit' WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString());
                quizLocked.countDown();
                try { assertThat(actorLocked.await(10, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                sql.update("UPDATE users SET is_active=TRUE WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
            }));
            assertThat(quizLocked.await(10, TimeUnit.SECONDS)).isTrue();
            var start = pool.submit(() -> {
                authenticate(username);
                try {
                    if (isolation == -1) return (Object) starts.start(command);
                    var outer = new TransactionTemplate(manager); outer.setIsolationLevel(isolation);
                    return outer.execute(status -> starts.start(command));
                }
                catch (AttemptStartException failure) {
                    assertThat(failure.getCause()).isNull(); assertThat(failure.getSuppressed()).isEmpty();
                    return failure.reason();
                }
                finally { SecurityContextHolder.clearContext(); }
            });
            Object result = start.get(20, TimeUnit.SECONDS); editor.get(20, TimeUnit.SECONDS);
            assertThat(observer().sqlErrorCodes).as("The database really chose a deadlock victim").contains(1213);
            observer().reset(); assertNoTargetRows();
            assertThat(result).isEqualTo(RETRYABLE);
            assertCoherent(restarted().start(command), 5);
        } finally {
            observer().reset(); pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
            sql.execute("DROP TABLE start_deadlock_weight");
        }
    }

    @ParameterizedTest @ValueSource(ints = {2})
    void realAuthorizationLockTimeoutRetainsInProgressWithoutRetryOrWrites(int isolation) throws Exception {
        var command = command(prepared(), AnswerOrder.AUTHORED, "access-timeout");
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1);
        var authorizations = new AtomicInteger();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("username <> 'anonymous' FOR SHARE")) authorizations.incrementAndGet();
        };
        var pool = Executors.newSingleThreadExecutor();
        try {
            var editor = pool.submit(() -> tx.executeWithoutResult(status -> {
                sql.update("UPDATE quizzes SET title='Concurrent edit' WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString());
                locked.countDown();
                try { assertThat(release.await(15, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new AssertionError(failure); }
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            var outer = new TransactionTemplate(manager); outer.setIsolationLevel(isolation);
            denied(() -> outer.execute(status -> {
                int previous = sql.queryForObject("SELECT @@SESSION.innodb_lock_wait_timeout", Integer.class);
                sql.execute("SET SESSION innodb_lock_wait_timeout=1");
                try { return starts.start(command); }
                finally { sql.execute("SET SESSION innodb_lock_wait_timeout=" + previous); }
            }), IN_PROGRESS);
            assertThat(observer().sqlErrorCodes).containsExactly(1205);
            assertThat(authorizations).hasValue(1);
            observer().reset(); assertNoTargetRows();
            release.countDown(); editor.get(10, TimeUnit.SECONDS);
            assertCoherent(restarted().start(command), 5);
        } finally {
            release.countDown(); observer().reset(); pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest @ValueSource(ints = {2})
    void nestedContractLockTimeoutPreservesInProgressAndRollback(int isolation) throws Exception {
        UUID revision = prepared();
        var command = command(revision, AnswerOrder.AUTHORED, "contract-timeout");
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var binder = pool.submit(() -> tx.executeWithoutResult(status -> {
                contracts.declareScope(ownerId, Set.of(revision),
                        uk.gegc.quizmaker.features.question.domain.model.contract.ContractScopeIntent.WRITE);
                contracts.resolve(ownerId, revision);
                locked.countDown();
                try { assertThat(release.await(15, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException failure) { throw new AssertionError(failure); }
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            var outer = new TransactionTemplate(manager); outer.setIsolationLevel(isolation);
            AttemptStartException.Reason actual;
            try {
                outer.execute(status -> {
                    int previous = sql.queryForObject("SELECT @@SESSION.innodb_lock_wait_timeout", Integer.class);
                    sql.execute("SET SESSION innodb_lock_wait_timeout=1");
                    try { return starts.start(command); }
                    finally { sql.execute("SET SESSION innodb_lock_wait_timeout=" + previous); }
                });
                throw new AssertionError("A blocked start must time out");
            } catch (AttemptStartException failure) {
                assertThat(failure.getCause()).isNull(); assertThat(failure.getSuppressed()).isEmpty();
                actual = failure.reason();
            }
            assertThat(observer().sqlErrorCodes).containsExactly(1205);
            observer().reset(); assertNoTargetRows();
            release.countDown(); binder.get(10, TimeUnit.SECONDS);
            assertCoherent(restarted().start(command), 5);
            assertThat(actual).isEqualTo(IN_PROGRESS);
        } finally {
            release.countDown(); observer().reset(); pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest @ValueSource(ints = {2})
    void nestedContractDeadlockPreservesRetryableAndRollback(int isolation) throws Exception {
        UUID revision = prepared();
        var command = command(revision, AnswerOrder.AUTHORED, "contract-deadlock");
        sql.execute("CREATE TABLE nested_start_deadlock_weight (id INT PRIMARY KEY, value INT) ENGINE=InnoDB");
        var held = new CountDownLatch(1); var starting = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var editor = pool.submit(() -> tx.executeWithoutResult(status -> {
                for (int i = 0; i < 100; i++) sql.update("INSERT INTO nested_start_deadlock_weight VALUES (?,0)", i);
                contracts.declareScope(ownerId, Set.of(revision),
                        uk.gegc.quizmaker.features.question.domain.model.contract.ContractScopeIntent.WRITE);
                contracts.resolve(ownerId, revision);
                held.countDown();
                try { assertThat(starting.await(10, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException failure) { throw new AssertionError(failure); }
                sql.update("UPDATE quizzes SET title='Concurrent edit' WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString());
            }));
            assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
            observer().beforeSql = (statement, connection) -> {
                if (statement.contains("SELECT locked.id FROM")) starting.countDown();
            };
            Object actual = pool.submit(() -> raced(command, isolation)).get(20, TimeUnit.SECONDS);
            editor.get(20, TimeUnit.SECONDS);
            assertThat(observer().sqlErrorCodes).contains(1213);
            observer().reset(); assertNoTargetRows();
            assertCoherent(restarted().start(command), 5);
            assertThat(actual).isEqualTo(RETRYABLE);
        } finally {
            starting.countDown(); observer().reset(); pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
            sql.execute("DROP TABLE nested_start_deadlock_weight");
        }
    }
    private UUID prepared() {
        var revision = publish(0, drafts(FAMILIES));
        binding.bind(quizId, revision);
        return revision;
    }
    private static ContentPolicy content(UUID revision) {
        return new ContentPolicy(revision, 1, FormMode.PRECOMPUTED, SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED);
    }
    private AttemptStartService.Command command(UUID revision, AnswerOrder order, String key) {
        return new AttemptStartService.Command(1, quizId, content(revision), 1, CommandReceipt.Key.from(key),
                BuiltInPracticePreset.REFERENCE, LegacyPracticeRequest.LaunchContext.ORDINARY, "ALL_AT_ONCE", order);
    }
    @Test void allStartKeepsThePreExtensionFingerprintAndExplicitAllReplaysTheSameReceipt() throws Exception {
        var command = command(prepared(), AnswerOrder.AUTHORED, "historical-all");
        var result = starts.start(command);
        var historical = JSON.readTree("""
                {"version":1,"quiz":"%s","revision":"%s","publicationVersion":1,"revisionVersion":1,
                 "formMode":"PRECOMPUTED","sections":"IMPLICIT_FLAT","cases":"NOT_CONFIGURED",
                 "preset":"FREE_PRACTICE","presetVersion":1,"context":"ORDINARY","legacyMode":"ALL_AT_ONCE","answerOrder":"AUTHORED"}
                """.formatted(quizId, command.content().quizRevisionId()));
        var expected = uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput.fingerprint(1, historical);
        assertThat(sql.queryForObject("SELECT input_hash FROM attempt_command_receipt", String.class)).isEqualTo(expected.digest());
        var replay = starts.start(selected(command, Configuration.all()));
        assertThat(replay.replayed()).isTrue(); assertThat(replay.attemptId()).isEqualTo(result.attemptId());
    }

    @ParameterizedTest @EnumSource(value = SelectionMode.class, names = "STRATIFIED", mode = EnumSource.Mode.EXCLUDE)
    void selectedStartsPersistRealAlgorithmEvidenceAndResumeWithoutRequiringTheSeedAgain(SelectionMode mode) throws Exception {
        UUID revision = prepared();
        var bank = revisions.findById(ownerId, revision).orElseThrow().items().stream().map(i -> i.id()).toList();
        Configuration config = switch (mode) {
            case ALL -> Configuration.all();
            case MANUAL_SET -> Configuration.manualSet(List.of(bank.get(3), bank.get(1)));
            case RANDOM_COUNT -> Configuration.randomCount(2);
            case RANDOM_PERCENTAGE -> Configuration.randomPercentage(3300); // ceil(5 * .33) = 2
            case STRATIFIED -> throw new AssertionError("Stratified selection uses its own immutable bank fixture");
        };
        var command = selected(command(revision, AnswerOrder.SHUFFLED_PER_ATTEMPT, "selected"), config);
        var result = randomStarts().start(command);
        assertCoherent(result, mode == SelectionMode.ALL ? 5 : 2);
        var captured = tx.execute(status -> formRepository.findSelection(ownerId, result.formId()).orElseThrow());
        assertThat(captured.configuration()).isEqualTo(config);
        var form = tx.execute(status -> formRepository.findByIds(ownerId, List.of(result.formId())).get(0));
        var ids = form.items().stream().map(i -> i.sourceItemId()).toList();
        assertThat(ids).doesNotHaveDuplicates().isSubsetOf(bank);
        assertThat(bank.stream().filter(ids::contains).toList()).isEqualTo(ids);
        if (mode == SelectionMode.MANUAL_SET) assertThat(ids).containsExactly(bank.get(1), bank.get(3));
        if (config.strategy().random()) {
            String receipt = sql.queryForObject("SELECT BIN_TO_UUID(id) FROM attempt_command_receipt", String.class);
            assertThat(captured.random().context().operationId()).isEqualTo(UUID.fromString(receipt));
            assertThat(captured.random().candidateCount()).isEqualTo(5);
            assertThat(captured.random().selectedCount()).isEqualTo(2);
            assertThat(captured.random().keyVersion()).isEqualTo(7);
        }
        var resolution = sql.queryForObject("SELECT canonical_json FROM attempt_policy_snapshot", String.class);
        assertThat(JSON.readTree(resolution).at("/policy/questionSelection/mode").asText()).isEqualTo(mode.name());
        var before = targetSnapshot();
        // A reconstructed receipt service and an unavailable seed source must read committed state.
        var replay = withSelector(input -> { throw new AssertionError("Committed replay must not select again"); }).start(command);
        assertThat(replay.attemptId()).isEqualTo(result.attemptId()); assertThat(replay.replayed()).isTrue();
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(JSON.writeValueAsString(result)).doesNotContain("seed", "candidate", "selection", "configuration");
    }

    @Test void topicQuotasUseOnlyPublishedIdsAndReplayAfterCatalogueChanges() throws Exception {
        grant(ownerId, "TAG_READ");
        var bank = drafts(Collections.nCopies(10, QuestionType.TRUE_FALSE), index -> 2);
        var javaTopic = UUID.randomUUID();
        var spring = UUID.randomUUID();
        for (var topic : List.of(javaTopic, spring)) {
            String name = topic.equals(javaTopic) ? "java" : "spring";
            sql.update("""
                    INSERT INTO topic_tags(id,scope_kind,scope_id,display_name,name_key,created_by,create_command,original_name)
                    VALUES(UUID_TO_BIN(?),'PERSONAL_AUTHOR',UUID_TO_BIN(?),?,?,UUID_TO_BIN(?),UUID_TO_BIN(UUID()),?)
                    """, topic.toString(), ownerId.toString(), name, name, ownerId.toString(), name);
            for (int i = 0; i < bank.size(); i++) {
                if (i == 9 || (i < 5) == topic.equals(javaTopic))
                    sql.update("INSERT INTO question_topic_bindings VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?))",
                            bank.get(i).toString(), topic.toString());
            }
        }
        var queries = new ArrayList<String>();
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("FROM question_topic_bindings")) queries.add(statement);
        };
        UUID revision;
        try {
            revision = publish(0, bank);
            assertThat(queries).hasSize(1);
        } finally {
            observer().reset();
        }
        binding.bind(quizId, revision);
        var config = Configuration.stratified(10, new StratifiedQuotas(1, new UUID(0, 799),
                List.of(new Share(new Bucket(javaTopic, null), 5_000), new Share(new Bucket(spring, null), 5_000))));
        var command = selected(command(revision, AnswerOrder.AUTHORED, "topic-quota"), config);
        var started = randomStarts().start(command);
        assertCoherent(started, 10);
        var evidence = tx.execute(status -> formRepository.findSelection(ownerId, started.formId()).orElseThrow());
        var frozen = revisions.findById(ownerId, revision).orElseThrow();
        assertThat(evidence.matchesRevision(frozen)).isTrue();
        assertThat(evidence.allocation()).hasSize(10).extracting(a -> a.itemId()).doesNotHaveDuplicates();
        assertThat(evidence.allocation().stream().filter(a -> a.bucket().topicId().equals(spring))).hasSize(5);
        var both = frozen.items().stream().filter(i -> i.question().topicIds().size() == 2).findFirst().orElseThrow();
        assertThat(both.question().topicIds()).containsExactlyInAnyOrder(javaTopic, spring);
        assertThat(evidence.allocation()).anyMatch(a -> a.itemId().equals(both.id()) && a.bucket().topicId().equals(spring));

        sql.update("DELETE FROM question_topic_bindings");
        sql.update("UPDATE topic_tags SET display_name='Framework',name_key='framework',row_version=2 WHERE id=UUID_TO_BIN(?)",
                spring.toString());
        sql.update("UPDATE topic_tags SET retired=TRUE,row_version=row_version+1 WHERE scope_id=UUID_TO_BIN(?)",
                ownerId.toString());
        assertThat(revisions.findById(ownerId, revision)).contains(frozen);
        assertThat(tx.execute(status -> formRepository.findSelection(ownerId, started.formId()).orElseThrow())
                .allocation()).isEqualTo(evidence.allocation());
        var replay = withSelector(input -> { throw new AssertionError("Cannot select again"); }).start(command);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.formId()).isEqualTo(started.formId());
        assertThat(JSON.writeValueAsString(replay)).doesNotContain(javaTopic.toString(), spring.toString(), "allocation");
    }

    @Test void stratifiedStartPersistsTenQuestionsWithExactRevisionQuotasAndReplaysWithoutSelecting() throws Exception {
        var revision = gradedBank();
        var config = stratifiedTen(4_000, 4_000, 2_000);
        var command = selected(command(revision, AnswerOrder.AUTHORED, "stratified-ten"), config);
        var started = randomStarts().start(command);
        assertCoherent(started, 10);
        var evidence = tx.execute(status -> formRepository.findSelection(ownerId, started.formId()).orElseThrow());
        var immutableItems = revisions.findById(ownerId, revision).orElseThrow().items().stream()
                .collect(java.util.stream.Collectors.toMap(item -> item.id(), item -> item.question().difficultyLevel().grade()));
        assertThat(evidence.configuration()).isEqualTo(config);
        assertThat(evidence.random().candidateCount()).isEqualTo(15);
        assertThat(evidence.allocation()).hasSize(10).allSatisfy(entry ->
                assertThat(immutableItems.get(entry.itemId())).isEqualTo(entry.bucket().difficulty()));
        assertThat(evidence.allocation().stream().collect(java.util.stream.Collectors.groupingBy(
                entry -> entry.bucket().difficulty(), java.util.stream.Collectors.counting())))
                .containsExactlyInAnyOrderEntriesOf(Map.of(2, 4L, 3, 4L, 4, 2L));
        var before = targetSnapshot();
        var replay = withSelector(input -> { throw new AssertionError("Committed replay must use the saved form"); }).start(command);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.formId()).isEqualTo(started.formId());
        denied(() -> randomStarts().start(selected(command, stratifiedTen(3_000, 4_000, 3_000))), CONFLICT);
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(JSON.writeValueAsString(started)).doesNotContain("allocation", "quotas", "seed", "equivalenceGroup");
    }

    @Test void ordinaryRandomTenKeepsItsExistingStrategyWithoutQuotaEvidence() {
        var revision = gradedBank();
        var ordinary = randomStarts().start(selected(command(revision, AnswerOrder.AUTHORED, "plain-random-ten"),
                Configuration.randomCount(10)));
        assertCoherent(ordinary, 10);
        var ordinaryEvidence = tx.execute(status -> formRepository.findSelection(ownerId, ordinary.formId()).orElseThrow());
        assertThat(ordinaryEvidence.configuration()).isEqualTo(Configuration.randomCount(10));
        assertThat(ordinaryEvidence.random().selectedCount()).isEqualTo(10);
        assertThat(ordinaryEvidence.allocation()).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void flatMaterializationRejectsFalseQuotaEvidence(boolean corruptBankSize) {
        var revisionId = gradedBank();
        var revision = revisions.findById(ownerId, revisionId).orElseThrow();
        var config = stratifiedTen(4_000, 4_000, 2_000);
        var bank = corruptBankSize ? IntStream.of(0, 1, 2, 3, 5, 6, 7, 8, 10, 11)
                .mapToObj(revision.items()::get).toList() : revision.items().stream().limit(10).toList();
        var ids = bank.stream().map(item -> item.id()).toList();
        var order = AuthoredQuestionOrder.order(AuthoredQuestionOrder.Input.fromRevision(
                BuiltInPracticePreset.V1.bindContent(content(revisionId)), revision, ids));
        var form = new FixedForm(UUID.randomUUID(), 1, revisionId, IntStream.range(0, ids.size())
                .mapToObj(i -> new FixedForm.Item(UUID.randomUUID(), ids.get(i), i)).toList());
        var allocation = IntStream.range(0, ids.size()).mapToObj(i -> new Allocation(
                ids.get(i), config.quotas().shares().get(i / 4).bucket())).toList();
        var evidence = new Evidence(1, 1, revisionId, 1, config,
                new RandomEvidence(1, new SelectionContext(1, UUID.randomUUID()), 7, "0".repeat(64), corruptBankSize ? 14 : 15, 10),
                allocation);
        var result = new QuestionSelection.Result(1, evidence, ids);
        var supplied = new FixedFormMaterializer.Command(form, result, order,
                new AnswerOrderingPolicy(AnswerOrder.AUTHORED, 1));
        assertThatThrownBy(() -> materializer.materializeSelected(ownerId, supplied))
                .isInstanceOfSatisfying(FormMaterializationException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(FormMaterializationException.Reason.INPUT_MISMATCH));
        assertNoTargetRows();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void corruptedQuotaEvidenceDeniesReplayDeliveryAnswersSubmissionAndGrading(boolean corruptBankSize) {
        var revision = gradedBank();
        grant(ownerId, "ATTEMPT_READ", "ATTEMPT_CREATE");
        var command = selected(command(revision, AnswerOrder.AUTHORED, "allocated-then-corrupted"),
                stratifiedTen(4_000, 4_000, 2_000));
        var starts = randomStarts();
        var start = starts.start(command);
        var visible = delivery.read(start.attemptId());
        var clean = tx.execute(status -> formRepository.findSelection(ownerId, start.formId()).orElseThrow());
        var corrupted = corruptBankSize ? smallerCandidateCount(clean) : swappedDifficulty(clean);
        writeSelection(start.formId(), corrupted);

        assertThatThrownBy(() -> tx.execute(status -> formRepository.findSelection(ownerId, start.formId())))
                .isInstanceOfSatisfying(FixedFormException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(FixedFormException.Reason.INVALID_STORED_FORM));
        denied(() -> starts.start(command), MATERIAL_UNAVAILABLE);
        assertThatThrownBy(() -> delivery.read(start.attemptId())).isInstanceOf(AttemptDeliveryException.class);
        var item = visible.form().items().get(0);
        var answer = new ResponseAcceptanceService.Command(start.attemptId(), item.id(), visible.stateVersion(),
                CommandReceipt.Key.from("answer"), QuestionType.TRUE_FALSE, JSON.createObjectNode().put("answer", true));
        var submit = new AttemptSubmissionService.Command(start.attemptId(), visible.stateVersion(), true,
                CommandReceipt.Key.from("submit"));
        assertThatThrownBy(() -> responseAcceptance.accept(answer)).isInstanceOf(ResponseAcceptanceException.class);
        assertThatThrownBy(() -> submissions.submit(submit)).isInstanceOf(AttemptSubmissionException.class);
        assertThat(count("attempt_accepted_response")).isZero();
        assertThat(count("attempt_submission")).isZero();

        writeSelection(start.formId(), clean);
        assertThat(starts.start(command).replayed()).isTrue();
        var accepted = responseAcceptance.accept(answer);
        var submitted = submissions.submit(new AttemptSubmissionService.Command(start.attemptId(), accepted.stateVersion(),
                true, CommandReceipt.Key.from("submit")));
        writeSelection(start.formId(), corrupted);
        assertThatThrownBy(() -> grades.finalizeSubmission(submitted.submissionId()))
                .isInstanceOfSatisfying(AutomaticResultException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(AutomaticResultException.Reason.CORRUPT));
        assertThat(count("attempt_automatic_result")).isZero();
        writeSelection(start.formId(), clean);
        assertThat(grades.finalizeSubmission(submitted.submissionId()).items()).hasSize(10);
    }

    private void writeSelection(UUID form, Evidence evidence) {
        assertThat(sql.update("UPDATE attempt_form_selection SET evidence_json=? WHERE form_id=UUID_TO_BIN(?)",
                SelectionEvidenceJson.encode(evidence), form.toString())).isOne();
    }

    private static Evidence swappedDifficulty(Evidence evidence) {
        var allocation = new ArrayList<>(evidence.allocation());
        var first = allocation.get(0);
        var other = allocation.stream().filter(place -> !place.bucket().equals(first.bucket())).findFirst().orElseThrow();
        allocation.set(allocation.indexOf(other), new Allocation(other.itemId(), first.bucket()));
        allocation.set(0, new Allocation(first.itemId(), other.bucket()));
        return new Evidence(evidence.version(), evidence.inputVersion(), evidence.quizRevisionId(),
                evidence.revisionSchemaVersion(), evidence.configuration(), evidence.random(), allocation);
    }

    private static Evidence smallerCandidateCount(Evidence evidence) {
        var random = evidence.random();
        assertThat(random.candidateCount()).isEqualTo(15);
        var changed = new RandomEvidence(random.version(), random.context(), random.keyVersion(), random.seedFingerprint(),
                14, random.selectedCount());
        return new Evidence(evidence.version(), evidence.inputVersion(), evidence.quizRevisionId(),
                evidence.revisionSchemaVersion(), evidence.configuration(), changed, evidence.allocation());
    }

    @Test void stratifiedStartRejectsAnImpossibleQuotaAndRollsBackAfterEvidenceWasWritten() {
        var revision = gradedBank();
        var command = command(revision, AnswerOrder.AUTHORED, "stratified-fault");
        denied(() -> randomStarts().start(selected(command, stratifiedTen(2_000, 2_000, 6_000))), SELECTION_REJECTED);
        assertNoTargetRows();

        var valid = selected(command, stratifiedTen(4_000, 4_000, 2_000));
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_form_selection") && reached.compareAndSet(false, true)) {
                assertThat(count("attempt_form_selection")).isEqualTo(1);
                assertThat(count("attempt_form_item")).isEqualTo(10);
                throw new SQLException("Synthetic quota evidence write failure", "08006");
            }
        };
        try {
            denied(() -> randomStarts().start(valid), PERSISTENCE_UNAVAILABLE);
        } finally {
            observer().reset();
        }
        assertThat(reached).isTrue();
        assertNoTargetRows();
        assertCoherent(randomStarts().start(valid), 10);
    }

    private UUID gradedBank() {
        var bank = drafts(Collections.nCopies(15, QuestionType.TRUE_FALSE), index -> 2 + index / 5);
        var revision = publish(0, bank);
        binding.bind(quizId, revision);
        return revision;
    }

    private static Configuration stratifiedTen(int easy, int medium, int hard) {
        return Configuration.stratified(10, new StratifiedQuotas(1, new UUID(0, 604),
                List.of(new Share(new Bucket(null, 2), easy), new Share(new Bucket(null, 3), medium),
                        new Share(new Bucket(null, 4), hard))));
    }

    @ParameterizedTest @ValueSource(strings = {"INSERT INTO attempt_form_selection", "INSERT INTO attempt_participant_subject", "UPDATE attempt_command_receipt SET"})
    void selectedStartReachedWriteFailuresRollBackFormEvidenceAndReceiptBeforeSuccessfulRetry(String checkpoint) {
        var command = selected(command(prepared(), AnswerOrder.AUTHORED, "selected-fault"), Configuration.randomCount(2));
        AtomicBoolean reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains(checkpoint) && reached.compareAndSet(false, true)) throw new SQLException("Synthetic selected write failure", "08006");
        };
        denied(() -> randomStarts().start(command), PERSISTENCE_UNAVAILABLE);
        observer().reset(); assertThat(reached).isTrue(); assertNoTargetRows();
        assertCoherent(randomStarts().start(command), 2);
    }

    @ParameterizedTest @CsvSource({"0,ALL", "1213,ALL", "1205,ALL", "0,RANDOM_COUNT", "1213,RANDOM_COUNT", "1205,RANDOM_COUNT", "0,TIMED", "1213,TIMED", "1205,TIMED"})
    void startSqlFailuresAreSanitizedBeforeTransactionLoggingAndKeepRollbackAndRetry(int code, String capability) {
        boolean timed = capability.equals("TIMED");
        var mode = timed ? SelectionMode.ALL : SelectionMode.valueOf(capability);
        var config = mode == SelectionMode.ALL ? Configuration.all() : Configuration.randomCount(2);
        var base = selected(command(prepared(), AnswerOrder.AUTHORED, "selection-log-failure"), config);
        var command = timed ? timed(base, Duration.ofMinutes(30), null) : base;
        String marker = "selection-private-driver-marker";
        var reached = new AtomicBoolean();
        var logger = (Logger) LoggerFactory.getLogger(TransactionTemplate.class);
        Level previous = logger.getLevel(); Thread requestThread = Thread.currentThread();
        var captured = new ListAppender<ILoggingEvent>() {
            @Override protected void append(ILoggingEvent event) {
                if (Thread.currentThread() == requestThread) {
                    event.prepareForDeferredProcessing(); super.append(event);
                }
            }
        };
        captured.setContext(logger.getLoggerContext()); captured.start();
        logger.addAppender(captured); logger.setLevel(Level.DEBUG);
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith(timed ? "INSERT INTO attempt_timing" : "INSERT INTO attempt_form_selection") && reached.compareAndSet(false, true)) {
                // Same transaction: prove that the actual INSERT reached its write before failing.
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM " + (timed ? "attempt_timing" : "attempt_form_selection"), Integer.class)).isEqualTo(1);
                var failure = new SQLException(marker, code == 1213 ? "40001" : code == 1205 ? "HY000" : "08006", code);
                failure.initCause(new IllegalArgumentException(marker + "-cause"));
                failure.addSuppressed(new IllegalStateException(marker + "-suppressed"));
                failure.setNextException(new SQLException(marker + "-next"));
                throw failure;
            }
        };
        try {
            var expected = code == 1213 ? RETRYABLE : code == 1205 ? IN_PROGRESS : PERSISTENCE_UNAVAILABLE;
            denied(() -> randomStarts().start(command), expected);
            assertThat(reached).isTrue(); observer().reset();
            assertNoTargetRows(); // Fresh transactions, after the real receipt transaction rolled back.
            var retry = randomStarts().start(command);
            assertCoherent(retry, mode == SelectionMode.ALL ? 5 : 2);
            assertThat(restarted().start(command).attemptId()).isEqualTo(retry.attemptId());
            var throwableEvents = captured.list.stream().filter(event -> event.getThrowableProxy() != null).toList();
            assertThat(throwableEvents).isNotEmpty();
            for (var event : captured.list) {
                assertThat(event.getFormattedMessage()).doesNotContain(marker);
                var throwable = event.getThrowableProxy();
                if (throwable != null) {
                    assertThat(ThrowableProxyUtil.asString(throwable)).doesNotContain(marker);
                    assertThat(throwable.getCause()).isNull();
                    assertThat(throwable.getSuppressed()).isNullOrEmpty();
                }
            }
            assertThat(throwableEvents).anySatisfy(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
                assertThat(event.getThrowableProxy().getMessage()).contains(timed ? "COMMAND_DENIED" : code == 0
                        ? "PERSISTENCE_UNAVAILABLE" : code == 1213 ? "DEADLOCK" : "LOCK_TIMEOUT");
            });
        } finally {
            observer().reset(); logger.detachAppender(captured); logger.setLevel(previous); captured.stop();
        }
    }

    @Test void strategyFailureInsufficiencyEmptySelectionAndUnavailableSeedLeaveNoAuthoritativeWrites() {
        var original = command(prepared(), AnswerOrder.AUTHORED, "rejected-selection");
        denied(() -> randomStarts().start(selected(original, Configuration.randomCount(6))), SELECTION_REJECTED);
        assertNoTargetRows();
        for (var config : List.of(Configuration.randomCount(0), Configuration.randomPercentage(0), Configuration.manualSet(List.of()),
                Configuration.manualSet(List.of(UUID.randomUUID())))) {
            denied(() -> randomStarts().start(selected(original, config)), SELECTION_REJECTED); assertNoTargetRows();
        }
        var valid = selected(original, Configuration.randomCount(2));
        denied(() -> starts.start(valid), SELECTION_UNAVAILABLE); assertNoTargetRows(); // optional key is absent in this fixture
        denied(() -> withSelector(input -> { throw new QuestionSelectionException(QuestionSelectionException.Reason.CONSTRAINT_VIOLATION); })
                .start(valid), SELECTION_REJECTED);
        assertNoTargetRows();
        denied(() -> withSelector(input -> { throw new QuestionSelectionException(QuestionSelectionException.Reason.UNSUPPORTED_STRATEGY_VERSION); })
                .start(valid), UNSUPPORTED_VERSION);
        assertNoTargetRows();
        assertCoherent(randomStarts().start(valid), 2);
    }

    @Test void genericExtensionAcceptsAValidContractDoubleWhileRealStartAndMaterializerCommitAndReplay() {
        UUID revision = prepared();
        var bank = revisions.findById(ownerId, revision).orElseThrow().items();
        var config = Configuration.manualSet(List.of(bank.get(1).id(), bank.get(3).id()));
        var command = selected(command(revision, AnswerOrder.AUTHORED, "extension"), config);
        AtomicInteger calls = new AtomicInteger();
        QuestionSelectionService adapter = input -> {
            calls.incrementAndGet();
            return new QuestionSelection.Result(1, new Evidence(1, 1, revision, 1, config), List.of(bank.get(1).id(), bank.get(3).id()));
        };
        var result = withSelector(adapter).start(command); assertCoherent(result, 2);
        assertThat(withSelector(adapter).start(command).attemptId()).isEqualTo(result.attemptId());
        assertThat(calls).hasValue(1); // Extension composition proof, not random algorithm conformance.
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void selectedDuplicateRacesHaveASuccessfulWinnerAndNoSecondForm(boolean conflicting) throws Exception {
        var original = selected(command(prepared(), AnswerOrder.AUTHORED, "selected-race"), Configuration.randomCount(2));
        var other = selected(original, Configuration.randomCount(conflicting ? 3 : 2));
        var barrier = new CyclicBarrier(2);
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_command_receipt")) {
                try { barrier.await(10, TimeUnit.SECONDS); }
                catch (Exception failure) { throw new SQLException("Selected race barrier failed", failure); }
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> selectedRace(original)); var b = pool.submit(() -> selectedRace(other));
            var outcomes = List.of(a.get(25, TimeUnit.SECONDS), b.get(25, TimeUnit.SECONDS)); observer().reset();
            var winners = outcomes.stream().filter(AttemptStartService.Result.class::isInstance).map(AttemptStartService.Result.class::cast).toList();
            assertThat(winners).hasSize(conflicting ? 1 : 2);
            assertThat(winners.stream().filter(r -> !r.replayed()).count()).isEqualTo(1);
            if (conflicting) assertThat(outcomes).contains(CONFLICT);
            else assertThat(winners.get(0).attemptId()).isEqualTo(winners.get(1).attemptId());
            assertThat(count("attempt_form_selection")).isEqualTo(1);
            assertThat(count("attempt_form")).isEqualTo(1);
            assertThat(count("attempt_participant_subject")).isEqualTo(1);
            assertThat(count("attempt_command_receipt")).isEqualTo(1);
        } finally { observer().reset(); pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void selectedUnknownCommitReconcilesAfterRestartWithoutDuplicatingTheStoredSelection(boolean committed) {
        var command = selected(command(prepared(), AnswerOrder.AUTHORED, "selected-unknown"), Configuration.randomCount(2));
        var reached = new AtomicBoolean(); var written = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> { if (statement.contains("UPDATE attempt_command_receipt SET")) written.set(true); };
        if (committed) observer().afterCommit = connection -> { if (written.get()) { reached.set(true); throw new SQLException("Synthetic selected lost response", "08006"); } };
        else observer().beforeCommit = connection -> { if (written.get()) { connection.rollback(); reached.set(true); throw new SQLException("Synthetic selected rejected commit", "08006"); } };
        denied(() -> randomStarts().start(command), UNKNOWN_OUTCOME);
        observer().reset(); assertThat(reached).isTrue(); assertThat(written).isTrue();
        var before = targetSnapshot(); if (!committed) assertNoTargetRows();
        var replay = randomStarts().start(command); assertThat(replay.replayed()).isEqualTo(committed); assertCoherent(replay, 2);
        if (committed) assertThat(targetSnapshot()).isEqualTo(before);
    }

    @Test void preExtensionFormWithoutMetadataRemainsReadableWithoutInferringSelectionHistory() {
        UUID revisionId = prepared();
        var revision = revisions.findById(ownerId, revisionId).orElseThrow();
        var selection = selector.select(QuestionSelection.Input.fromRevision(content(revisionId), revision, Configuration.all(), List.of()));
        var order = AuthoredQuestionOrder.order(
                new AuthoredQuestionOrder.Input(1, revisionId, 1,
                        new QuestionOrderingPolicy(QuestionOrder.AUTHORED, 1), revision.items().stream().map(i ->
                        new AuthoredQuestionOrder.Item(i.id(), i.authoredPosition())).toList(), selection.itemIds()));
        var form = new FixedForm(UUID.randomUUID(), 1, revisionId,
                IntStream.range(0, order.itemIds().size()).mapToObj(i -> new FixedForm.Item(
                        UUID.randomUUID(), order.itemIds().get(i), i)).toList());
        var command = new FixedFormMaterializer.Command(form, selection, order, new AnswerOrderingPolicy(AnswerOrder.AUTHORED, 1));
        var before = materializer.materialize(ownerId, command);
        var absent = tx.execute(status -> formRepository.findSelection(ownerId, form.id()));
        assertThat(absent).isEmpty();
        assertThat(materializer.materialize(ownerId, command)).isEqualTo(before);
        assertThat(count("attempt_form_selection")).isZero();
        assertThat(count("attempt_participant_subject")).isZero();
    }

    @Test void persistedMetadataCannotBeOverwrittenOrReadByAnotherOwnerAndUnknownVersionsFailClosed() {
        var result = randomStarts().start(selected(command(prepared(), AnswerOrder.AUTHORED, "metadata"), Configuration.randomCount(2)));
        var original = sql.queryForObject("SELECT evidence_json FROM attempt_form_selection", String.class);
        var form = tx.execute(status -> formRepository.findByIds(ownerId, List.of(result.formId())).get(0));
        var alternate = Configuration.manualSet(form.items().stream().map(i -> i.sourceItemId()).toList());
        var changed = new QuestionSelection.Result(1, new Evidence(1, 1, form.quizRevisionId(), 1, alternate),
                form.items().stream().map(i -> i.sourceItemId()).toList());
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> formRepository.createSelectionOrReplay(ownerId, form, changed)))
                .isInstanceOfSatisfying(FixedFormException.class, e -> assertThat(e.reason()).isEqualTo(FixedFormException.Reason.FORM_CONFLICT));
        assertThat(sql.queryForObject("SELECT evidence_json FROM attempt_form_selection", String.class)).isEqualTo(original);
        assertThatThrownBy(() -> tx.execute(status -> formRepository.findSelection(UUID.randomUUID(), result.formId())))
                .isInstanceOfSatisfying(FixedFormException.class, e -> assertThat(e.reason()).isEqualTo(FixedFormException.Reason.FORM_UNAVAILABLE));
        tx.executeWithoutResult(status -> sql.update("UPDATE attempt_form_selection SET evidence_json=?", original.replace("\"version\":1", "\"version\":2")));
        assertThatThrownBy(() -> tx.execute(status -> formRepository.findSelection(ownerId, result.formId())))
                .isInstanceOfSatisfying(FixedFormException.class, e -> assertThat(e.reason()).isEqualTo(FixedFormException.Reason.INVALID_STORED_FORM));
    }

    @Test void selectedConfigurationDoesNotGrantAuthorityAndConflictingRetriesCannotChangeIt() {
        var command = selected(command(prepared(), AnswerOrder.AUTHORED, "selected-access"), Configuration.randomCount(2));
        var result = randomStarts().start(command); var before = targetSnapshot();
        denied(() -> randomStarts().start(selected(command, Configuration.randomCount(3))), CONFLICT);
        SecurityContextHolder.clearContext(); denied(() -> randomStarts().start(command), UNAUTHENTICATED);
        String outsider = "selected-outsider"; user(outsider, true); authenticate(outsider);
        denied(() -> randomStarts().start(command), ACCESS_DENIED);
        assertThat(targetSnapshot()).isEqualTo(before); assertThat(result.replayed()).isFalse();
    }

    @Test void selectedRelationshipReadsRemainBoundedAcrossMultipleParentQuizzesAndLargerBanks(TestReporter reporter) {
        var counts = new ArrayList<Integer>();
        for (int size : List.of(5, 10, 20)) {
            quizId = newQuiz();
            UUID revision = publish(0, mixedDrafts(size)); binding.bind(quizId, revision);
            var command = selected(command(revision, AnswerOrder.AUTHORED, "selected-size-" + size), Configuration.randomCount(size / 2));
            observer().selects.clear(); var result = randomStarts().start(command); counts.add(observer().selects.size());
            assertThat(tx.execute(status -> formRepository.findSelection(ownerId, result.formId()).orElseThrow()).random().candidateCount()).isEqualTo(size);
        }
        assertThat(counts.get(0)).isPositive(); assertThat(counts).allMatch(n -> n.equals(counts.get(0)));
        reporter.publishEntry("selectedStartSelectCountsFor5_10_20Items", counts.toString());
    }

    @ParameterizedTest @CsvSource({"2,false", "2,true"})
    void finiteLastAllowanceRaceCommitsOnceAndSameKeyReplays(int isolation, boolean identical) throws Exception {
        var base = limited(command(prepared(), AnswerOrder.AUTHORED, "last-A"), 1L, Duration.ZERO);
        var other = identical ? base : limited(command(base.content().quizRevisionId(), AnswerOrder.AUTHORED, "last-B"), 1L, Duration.ZERO);
        var barrier = new CyclicBarrier(2);
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_command_receipt")) try { barrier.await(10, TimeUnit.SECONDS); }
            catch (Exception e) { throw new SQLException("Allowance barrier failed", e); }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> raced(base, isolation)); var b = pool.submit(() -> raced(other, isolation));
            var outcomes = List.of(a.get(25, TimeUnit.SECONDS), b.get(25, TimeUnit.SECONDS));
            assertThat(outcomes.stream().filter(AttemptStartService.Result.class::isInstance)).hasSize(identical ? 2 : 1);
            if (!identical) assertThat(outcomes).contains(ACTIVE_ATTEMPT);
            else assertThat(((AttemptStartService.Result) outcomes.get(0)).attemptId())
                    .isEqualTo(((AttemptStartService.Result) outcomes.get(1)).attemptId());
            observer().reset();
            var winner = outcomes.get(0) instanceof AttemptStartService.Result ? base : other;
            var loser = limited(command(base.content().quizRevisionId(), AnswerOrder.AUTHORED, "after-last"), 1L, Duration.ZERO);
            var result = restarted().start(winner); assertThat(result.replayed()).isTrue();
            assertThat(count("attempt_start_binding")).isEqualTo(1);
            finish(result.attemptId());
            denied(() -> restarted().start(loser), LIMIT_EXHAUSTED);
            assertThat(restarted().start(winner).attemptId()).isEqualTo(result.attemptId());
            assertThat(count("attempt_start_binding")).isEqualTo(1);
        } finally { observer().reset(); pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }

    @Test void limitsAreImmutablePerContextAndReceiptCleanupDoesNotRestoreAllowance() {
        var command = limited(command(prepared(), AnswerOrder.AUTHORED, "finite"), 1L, Duration.ZERO);
        var result = starts.start(command); finish(result.attemptId());
        var changed = limited(command(command.content().quizRevisionId(), AnswerOrder.AUTHORED, "raised-limit"), 2L, Duration.ZERO);
        denied(() -> starts.start(changed), ALLOWANCE_CONFLICT);
        denied(() -> starts.start(limited(command, 2L, Duration.ZERO)), CONFLICT);
        tx.executeWithoutResult(s -> sql.update("DELETE FROM attempt_command_receipt WHERE attempt_id=UUID_TO_BIN(?)", result.attemptId().toString()));
        denied(() -> restarted().start(command), LIMIT_EXHAUSTED);
        assertThat(count("attempt_start_binding")).isEqualTo(1);
        assertThat(count("attempt_lifecycle_state")).isEqualTo(1);
    }

    @Test void cooldownUsesActualTerminalTimeAndExactBoundaryAfterReload() {
        var command = limited(command(prepared(), AnswerOrder.AUTHORED, "cooldown-A"), 3L, Duration.ofSeconds(60));
        var result = starts.start(command); finish(result.attemptId());
        var next = limited(command(command.content().quizRevisionId(), AnswerOrder.AUTHORED, "cooldown-B"), 3L, Duration.ofSeconds(60));
        var at59 = serviceWithClock(Clock.offset(clock, Duration.ofSeconds(59)));
        assertThatThrownBy(() -> at59.start(next)).isInstanceOfSatisfying(AttemptStartException.class, e -> {
            assertThat(e.reason()).isEqualTo(COOLDOWN);
            assertThat(e.nextEligibleAt()).isEqualTo(clock.instant().plusSeconds(60));
        });
        assertThat(count("attempt_start_binding")).isEqualTo(1);
        assertThat(serviceWithClock(Clock.offset(clock, Duration.ofSeconds(60))).start(next).replayed()).isFalse();
        assertThat(count("attempt_start_binding")).isEqualTo(2);
    }

    @Test void unlimitedCreatesNoCounterAndAllowsNextStartOnlyAfterTerminalState() {
        var command = command(prepared(), AnswerOrder.AUTHORED, "unlimited-A");
        var first = starts.start(command);
        var next = command(command.content().quizRevisionId(), AnswerOrder.AUTHORED, "unlimited-B");
        denied(() -> starts.start(next), ACTIVE_ATTEMPT);
        assertThat(sql.queryForObject("SELECT maximum_attempts IS NULL FROM attempt_allowance_scope", Boolean.class)).isTrue();
        finish(first.attemptId()); assertThat(starts.start(next).attemptId()).isNotEqualTo(first.attemptId());
        assertThat(count("attempt_start_binding")).isEqualTo(2);
        assertThat(count("attempt_allowance_scope")).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(strings = {"INSERT INTO attempt_allowance_scope", "INSERT INTO attempt_start_binding", "UPDATE attempt_allowance_scope SET", "UPDATE attempt_command_receipt SET"})
    void finiteReachedWriteFailureConsumesNothingAndRetrySucceeds(String checkpoint) {
        var command = limited(command(prepared(), AnswerOrder.AUTHORED, "finite-failure"), 1L, Duration.ZERO);
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains(checkpoint) && reached.compareAndSet(false, true)) throw new SQLException("Reached finite write failure", "08006");
        };
        denied(() -> starts.start(command), PERSISTENCE_UNAVAILABLE);
        assertThat(reached).isTrue(); observer().reset(); assertNoTargetRows();
        var winner = restarted().start(command); assertCoherent(winner, 5);
        assertThat(restarted().start(command).attemptId()).isEqualTo(winner.attemptId());
        assertThat(count("attempt_start_binding")).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(strings = {"CLOSED", "UNKNOWN", "VERSION", "MISSING"})
    void versionedEntryFactsDenyWithoutWritesAndPermittedControlUsesRealStart(String state) {
        var command = limited(command(prepared(), AnswerOrder.AUTHORED, "entry"), 1L, Duration.ZERO);
        AttemptEntryReader reader = scope -> state.equals("MISSING") ? null : new AttemptEntryReader.Entry(
                state.equals("VERSION") ? 2 : 1,
                state.equals("CLOSED") ? uk.gegc.quizmaker.features.attempt.domain.model.retake.RetakeEligibility.Entry.CLOSED
                        : uk.gegc.quizmaker.features.attempt.domain.model.retake.RetakeEligibility.Entry.UNKNOWN);
        denied(() -> withGate(new AttemptAllowanceServiceImpl(new JdbcAttemptAllowanceRepository(new NamedParameterJdbcTemplate(source)),
                        new RetakeEligibilityServiceImpl(clock, metrics), reader), clock).start(command),
                state.equals("CLOSED") ? ENTRY_CLOSED : ELIGIBILITY_UNAVAILABLE);
        assertNoTargetRows();
        assertCoherent(starts.start(command), 5); assertThat(count("attempt_start_binding")).isEqualTo(1);
    }

    @Test void missingDurableContextIsNotGuessedFromCurrentPublication() {
        var command = command(prepared(), AnswerOrder.AUTHORED, "unclassified"); var first = starts.start(command);
        finish(first.attemptId());
        tx.executeWithoutResult(s -> sql.update("DELETE FROM attempt_start_binding"));
        denied(() -> starts.start(command(command.content().quizRevisionId(), AnswerOrder.AUTHORED, "new")), ELIGIBILITY_UNAVAILABLE);
        assertThat(count("attempt_lifecycle_state")).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void migrationCopiesExactPreExtensionStartContextAndLeavesUnknownRootsUnclassified(boolean retainedReceipt) {
        var command = command(prepared(), AnswerOrder.AUTHORED, "pre-extension"); var first = starts.start(command);
        if (!retainedReceipt) tx.executeWithoutResult(s -> sql.update("DELETE FROM attempt_command_receipt"));
        // Real canonical writes form the pre-extension fixture; only V103's new tables are removed.
        sql.execute("DROP TABLE attempt_start_binding"); sql.execute("DROP TABLE attempt_allowance_scope"); sql.execute("DROP TABLE attempt_unclassified_publication");
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new org.springframework.core.io.ClassPathResource("db/migration/V103__serialize_canonical_attempt_allowances.sql")).execute(source);
        try {
            assertThat(count("attempt_start_binding")).isEqualTo(retainedReceipt ? 1 : 0);
            assertThat(count("attempt_unclassified_publication")).isEqualTo(retainedReceipt ? 0 : 1);
            if (retainedReceipt) {
                assertThat(sql.queryForObject("SELECT publication_version FROM attempt_start_binding", Long.class)).isEqualTo(1);
                denied(() -> starts.start(command(command.content().quizRevisionId(), AnswerOrder.AUTHORED, "after-upgrade")), ACTIVE_ATTEMPT);
                assertThat(starts.start(command).attemptId()).isEqualTo(first.attemptId());
            } else {
                denied(() -> starts.start(command(command.content().quizRevisionId(), AnswerOrder.AUTHORED, "after-upgrade")), ELIGIBILITY_UNAVAILABLE);
                assertThat(count("attempt_lifecycle_state")).isEqualTo(1);
            }
        } finally {
            new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new org.springframework.core.io.ClassPathResource(
                    "db/migration/V195__mark_public_practice_starts.sql")).execute(source);
        }
        assertThat(sql.queryForList("SELECT public_practice FROM attempt_start_binding", Boolean.class))
                .containsExactlyElementsOf(retainedReceipt ? List.of(false) : List.of());
    }

    @ParameterizedTest @ValueSource(ints = {2})
    void realScopeLockTimeoutDoesNotRetryOrConsumeAndExplicitRetrySucceeds(int isolation) throws Exception {
        var firstCommand = limited(command(prepared(), AnswerOrder.AUTHORED, "scope-first"), 2L, Duration.ZERO);
        var first = starts.start(firstCommand); finish(first.attemptId());
        var next = limited(command(firstCommand.content().quizRevisionId(), AnswerOrder.AUTHORED, "scope-next"), 2L, Duration.ZERO);
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var holder = pool.submit(() -> tx.execute(status -> {
                sql.queryForList("SELECT * FROM attempt_allowance_scope FOR UPDATE"); locked.countDown();
                try { assertThat(release.await(15, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
                return null;
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            var contender = pool.submit(() -> {
                authenticate(username);
                var outer = new TransactionTemplate(manager); outer.setIsolationLevel(isolation);
                try { return outer.execute(status -> { sql.execute("SET SESSION innodb_lock_wait_timeout=1"); return (Object) starts.start(next); }); }
                catch (AttemptStartException failure) { return (Object) failure.reason(); }
                finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(contender.get(10, TimeUnit.SECONDS)).isEqualTo(IN_PROGRESS);
            assertThat(observer().sqlErrorCodes).contains(1205);
            release.countDown(); holder.get(10, TimeUnit.SECONDS);
            assertThat(count("attempt_start_binding")).isEqualTo(1);
            observer().reset(); assertThat(restarted().start(next).attemptId()).isNotEqualTo(first.attemptId());
            assertThat(count("attempt_start_binding")).isEqualTo(2);
        } finally { release.countDown(); observer().reset(); pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }

    @ParameterizedTest @CsvSource({"1213,RETRYABLE", "1205,IN_PROGRESS", "0,PERSISTENCE_UNAVAILABLE"})
    void allowanceStorageFailuresKeepBoundedReasonsAndNoPartialState(int code, String reason) {
        var command = limited(command(prepared(), AnswerOrder.AUTHORED, "scope-storage"), 1L, Duration.ZERO);
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_allowance_scope") && reached.compareAndSet(false, true))
                throw new SQLException("Synthetic private SQL payload must not escape", code == 1213 ? "40001" : "HY000", code);
        };
        denied(() -> starts.start(command), AttemptStartException.Reason.valueOf(reason));
        assertThat(reached).isTrue(); observer().reset(); assertNoTargetRows();
        assertCoherent(restarted().start(command), 5);
    }

    @ParameterizedTest @CsvSource({"2,false", "2,true"})
    void distinctPublicationScopesCanReachTheirGuardsTogetherAndBothCommit(int isolation, boolean history) throws Exception {
        UUID firstRevision = prepared();
        if (history) finish(starts.start(command(firstRevision, AnswerOrder.AUTHORED, "scope-A-history")).attemptId());
        var first = command(firstRevision, AnswerOrder.AUTHORED, "scope-A");
        quizId = newQuiz(); UUID secondRevision = prepared();
        if (history) finish(starts.start(command(secondRevision, AnswerOrder.AUTHORED, "scope-B-history")).attemptId());
        var second = command(secondRevision, AnswerOrder.AUTHORED, "scope-B");
        var barrier = new CyclicBarrier(2); var reached = new AtomicInteger();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_allowance_scope")) {
                reached.incrementAndGet();
                try { barrier.await(10, TimeUnit.SECONDS); }
                catch (Exception e) { throw new SQLException("Independent scope barrier failed", e); }
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> raced(first, isolation)); var b = pool.submit(() -> raced(second, isolation));
            assertThat(List.of(a.get(25, TimeUnit.SECONDS), b.get(25, TimeUnit.SECONDS)))
                    .allSatisfy(result -> assertThat(result).isInstanceOf(AttemptStartService.Result.class));
            assertThat(reached).hasValue(2);
            assertThat(count("attempt_start_binding")).isEqualTo(history ? 4 : 2);
            assertThat(count("attempt_allowance_scope")).isEqualTo(2);
        } finally { observer().reset(); pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }

    @ParameterizedTest @CsvSource({"2,1", "2,2"})
    void allowanceReadsCurrentDirectoryAndTerminalFactsAfterConcurrentCommit(int isolation, long maximum) throws Exception {
        var first = limited(command(prepared(), AnswerOrder.AUTHORED, "snapshot-A"), maximum, Duration.ZERO);
        var next = limited(command(first.content().quizRevisionId(), AnswerOrder.AUTHORED, "snapshot-B"), maximum, Duration.ZERO);
        var outer = new TransactionTemplate(manager); outer.setIsolationLevel(isolation);
        var pool = Executors.newSingleThreadExecutor();
        java.util.function.Supplier<AttemptStartService.Result> action = () -> outer.execute(status -> {
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_start_binding", Integer.class)).isZero();
            try {
                pool.submit(() -> {
                    authenticate(username);
                    try { var committed = starts.start(first); finish(committed.attemptId()); }
                    finally { SecurityContextHolder.clearContext(); }
                }).get(15, TimeUnit.SECONDS);
            } catch (Exception e) { throw new AssertionError(e); }
            return starts.start(next);
        });
        try {
            if (maximum == 1) denied(action::get, LIMIT_EXHAUSTED);
            else assertThat(action.get().replayed()).isFalse();
            assertThat(count("attempt_start_binding")).isEqualTo(maximum);
        } finally { pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }

    @Test void historicalAllowanceReadsUseBoundedSqlAcrossSeveralParentPublications(TestReporter reporter) {
        var reads = new ArrayList<Integer>();
        for (int historySize : List.of(1, 3, 5)) {
            quizId = newQuiz(); UUID revision = prepared();
            for (int n = 0; n < historySize; n++) finish(starts.start(command(revision, AnswerOrder.AUTHORED, "history-" + historySize + "-" + n)).attemptId());
            observer().selects.clear();
            starts.start(command(revision, AnswerOrder.AUTHORED, "history-next-" + historySize));
            reads.add(observer().selects.size());
        }
        assertThat(reads.get(0)).isPositive(); assertThat(reads).allMatch(n -> n.equals(reads.get(0)));
        reporter.publishEntry("startSelectCountsFor1_3_5HistoricalStarts", reads.toString());
    }

    @ParameterizedTest @org.junit.jupiter.params.provider.MethodSource("allowanceLogFailureBoundaries")
    void allowanceSqlDiagnosticsCannotEscapeFirstTransactionalProxy(String checkpoint, int code) {
        var firstCommand = limited(command(prepared(), AnswerOrder.AUTHORED, "log-first"), 3L, Duration.ZERO);
        var first = starts.start(firstCommand); finish(first.attemptId());
        var next = limited(command(firstCommand.content().quizRevisionId(), AnswerOrder.AUTHORED, "log-next"), 3L, Duration.ZERO);
        var before = targetSnapshot();
        String marker = "allowance-private-driver-marker";
        var reached = new AtomicBoolean();
        var logger = (Logger) LoggerFactory.getLogger(org.springframework.transaction.interceptor.TransactionInterceptor.class);
        Level previous = logger.getLevel(); Thread requestThread = Thread.currentThread();
        var captured = new ListAppender<ILoggingEvent>() {
            @Override protected void append(ILoggingEvent event) {
                if (Thread.currentThread() == requestThread) { event.prepareForDeferredProcessing(); super.append(event); }
            }
        };
        captured.setContext(logger.getLoggerContext()); captured.start(); logger.addAppender(captured); logger.setLevel(Level.TRACE);
        observer().afterSql = (statement, connection) -> {
            if (statement.contains(checkpoint) && reached.compareAndSet(false, true)) {
                var failure = new SQLException(marker, code == 1213 ? "40001" : code == 1205 ? "HY000" : "08006", code);
                failure.initCause(new IllegalArgumentException(marker + "-cause"));
                failure.addSuppressed(new IllegalStateException(marker + "-suppressed"));
                failure.setNextException(new SQLException(marker + "-next"));
                throw failure;
            }
        };
        try {
            denied(() -> starts.start(next), code == 1213 ? RETRYABLE : code == 1205 ? IN_PROGRESS : PERSISTENCE_UNAVAILABLE);
            assertThat(reached).isTrue(); observer().reset();
            assertThat(targetSnapshot()).isEqualTo(before);
            assertThat(captured.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("AttemptAllowanceServiceImpl.", "after exception:"));
            for (var event : captured.list) {
                assertThat(event.getFormattedMessage()).doesNotContain(marker);
                if (event.getThrowableProxy() != null) assertThat(ThrowableProxyUtil.asString(event.getThrowableProxy())).doesNotContain(marker);
            }
            assertThat(captured.list).noneSatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("JdbcAttemptAllowanceRepository."));
            var retry = restarted().start(next); assertThat(retry.attemptId()).isNotEqualTo(first.attemptId());
            assertThat(restarted().start(next).attemptId()).isEqualTo(retry.attemptId());
            assertThat(count("attempt_start_binding")).isEqualTo(2);
        } finally { observer().reset(); logger.detachAppender(captured); logger.setLevel(previous); captured.stop(); }
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> allowanceLogFailureBoundaries() {
        return java.util.stream.Stream.of("INSERT INTO attempt_allowance_scope", "FROM attempt_start_binding b FORCE INDEX",
                "INSERT INTO attempt_start_binding", "UPDATE attempt_allowance_scope SET", "SELECT COUNT(*) FROM attempt_start_binding")
                .flatMap(checkpoint -> java.util.stream.Stream.of(0, 1213, 1205)
                        .map(code -> org.junit.jupiter.params.provider.Arguments.of(checkpoint, code)));
    }

    @ParameterizedTest @CsvSource({"2,1,EMPTY", "2,2,FIRST", "2,2,LAST", "2,-1,EMPTY", "2,-1,FIRST", "2,-1,LAST"})
    void incompleteDirectoryCannotHideAuthoritativeBindings(int isolation, long maximum, String loss) {
        Long limit = maximum < 0 ? null : maximum;
        UUID revision = prepared();
        var first = starts.start(limited(command(revision, AnswerOrder.AUTHORED, "drift-first"), limit, Duration.ZERO));
        UUID active = first.attemptId(); int expected = 1;
        if (!loss.equals("EMPTY")) {
            finish(first.attemptId());
            active = starts.start(limited(command(revision, AnswerOrder.AUTHORED, "drift-second"), limit, Duration.ZERO)).attemptId();
            expected = 2;
        }
        String original = sql.queryForObject("SELECT CAST(start_ids AS CHAR) FROM attempt_allowance_scope", String.class);
        tx.executeWithoutResult(status -> sql.update(loss.equals("EMPTY") ? "UPDATE attempt_allowance_scope SET start_ids=JSON_ARRAY()"
                : loss.equals("FIRST") ? "UPDATE attempt_allowance_scope SET start_ids=JSON_REMOVE(start_ids,'$[0]')"
                : "UPDATE attempt_allowance_scope SET start_ids=JSON_REMOVE(start_ids,'$[last]')"));
        var before = targetSnapshot();
        var next = limited(command(revision, AnswerOrder.AUTHORED, "drift-next"), limit, Duration.ZERO);
        var outer = new TransactionTemplate(manager); outer.setIsolationLevel(isolation);
        denied(() -> outer.execute(status -> starts.start(next)), ELIGIBILITY_UNAVAILABLE);
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(count("attempt_start_binding")).isEqualTo(expected);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_lifecycle_state WHERE execution_state='IN_PROGRESS'", Integer.class)).isEqualTo(1);
        // A read denial must not silently repair or erase either source of evidence.
        tx.executeWithoutResult(status -> sql.update("UPDATE attempt_allowance_scope SET start_ids=CAST(? AS JSON)", original));
        denied(() -> starts.start(next), ACTIVE_ATTEMPT);
        finish(active);
        if (limit != null) denied(() -> starts.start(next), LIMIT_EXHAUSTED);
        else assertThat(restarted().start(next).attemptId()).isNotEqualTo(active);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void incompleteDirectoryCannotHideAConcurrentCommittedStartInRc(boolean finite) throws Exception {
        Long limit = finite ? 2L : null;
        UUID revision = prepared();
        var first = starts.start(limited(command(revision, AnswerOrder.AUTHORED, "old-drift-first"), limit, Duration.ZERO));
        finish(first.attemptId());
        var next = limited(command(revision, AnswerOrder.AUTHORED, "old-drift-next"), limit, Duration.ZERO);
        var expected = new AtomicReference<Map<String, List<String>>>();
        var original = new AtomicReference<String>(); var active = new AtomicReference<UUID>();
        var pool = Executors.newSingleThreadExecutor();
        var outer = new TransactionTemplate(manager); outer.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        try {
            denied(() -> outer.execute(status -> {
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_start_binding", Integer.class)).isEqualTo(1);
                try {
                    pool.submit(() -> {
                        authenticate(username);
                        try {
                            active.set(starts.start(limited(command(revision, AnswerOrder.AUTHORED, "old-drift-second"), limit, Duration.ZERO)).attemptId());
                            original.set(sql.queryForObject("SELECT CAST(start_ids AS CHAR) FROM attempt_allowance_scope", String.class));
                            tx.executeWithoutResult(s -> sql.update("UPDATE attempt_allowance_scope SET start_ids=JSON_REMOVE(start_ids,'$[last]')"));
                            expected.set(targetSnapshot());
                        } finally { SecurityContextHolder.clearContext(); }
                    }).get(15, TimeUnit.SECONDS);
                } catch (Exception e) { throw new AssertionError(e); }
                return starts.start(next);
            }), ELIGIBILITY_UNAVAILABLE);
            assertThat(targetSnapshot()).isEqualTo(expected.get());
            assertThat(count("attempt_start_binding")).isEqualTo(2);
            tx.executeWithoutResult(status -> sql.update("UPDATE attempt_allowance_scope SET start_ids=CAST(? AS JSON)", original.get()));
            denied(() -> starts.start(next), ACTIVE_ATTEMPT);
            finish(active.get());
            if (finite) denied(() -> starts.start(next), LIMIT_EXHAUSTED);
            else assertThat(restarted().start(next).replayed()).isFalse();
        } finally { pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }

    @Test void timingFreezesTheEarlierDeadlineAndSurvivesRestartAndAuthorEdits() {
        UUID revision = prepared();
        var request = timed(command(revision, AnswerOrder.AUTHORED, "timed-replay"), Duration.ofMinutes(30), clock.instant().plusSeconds(900));
        var result = starts.start(request);
        var saved = timingRow(result.attemptId());
        assertThat(saved.effectiveDeadline()).isEqualTo(clock.instant().plusSeconds(900));
        assertThat(saved.durationDeadline()).isEqualTo(clock.instant().plusSeconds(1800));
        assertThat(saved.startedAt()).isEqualTo(clock.instant());
        tx.executeWithoutResult(status -> sql.update("UPDATE quizzes SET timer_duration_min=99 WHERE quiz_id=?", bytes(quizId)));
        var replay = serviceWithClock(Clock.fixed(clock.instant().plusSeconds(3600), ZoneOffset.UTC)).start(request);
        assertThat(replay.replayed()).isTrue(); assertThat(replay.attemptId()).isEqualTo(result.attemptId());
        assertThat(timingRow(result.attemptId())).isEqualTo(saved);
        assertThat(count("attempt_timing")).isEqualTo(1);
        denied(() -> starts.start(timed(request,Duration.ofMinutes(31),request.timing().overallDeadline())), CONFLICT);
        assertThat(timingRow(result.attemptId())).isEqualTo(saved);
    }
    @Test void timingMicrosecondsSurviveExactDatabaseRoundTrip() {
        var duration=Duration.ofSeconds(1,123456000);
        var result=starts.start(timed(command(prepared(),AnswerOrder.AUTHORED,"microsecond-timer"),duration,null));
        var saved=timingRow(result.attemptId());
        assertThat(saved.policy().duration()).isEqualTo(duration);
        assertThat(saved.effectiveDeadline()).isEqualTo(clock.instant().plus(duration));
        assertThat(timingRow(result.attemptId())).isEqualTo(saved);
    }
    @Test void elapsedOverallDeadlineRollsBackEveryStartWriteAndAllowance() {
        UUID revision = prepared();
        var request = timed(command(revision,AnswerOrder.AUTHORED,"closed-timing"),Duration.ofMinutes(30),clock.instant());
        denied(() -> starts.start(request),ENTRY_CLOSED);
        assertNoTargetRows();
        var success = starts.start(timed(command(revision,AnswerOrder.AUTHORED,"open-timing"),Duration.ofMinutes(30),clock.instant().plusSeconds(1)));
        assertThat(timingRow(success.attemptId()).effectiveDeadline()).isEqualTo(clock.instant().plusSeconds(1));
        assertThat(count("attempt_start_binding")).isEqualTo(1);
    }
    @Test void reachedTimingInsertFailureLeavesNoPartialAttemptAndRetrySucceeds() {
        UUID revision=prepared(); var request=timed(command(revision,AnswerOrder.AUTHORED,"timing-rollback"),Duration.ofMinutes(30),null);
        var reached=new AtomicBoolean();
        observer().afterSql=(statement,connection) -> {
            if (statement.contains("INSERT INTO attempt_timing")) { reached.set(true); throw new java.sql.SQLException("Synthetic timing checkpoint failure","45000"); }
        };
        denied(() -> starts.start(request),PERSISTENCE_UNAVAILABLE);
        assertThat(reached).isTrue(); observer().reset(); assertNoTargetRows();
        var retried = restarted().start(request);
        assertThat(retried.replayed()).isFalse(); assertThat(timingRow(retried.attemptId()).effectiveDeadline()).isEqualTo(clock.instant().plusSeconds(1800));
    }
    @Test void responseLossAfterTimedStartCommitReconcilesWithoutRestartingClock() {
        UUID revision=prepared(); var request=timed(command(revision,AnswerOrder.AUTHORED,"timing-unknown"),Duration.ofMinutes(30),null);
        var reached=new AtomicBoolean(); var written=new AtomicBoolean();
        observer().afterSql=(statement,connection) -> { if(statement.contains("INSERT INTO attempt_timing")) written.set(true); };
        observer().afterCommit=connection -> { if (written.get()) { reached.set(true); throw new java.sql.SQLException("Synthetic lost commit acknowledgement","08006"); } };
        assertThatThrownBy(() -> starts.start(request)).isInstanceOf(AttemptStartException.class);
        assertThat(reached).isTrue(); observer().reset(); assertThat(count("attempt_timing")).isEqualTo(1);
        var result=serviceWithClock(Clock.fixed(clock.instant().plusSeconds(7200),ZoneOffset.UTC)).start(request);
        assertThat(result.replayed()).isTrue(); assertThat(timingRow(result.attemptId()).effectiveDeadline()).isEqualTo(clock.instant().plusSeconds(1800));
    }
    @Test void concurrentIdenticalTimedStartsCaptureOneClockAndOneAllowance() throws Exception {
        UUID revision=prepared(); var request=timed(command(revision,AnswerOrder.AUTHORED,"timing-race"),Duration.ofMinutes(30),null);
        var gate=new CountDownLatch(1); var pool=Executors.newFixedThreadPool(2);
        java.util.concurrent.Callable<AttemptStartService.Result> work=() -> {
            authenticate(username);
            try { assertThat(gate.await(10,TimeUnit.SECONDS)).isTrue(); return restarted().start(request); }
            finally { SecurityContextHolder.clearContext(); }
        };
        try {
            var one=pool.submit(work); var two=pool.submit(work); gate.countDown();
            var first=one.get(30,TimeUnit.SECONDS); var second=two.get(30,TimeUnit.SECONDS);
            assertThat(first.attemptId()).isEqualTo(second.attemptId());
            assertThat(List.of(first.replayed(),second.replayed())).containsExactlyInAnyOrder(false,true);
            assertThat(count("attempt_timing")).isEqualTo(1); assertThat(count("attempt_start_binding")).isEqualTo(1);
            assertThat(timingRow(first.attemptId()).effectiveDeadline()).isEqualTo(clock.instant().plusSeconds(1800));
        } finally { pool.shutdownNow(); assertThat(pool.awaitTermination(10,TimeUnit.SECONDS)).isTrue(); }
    }
    @Test void timingConstraintsRejectDuplicateForeignKeysAndGraceWithoutChangingTheCheckpoint() {
        UUID revision=prepared(); var result=starts.start(timed(command(revision,AnswerOrder.AUTHORED,"timing-constraints"),Duration.ofMinutes(30),null));
        var saved=timingRow(result.attemptId());
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> new JdbcAttemptTimingRepository(new NamedParameterJdbcTemplate(source)).insert(saved)))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> sql.update("UPDATE attempt_timing SET grace_seconds=1 WHERE attempt_id=?",bytes(result.attemptId()))))
                .isInstanceOf(org.springframework.dao.DataAccessException.class).hasRootCauseInstanceOf(java.sql.SQLException.class);
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> sql.update("UPDATE attempt_timing SET policy_snapshot_id=? WHERE attempt_id=?",bytes(UUID.randomUUID()),bytes(result.attemptId()))))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(timingRow(result.attemptId())).isEqualTo(saved);
        var plan=sql.queryForMap("EXPLAIN SELECT attempt_id FROM attempt_timing WHERE effective_deadline<=? ORDER BY effective_deadline,attempt_id LIMIT 10",java.sql.Timestamp.from(saved.effectiveDeadline()));
        assertThat(plan.get("key")).isEqualTo("ix_attempt_timing_due");
    }

    private static final Limits OFFLINE_LIMITS = new Limits(30, 64 * 1024);

    @Test void offlineDownloadServesExactBytesOnlyWhileCurrentAccessAndIntegrityHold() throws Exception {
        grant(ownerId, "ATTEMPT_READ");
        var request = offlineCommand(starts.start(command(prepared(), AnswerOrder.AUTHORED, "download")));
        var issued = offline.issue(request, OFFLINE_LIMITS);
        var packageId = issued.header().packageId();
        var mvc = offlineDownloadMvc(offline, OFFLINE_LIMITS, 20);
        var first = download(mvc, request.attemptId(), packageId, "bytes=5-");
        assertThat(first.getStatus()).isEqualTo(200);
        assertThat(first.getContentAsByteArray()).isEqualTo(issued.protectedBytes());
        assertThat(first.getHeader("QuizMaker-Offline-Expires-At")).isEqualTo(issued.header().expiresAt().toString());
        assertThat(first.getHeader("Content-Range")).isNull();
        var missing = download(mvc, request.attemptId(), UUID.randomUUID(), "bytes=5-");
        assertMissingPackage(missing);
        var expired = offlineAt(Clock.fixed(issued.header().expiresAt(), ZoneOffset.UTC));
        assertMissingPackage(download(offlineDownloadMvc(expired, OFFLINE_LIMITS, 20), request.attemptId(), packageId, "bytes=5-"));
        assertMissingPackage(download(offlineDownloadMvc(offline, new Limits(30, first.getContentAsByteArray().length - 1), 20),
                request.attemptId(), packageId, "bytes=5-"));

        String foreign = "download-peer-" + UUID.randomUUID().toString().substring(0, 10);
        grant(user(foreign, true), "ATTEMPT_READ");
        authenticate(foreign);
        assertMissingPackage(download(mvc, request.attemptId(), packageId, "bytes=5-"));
        authenticate(username);
        sql.update("""
                DELETE rp FROM role_permissions rp JOIN user_roles ur ON ur.role_id=rp.role_id
                JOIN permissions p ON p.permission_id=rp.permission_id
                WHERE ur.user_id=? AND p.permission_name='ATTEMPT_READ'
                """, bytes(ownerId));
        assertMissingPackage(download(mvc, request.attemptId(), packageId, "bytes=5-"));
        grant(ownerId, "ATTEMPT_READ");

        var corrupted = issued.protectedBytes();
        corrupted[corrupted.length - 1] ^= 1;
        sql.update("UPDATE attempt_offline_package SET protected_payload=? WHERE attempt_id=?", corrupted, bytes(request.attemptId()));
        assertMissingPackage(download(mvc, request.attemptId(), packageId, "bytes=5-"));
        sql.update("UPDATE attempt_offline_package SET protected_payload=? WHERE attempt_id=?",
                issued.protectedBytes(), bytes(request.attemptId()));
        var retry = download(mvc, request.attemptId(), packageId, "bytes=0-");
        assertThat(retry.getStatus()).isEqualTo(200);
        assertThat(retry.getContentAsByteArray()).isEqualTo(first.getContentAsByteArray());
        assertThat(count("attempt_offline_package")).isEqualTo(1);
        var state = tx.execute(status -> lifecycle.lock(request.attemptId()));
        assertThat(state.rowVersion()).isEqualTo(request.expectedStateVersion());
        offline.revoke(request.attemptId(), packageId);
        assertMissingPackage(download(mvc, request.attemptId(), packageId, "bytes=5-"));
    }

    @Test void offlineDownloadFailsBeforeWritingBytesWhenTheStoredPayloadReadFails() throws Exception {
        grant(ownerId, "ATTEMPT_READ");
        var request = offlineCommand(starts.start(command(prepared(), AnswerOrder.AUTHORED, "download-storage")));
        var issued = offline.issue(request, OFFLINE_LIMITS);
        var mvc = offlineDownloadMvc(offline, OFFLINE_LIMITS, 20);
        var reached = new AtomicBoolean();
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("OCTET_LENGTH(protected_payload)")) {
                reached.set(true);
                throw new SQLException("Synthetic unreadable payload", "08006");
            }
        };
        try {
            var response = download(mvc, request.attemptId(), issued.header().packageId(), "bytes=0-");
            assertThat(reached).isTrue();
            assertThat(response.getStatus()).isEqualTo(503);
            assertThat(response.getHeader("Content-Disposition")).isNull();
            assertThat(response.getContentAsString()).contains("Offline download is temporarily unavailable")
                    .doesNotContain("Synthetic", "OCTET_LENGTH");
        } finally { observer().beforeSql = null; }
        var retry = download(mvc, request.attemptId(), issued.header().packageId(), "bytes=0-");
        assertThat(retry.getStatus()).isEqualTo(200);
        assertThat(retry.getContentAsByteArray()).isEqualTo(issued.protectedBytes());
    }

    @Test void offlineDownloadDoesNotLookUpThePackageWhenQuotaStorageIsUnavailable() throws Exception {
        grant(ownerId, "ATTEMPT_READ");
        var request = offlineCommand(starts.start(command(prepared(), AnswerOrder.AUTHORED, "download-quota-fault")));
        var issued = offline.issue(request, OFFLINE_LIMITS);
        var mvc = offlineDownloadMvc(offline, OFFLINE_LIMITS, 20);
        var reached = new AtomicBoolean();
        observer().selects.clear();
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO auth_rate_limits")) {
                reached.set(true);
                throw new SQLException("Synthetic quota store failure", "08006");
            }
        };
        try {
            var response = download(mvc, request.attemptId(), issued.header().packageId(), "bytes=0-");
            assertThat(reached).isTrue();
            assertThat(response.getStatus()).isEqualTo(503);
            assertThat(response.getHeader("Content-Disposition")).isNull();
            assertThat(observer().selects).noneMatch(statement -> statement.contains("FROM attempt_offline_package"));
        } finally { observer().beforeSql = null; }
        assertThat(download(mvc, request.attemptId(), issued.header().packageId(), "bytes=0-").getStatus()).isEqualTo(200);
    }

    @Test void offlineDownloadReadsOneBoundedPayloadAcrossSavedFormSizes(TestReporter reporter) throws Exception {
        grant(ownerId, "ATTEMPT_READ");
        var mvc = offlineDownloadMvc(offline, OFFLINE_LIMITS, 20);
        var selectCounts = new ArrayList<Integer>();
        for (int size : List.of(5, 10, 20)) {
            quizId = newQuiz();
            var ids = mixedDrafts(size);
            var revision = publish(0, ids);
            binding.bind(quizId, revision);
            var request = offlineCommand(starts.start(command(revision, AnswerOrder.AUTHORED, "download-rows-" + size)));
            var issued = offline.issue(request, OFFLINE_LIMITS);
            observer().selects.clear();
            var response = download(mvc, request.attemptId(), issued.header().packageId(), "bytes=0-");
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.getContentAsByteArray()).isEqualTo(issued.protectedBytes());
            assertThat(observer().selects).filteredOn(statement -> statement.contains("OCTET_LENGTH(protected_payload)"))
                    .singleElement().asString().contains("attempt_id=UUID_TO_BIN(?)");
            selectCounts.add(observer().selects.size());
        }
        assertThat(selectCounts).allMatch(count -> count > 0 && count.equals(selectCounts.get(0)));
        reporter.publishEntry("offlineDownloadSelects5_10_20", selectCounts.toString());
    }

    @Test void offlineDownloadNotFoundConsumesQuotaBeforeTheNextPackageLookup() throws Exception {
        grant(ownerId, "ATTEMPT_READ");
        var request = offlineCommand(starts.start(command(prepared(), AnswerOrder.AUTHORED, "download-missing-quota")));
        var issued = offline.issue(request, OFFLINE_LIMITS);
        var mvc = offlineDownloadMvc(offline, OFFLINE_LIMITS, 1);

        observer().selects.clear();
        assertMissingPackage(download(mvc, request.attemptId(), UUID.randomUUID(), "bytes=0-"));
        assertThat(observer().selects).anyMatch(statement -> statement.contains("FROM attempt_offline_package"));

        observer().selects.clear();
        var throttled = download(mvc, request.attemptId(), issued.header().packageId(), "bytes=0-");
        assertThat(throttled.getStatus()).isEqualTo(429);
        assertThat(throttled.getHeader("Retry-After")).isEqualTo("60");
        assertThat(throttled.getHeader("Content-Disposition")).isNull();
        assertThat(observer().selects).noneMatch(statement -> statement.contains("FROM attempt_offline_package"));
    }

    @Test void concurrentDownloadAdaptersShareTheAccountQuotaAndKeepOtherAccountsIndependent() throws Exception {
        grant(ownerId, "ATTEMPT_READ");
        var request = offlineCommand(starts.start(command(prepared(), AnswerOrder.AUTHORED, "download-quota")));
        var issued = offline.issue(request, OFFLINE_LIMITS);
        var first = offlineDownloadMvc(offline, OFFLINE_LIMITS, 1);
        var second = offlineDownloadMvc(offline, OFFLINE_LIMITS, 1);
        var ready = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<MockHttpServletResponse> requestOnFirst = () -> offlineAsOwner(() -> {
                ready.await(10, TimeUnit.SECONDS);
                return download(first, request.attemptId(), issued.header().packageId(), "bytes=0-");
            });
            var firstResult = pool.submit(requestOnFirst);
            var secondResult = pool.submit(() -> offlineAsOwner(() -> {
                ready.await(10, TimeUnit.SECONDS);
                return download(second, request.attemptId(), issued.header().packageId(), "bytes=0-");
            }));
            var results = List.of(firstResult.get(25, TimeUnit.SECONDS), secondResult.get(25, TimeUnit.SECONDS));
            assertThat(results).extracting(MockHttpServletResponse::getStatus).containsExactlyInAnyOrder(200, 429);
            assertThat(results.stream().filter(response -> response.getStatus() == 200).findFirst().orElseThrow()
                    .getContentAsByteArray()).isEqualTo(issued.protectedBytes());
            assertThat(results.stream().filter(response -> response.getStatus() == 429).findFirst().orElseThrow()
                    .getHeader("Retry-After")).isEqualTo("60");
        } finally { pool.shutdownNow(); }

        String peer = "download-peer-" + UUID.randomUUID().toString().substring(0, 10);
        ownerId = user(peer, true);
        grant(ownerId, "ATTEMPT_READ");
        authenticate(peer);
        quizId = newQuiz();
        var peerRequest = offlineCommand(starts.start(command(prepared(), AnswerOrder.AUTHORED, "peer-download")));
        var peerIssued = offline.issue(peerRequest, OFFLINE_LIMITS);
        var peerDownload = download(second, peerRequest.attemptId(), peerIssued.header().packageId(), "bytes=0-");
        assertThat(peerDownload.getStatus()).isEqualTo(200);
        assertThat(peerDownload.getContentAsByteArray()).isEqualTo(peerIssued.protectedBytes());
    }

    private MockMvc offlineDownloadMvc(OfflinePackageService packages, Limits limits, int requests) {
        var auth = new AuthRateLimitProperties();
        auth.setKeySecret("test-only-offline-download-quota-signing-material");
        var store = new MySqlAuthRateLimitStore(sql, JSON, manager, auth, clock);
        var settings = new OfflinePackageDownloadProperties(limits.maxItems(), Math.toIntExact(limits.maxPackageBytes()), requests, 60);
        var service = new OfflinePackageDownloadServiceImpl(packages, identity, store, metrics, settings, auth);
        return MockMvcBuilders.standaloneSetup(new OfflinePackageDownloadController(service))
                .setControllerAdvice(new OfflinePackageDownloadErrorHandler()).build();
    }

    private static MockHttpServletResponse download(MockMvc mvc, UUID attemptId, UUID packageId, String range) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/v2/attempts/{attemptId}/offline-packages/{packageId}", attemptId, packageId).header("Range", range))
                .andReturn().getResponse();
    }

    private static void assertMissingPackage(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getHeader("Content-Disposition")).isNull();
        assertThat(response.getHeader("QuizMaker-Offline-Expires-At")).isNull();
        assertThat(JSON.readTree(response.getContentAsString()).path("detail").asText()).isEqualTo("Offline package is unavailable");
    }

    @Test void offlineIssuanceUsesTheCommittedFormAndReusesTheExactEncryptedPackage() {
        grant(ownerId, "ATTEMPT_READ");
        var revision = prepared();
        var started = starts.start(command(revision, AnswerOrder.SHUFFLED_PER_ATTEMPT, "offline-first"));
        var request = offlineCommand(started);
        var online = targetSnapshot();
        var issued = offline.issue(request, OFFLINE_LIMITS);
        assertThat(issued.header().formId()).isEqualTo(started.formId());
        assertThat(issued.header().subjectId()).isEqualTo(ownerId);
        assertThat(issued.header().issuedStateVersion()).isEqualTo(started.stateVersion());
        assertThat(issued.header().expiresAt()).isEqualTo(clock.instant().plus(Duration.ofDays(7)));
        assertThat(count("attempt_offline_package_used")).isEqualTo(1);
        assertThat(count("attempt_offline_package")).isEqualTo(1);
        assertThat(targetSnapshot()).isEqualTo(online);

        var reread = offlineAt(clock).issue(request, OFFLINE_LIMITS);
        assertThat(reread.header()).isEqualTo(issued.header());
        assertThat(reread.protectedBytes()).isEqualTo(issued.protectedBytes());
        assertThat(offline.verify(started.attemptId(), issued.header().packageId(), OFFLINE_LIMITS).protectedBytes())
                .isEqualTo(issued.protectedBytes());
        offlineRejected(() -> offline.issue(offlineCommand(started), OFFLINE_LIMITS), OfflineContractException.Reason.CONFLICT);
        offlineRejected(() -> offline.issue(new OfflinePackageService.Command(started.attemptId(), started.formId(),
                started.stateVersion() + 1, request.commandId()), OFFLINE_LIMITS), OfflineContractException.Reason.CONFLICT);

        sql.update("""
                DELETE rp FROM role_permissions rp JOIN user_roles ur ON ur.role_id=rp.role_id
                JOIN permissions p ON p.permission_id=rp.permission_id
                WHERE ur.user_id=? AND p.permission_name='ATTEMPT_READ'
                """, bytes(ownerId));
        offlineRejected(() -> offline.issue(request, OFFLINE_LIMITS), OfflineContractException.Reason.DENIED);
        grant(ownerId, "ATTEMPT_READ");
        assertThat(offline.issue(request, OFFLINE_LIMITS).header()).isEqualTo(issued.header());

        sql.update("UPDATE attempt_offline_package SET command_id=? WHERE attempt_id=?",
                bytes(UUID.randomUUID()), bytes(started.attemptId()));
        offlineRejected(() -> offline.verify(started.attemptId(), issued.header().packageId(), OFFLINE_LIMITS),
                OfflineContractException.Reason.DENIED);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void offlineReplayAndVerificationHonorVisibilityAfterARealAcceptedAnswer(boolean allowAcceptedRevisit) {
        grant(ownerId, "ATTEMPT_READ", "ATTEMPT_CREATE");
        var revision = prepared();
        var original = command(revision, AnswerOrder.AUTHORED, "offline-visibility");
        var started = starts.start(new AttemptStartService.Command(original.version(), original.quizId(), original.content(),
                original.publicationVersion(), original.key(), original.preset(), original.context(), original.legacyMode(),
                original.answerOrder(), false, new NavigationPolicy(NavigationMode.FREE,
                        new NavigationRules(1, false, allowAcceptedRevisit))));
        var request = offlineCommand(started);
        var issued = offline.issue(request, OFFLINE_LIMITS);
        var packageId = issued.header().packageId();
        assertThat(offline.issue(request, OFFLINE_LIMITS).protectedBytes()).isEqualTo(issued.protectedBytes());
        assertThat(offline.verify(started.attemptId(), packageId, OFFLINE_LIMITS).protectedBytes())
                .isEqualTo(issued.protectedBytes());

        var before = tx.execute(status -> readFacts.read(started.attemptId(), AttemptReadFactsService.Purpose.ACTIVE_DELIVERY));
        var source = before.revision().items().stream().filter(item -> item.question().type() == QuestionType.TRUE_FALSE)
                .findFirst().orElseThrow().id();
        var item = before.form().items().stream().filter(candidate -> candidate.sourceItemId().equals(source))
                .findFirst().orElseThrow().id();
        assertThat(before.visible(item)).isTrue();
        var answer = new ResponseAcceptanceService.Command(started.attemptId(), item,
                started.stateVersion(), CommandReceipt.Key.from("offline-visibility-answer"), QuestionType.TRUE_FALSE,
                JSON.createObjectNode().put("answer", true));
        var accepted = responseAcceptance.accept(answer);
        assertThat(accepted.replayed()).isFalse();
        assertThat(accepted.feedback().score()).isOne();
        var replay = responseAcceptance.accept(answer);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.feedback()).isEqualTo(allowAcceptedRevisit ? accepted.feedback() : null);
        var after = tx.execute(status -> readFacts.read(started.attemptId(), AttemptReadFactsService.Purpose.ACTIVE_DELIVERY));
        assertThat(after.access().stateVersion()).isGreaterThan(issued.header().issuedStateVersion());
        assertThat(after.visible(item)).isEqualTo(allowAcceptedRevisit);

        observer().selects.clear();
        if (allowAcceptedRevisit) {
            assertThat(offline.issue(request, OFFLINE_LIMITS).protectedBytes()).isEqualTo(issued.protectedBytes());
            assertThat(offline.verify(started.attemptId(), packageId, OFFLINE_LIMITS).protectedBytes())
                    .isEqualTo(issued.protectedBytes());
        } else {
            offlineRejected(() -> offline.issue(request, OFFLINE_LIMITS), OfflineContractException.Reason.INELIGIBLE);
            offlineRejected(() -> offline.verify(started.attemptId(), packageId, OFFLINE_LIMITS),
                    OfflineContractException.Reason.INELIGIBLE);
            assertThat(observer().selects).noneMatch(statement -> statement.contains("protected_payload"));
        }
        assertThat(count("attempt_offline_package")).isEqualTo(1);
        assertThat(count("attempt_offline_package_used")).isEqualTo(1);
    }

    @Test void offlineStoredPackageAppliesCurrentItemAndByteCapsToReplayAndVerification() {
        grant(ownerId, "ATTEMPT_READ");
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "offline-current-caps"));
        var request = offlineCommand(started);
        offlineRejected(() -> offline.issue(request, new Limits(4, OFFLINE_LIMITS.maxPackageBytes())),
                OfflineContractException.Reason.LIMIT);
        assertThat(count("attempt_offline_package")).isZero();
        var issued = offline.issue(request, OFFLINE_LIMITS);
        var packageId = issued.header().packageId();
        int byteCount = issued.protectedBytes().length;

        for (var tooSmall : List.of(new Limits(4, byteCount), new Limits(5, byteCount - 1))) {
            offlineRejected(() -> offline.issue(request, tooSmall), OfflineContractException.Reason.LIMIT);
            offlineRejected(() -> offline.verify(started.attemptId(), packageId, tooSmall), OfflineContractException.Reason.LIMIT);
        }
        var exact = new Limits(5, byteCount);
        assertThat(offline.issue(request, exact).protectedBytes()).isEqualTo(issued.protectedBytes());
        assertThat(offline.verify(started.attemptId(), packageId, exact).protectedBytes()).isEqualTo(issued.protectedBytes());
        assertThat(count("attempt_offline_package")).isEqualTo(1);
    }

    @Test void offlineClearsNestedAdapterDiagnosticsBeforeTheTransactionLogsRollback() {
        grant(ownerId, "ATTEMPT_READ");
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "offline-diagnostic"));
        var request = offlineCommand(started);
        var issued = offline.issue(request, OFFLINE_LIMITS);
        String nested = "Synthetic offline adapter nested diagnostic";
        String suppressed = "Synthetic offline adapter suppressed diagnostic";
        var failingCrypto = new OfflinePackageCrypto() {
            @Override public Sealer active() { return offlineCrypto.active(); }
            @Override public int authenticate(OfflinePackageContract.Header header, UUID commandId, byte[] protectedBytes) {
                var failure = new OfflineContractException(OfflineContractException.Reason.UNAVAILABLE);
                failure.initCause(new IllegalStateException(nested));
                failure.addSuppressed(new IllegalArgumentException(suppressed));
                throw failure;
            }
        };
        var service = offlineAt(clock, failingCrypto);
        try (var spring = new RequestLogs(TransactionTemplate.class, Level.DEBUG)) {
            assertThatThrownBy(() -> service.verify(started.attemptId(), issued.header().packageId(), OFFLINE_LIMITS))
                    .isInstanceOfSatisfying(OfflineContractException.class, failure -> {
                        assertThat(failure.reason()).isEqualTo(OfflineContractException.Reason.UNAVAILABLE);
                        assertThat(failure.getSuppressed()).isEmpty();
                    }).hasNoCause();
            assertThat(spring.events.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("Initiating transaction rollback on application exception"));
            spring.assertNoDiagnostics(nested, suppressed);
        }
        assertThat(offline.issue(request, OFFLINE_LIMITS).protectedBytes()).isEqualTo(issued.protectedBytes());
    }

    @Test void offlineIssuanceRejectsForeignUntypedStaleAndTimedRequests() {
        grant(ownerId, "ATTEMPT_READ");
        var revision = prepared();
        var roster = publishAssignment(revision, ownerId, personal(),
                new Availability(clock.instant().minusSeconds(10), clock.instant().plusSeconds(3600)), null);
        var assigned = starts.startAssignment(assignmentCommand(roster, "offline-assigned"));
        offlineRejected(() -> offline.issue(offlineCommand(assigned), OFFLINE_LIMITS), OfflineContractException.Reason.INELIGIBLE);

        var started = starts.start(timed(command(revision, AnswerOrder.AUTHORED, "offline-timed"),
                Duration.ofMinutes(30), null));
        offlineRejected(() -> offline.issue(offlineCommand(started), OFFLINE_LIMITS), OfflineContractException.Reason.INELIGIBLE);
        finish(started.attemptId());
        var eligible = starts.start(command(revision, AnswerOrder.AUTHORED, "offline-access"));
        var request = offlineCommand(eligible);
        offlineRejected(() -> offline.issue(new OfflinePackageService.Command(request.attemptId(), UUID.randomUUID(),
                request.expectedStateVersion(), request.commandId()), OFFLINE_LIMITS), OfflineContractException.Reason.STALE_STATE);
        offlineRejected(() -> offline.issue(request, new Limits(1, 4096)), OfflineContractException.Reason.LIMIT);

        var other = assignmentParticipant();
        grant(other.id(), "ATTEMPT_READ", "QUESTION_UPDATE", "QUIZ_MODERATE");
        authenticate(other.name());
        offlineRejected(() -> offline.issue(request, OFFLINE_LIMITS), OfflineContractException.Reason.DENIED);
        SecurityContextHolder.clearContext();
        offlineRejected(() -> offline.issue(request, OFFLINE_LIMITS), OfflineContractException.Reason.DENIED);
        assertThat(count("attempt_offline_package_used")).isZero();
        assertThat(count("attempt_offline_package")).isZero();
        authenticate(username);
        var issued = offline.issue(request, OFFLINE_LIMITS);
        finish(eligible.attemptId());
        offlineRejected(() -> offline.verify(eligible.attemptId(), issued.header().packageId(), OFFLINE_LIMITS),
                OfflineContractException.Reason.INELIGIBLE);
    }

    @Test void offlineStorageFailureAndCallerRollbackLeaveNeitherAuthoritativeWrite() {
        grant(ownerId, "ATTEMPT_READ");
        var request = offlineCommand(starts.start(command(prepared(), AnswerOrder.AUTHORED, "offline-rollback")));
        var keyring = new org.springframework.beans.factory.support.StaticListableBeanFactory();
        keyring.addBean("offlineKeys", new OfflinePackageKeys() {
            public Optional<Active> active() { return offlineKeys.active(); }
            public Optional<SecretKey> readable(int version) { return Optional.empty(); }
        });
        var unreadableKey = new AesGcmOfflinePackageCrypto(keyring.getBeanProvider(OfflinePackageKeys.class));
        offlineRejected(() -> offlineAt(clock, unreadableKey).issue(request, OFFLINE_LIMITS),
                OfflineContractException.Reason.UNAVAILABLE);
        assertThat(count("attempt_offline_package_used")).isZero();
        assertThat(count("attempt_offline_package")).isZero();

        var markerReached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_offline_package_used")) markerReached.set(true);
        };
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_offline_package (") && markerReached.get())
                throw new SQLException("Synthetic offline storage failure", "08006");
        };
        try (var spring = new RequestLogs(org.springframework.transaction.interceptor.TransactionInterceptor.class, Level.TRACE)) {
            offlineRejected(() -> offline.issue(request, OFFLINE_LIMITS), OfflineContractException.Reason.UNAVAILABLE);
            assertThat(markerReached).isTrue();
            assertThat(spring.events.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("JdbcOfflinePackageStore.insert", "Database operation failed"));
            spring.assertNoDiagnostics("Synthetic offline storage failure", "INSERT INTO attempt_offline_package");
        } finally {
            observer().reset();
        }
        assertThat(count("attempt_offline_package_used")).isZero();
        assertThat(count("attempt_offline_package")).isZero();
        tx.executeWithoutResult(status -> {
            var returned = offline.issue(request, OFFLINE_LIMITS);
            assertThat(offline.verify(request.attemptId(), returned.header().packageId(), OFFLINE_LIMITS).header())
                    .isEqualTo(returned.header());
            status.setRollbackOnly();
        });
        assertThat(count("attempt_offline_package_used")).isZero();
        assertThat(count("attempt_offline_package")).isZero();
        assertThat(offline.issue(request, OFFLINE_LIMITS).header().attemptId()).isEqualTo(request.attemptId());
        assertThat(count("attempt_offline_package")).isEqualTo(1);
    }

    @Test void offlineRetryReconcilesALostCommitAcknowledgementAfterRestart() {
        grant(ownerId, "ATTEMPT_READ");
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "offline-lost-ack"));
        var request = offlineCommand(started);
        var inserted = new AtomicBoolean();
        var commitReached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_offline_package (")) inserted.set(true);
        };
        observer().afterCommit = connection -> {
            if (inserted.get() && commitReached.compareAndSet(false, true))
                throw new SQLException("Synthetic lost offline commit acknowledgement", "08006");
        };
        try {
            offlineRejected(() -> offline.issue(request, OFFLINE_LIMITS), OfflineContractException.Reason.UNAVAILABLE);
            assertThat(commitReached).isTrue();
        } finally {
            observer().reset();
        }
        var packageId = sql.queryForObject("SELECT BIN_TO_UUID(package_id) FROM attempt_offline_package", String.class);
        var protectedBytes = sql.queryForObject("SELECT protected_payload FROM attempt_offline_package", byte[].class);
        var reconciled = offlineAt(clock).issue(request, OFFLINE_LIMITS);
        assertThat(reconciled.header().packageId()).isEqualTo(UUID.fromString(packageId));
        assertThat(reconciled.protectedBytes()).isEqualTo(protectedBytes);
        assertThat(count("attempt_offline_package_used")).isEqualTo(1);
        assertThat(count("attempt_offline_package")).isEqualTo(1);
    }

    @Test void concurrentOfflineRetriesAndRevocationUseTheSameAttemptLock() throws Exception {
        grant(ownerId, "ATTEMPT_READ");
        var request = offlineCommand(starts.start(command(prepared(), AnswerOrder.AUTHORED, "offline-race")));
        var pool = Executors.newFixedThreadPool(2);
        try {
            var inserted = new CountDownLatch(1);
            var commit = new CountDownLatch(1);
            var first = pool.submit(() -> offlineAsOwner(() -> tx.execute(status -> {
                var issued = offline.issue(request, OFFLINE_LIMITS);
                inserted.countDown();
                awaitOfflineGate(commit);
                return issued;
            })));
            assertThat(inserted.await(10, TimeUnit.SECONDS)).isTrue();
            var second = pool.submit(() -> offlineAsOwner(() -> offline.issue(request, OFFLINE_LIMITS)));
            try { awaitAssignmentLock("attempt_lifecycle_state", second); }
            finally { commit.countDown(); }
            var issued = first.get(10, TimeUnit.SECONDS);
            assertThat(second.get(10, TimeUnit.SECONDS).protectedBytes()).isEqualTo(issued.protectedBytes());
            assertThat(count("attempt_offline_package")).isEqualTo(1);

            var revoked = new CountDownLatch(1);
            var commitRevocation = new CountDownLatch(1);
            var winner = pool.submit(() -> offlineAsOwner(() -> tx.execute(status -> {
                offline.revoke(request.attemptId(), issued.header().packageId());
                revoked.countDown();
                awaitOfflineGate(commitRevocation);
                return null;
            })));
            assertThat(revoked.await(10, TimeUnit.SECONDS)).isTrue();
            var replay = pool.submit(() -> offlineAsOwner(() -> offline.issue(request, OFFLINE_LIMITS)));
            try { awaitAssignmentLock("attempt_lifecycle_state", replay); }
            finally { commitRevocation.countDown(); }
            winner.get(10, TimeUnit.SECONDS);
            assertThatThrownBy(() -> replay.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(OfflineContractException.class)
                    .satisfies(failure -> assertThat(((OfflineContractException) failure.getCause()).reason())
                            .isEqualTo(OfflineContractException.Reason.DENIED));
            offline.revoke(request.attemptId(), issued.header().packageId());
            assertThat(sql.queryForObject("SELECT payload_available FROM attempt_offline_package", Boolean.class)).isFalse();
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void offlineExpiryAndRetentionNeverReopenIssuance() {
        grant(ownerId, "ATTEMPT_READ");
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "offline-expiry"));
        var request = offlineCommand(started);
        var issued = offline.issue(request, OFFLINE_LIMITS);
        var packageId = issued.header().packageId();
        var expiry = issued.header().expiresAt();
        var installation = new OfflineRetentionTestInstallation();
        var scope = installation.allow(started.attemptId(), ownerId);
        var retention = offlineRetention(installation);
        var micros = java.time.temporal.ChronoUnit.MICROS;
        clock.at(expiry.minus(1, micros));
        assertThat(offline.verify(request.attemptId(), packageId, OFFLINE_LIMITS).header()).isEqualTo(issued.header());
        assertThat(retention.preview(scope, packageId, null, 1).eligible()).isEmpty();

        clock.at(expiry);
        offlineRejected(() -> offline.issue(request, OFFLINE_LIMITS), OfflineContractException.Reason.EXPIRED);
        offlineRejected(() -> offline.verify(request.attemptId(), packageId, OFFLINE_LIMITS),
                OfflineContractException.Reason.EXPIRED);
        var expiryTarget = retention.preview(scope, packageId, null, 1).eligible().get(0);
        assertThat(expiryTarget.action()).isEqualTo(OfflineRetentionService.Action.EXPIRE_PAYLOAD);
        var clear = new OfflineRetentionService.Command(UUID.randomUUID(), scope, expiryTarget);
        var wrongScope = installation.allow(started.attemptId(), UUID.randomUUID());
        assertThat(retention.remove(new OfflineRetentionService.Command(clear.id(), wrongScope, expiryTarget)).outcome())
                .isEqualTo(OfflineRetentionService.Outcome.PENDING);
        installation.protections.put(started.attemptId(), OfflineRetentionAuthority.Protection.SCHEDULING_HOLD);
        assertThat(retention.remove(clear).outcome()).isEqualTo(OfflineRetentionService.Outcome.PENDING);
        assertThat(sql.queryForObject("SELECT payload_available FROM attempt_offline_package", Boolean.class)).isTrue();
        installation.protections.clear();

        var reachedAudit = new AtomicBoolean();
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO execution_audit_fact")) {
                assertThat(sql.queryForObject("SELECT payload_available FROM attempt_offline_package", Boolean.class)).isFalse();
                assertThat(count("attempt_offline_removal")).isEqualTo(1);
                reachedAudit.set(true);
                throw new SQLException("Injected retention audit failure");
            }
        };
        try { offlineRejected(() -> retention.remove(clear), OfflineContractException.Reason.UNAVAILABLE); }
        finally { observer().reset(); }
        assertThat(reachedAudit).isTrue();
        assertThat(sql.queryForObject("SELECT payload_available FROM attempt_offline_package", Boolean.class)).isTrue();
        assertThat(count("attempt_offline_removal")).isZero();

        var reachedCommit = new AtomicBoolean();
        observer().beforeCommit = connection -> {
            assertThat(count("attempt_offline_removal")).isEqualTo(1);
            assertThat(sql.queryForObject("SELECT payload_available FROM attempt_offline_package", Boolean.class)).isFalse();
            connection.rollback();
            reachedCommit.set(true);
            throw new SQLException("Synthetic commit acknowledgement loss before commit", "08006");
        };
        try { offlineRejected(() -> retention.remove(clear), OfflineContractException.Reason.UNAVAILABLE); }
        finally { observer().reset(); }
        assertThat(reachedCommit).isTrue();
        assertThat(sql.queryForObject("SELECT payload_available FROM attempt_offline_package", Boolean.class)).isTrue();
        assertThat(count("attempt_offline_removal")).isZero();

        reachedCommit.set(false);
        observer().afterCommit = connection -> {
            reachedCommit.set(true);
            throw new SQLException("Synthetic commit acknowledgement loss after commit", "08006");
        };
        try { offlineRejected(() -> retention.remove(clear), OfflineContractException.Reason.UNAVAILABLE); }
        finally { observer().reset(); }
        assertThat(reachedCommit).isTrue();
        assertThat(sql.queryForObject("SELECT payload_available FROM attempt_offline_package", Boolean.class)).isFalse();
        assertThat(count("attempt_offline_removal")).isEqualTo(1);
        clock.at(expiry.plusSeconds(1));
        var cleared = OfflineRetentionService.Working.applied(expiry);
        assertThat(retention.remove(clear)).isEqualTo(cleared);
        var originalActor = installation.actor;
        installation.actor = UUID.randomUUID();
        assertThat(retention.remove(clear).outcome()).isEqualTo(OfflineRetentionService.Outcome.CONFLICT);
        installation.actor = originalActor;
        var changed = new OfflineRetentionService.Target(packageId, 1, expiryTarget.action(), expiry.plusSeconds(1), null);
        assertThat(retention.remove(new OfflineRetentionService.Command(clear.id(), scope, changed)).outcome())
                .isEqualTo(OfflineRetentionService.Outcome.CONFLICT);
        assertThat(sql.queryForObject("SELECT payload_available FROM attempt_offline_package", Boolean.class)).isFalse();

        clock.at(expiry.plus(Duration.ofDays(30)).minus(1, micros));
        assertThat(retention.preview(scope, packageId, null, 1).eligible()).isEmpty();
        clock.at(expiry.plus(Duration.ofDays(30)));
        var metadata = retention.preview(scope, packageId, null, 1).eligible().get(0);
        assertThat(metadata.action()).isEqualTo(OfflineRetentionService.Action.REMOVE_METADATA);
        assertThat(retention.remove(new OfflineRetentionService.Command(UUID.randomUUID(), scope, metadata)).outcome())
                .isEqualTo(OfflineRetentionService.Outcome.APPLIED);
        assertThat(count("attempt_offline_package")).isZero();
        assertThat(count("attempt_offline_package_used")).isEqualTo(1);
        assertThat(count("attempt_offline_security_event")).isEqualTo(1);
        offlineRejected(() -> offline.issue(offlineCommand(started), OFFLINE_LIMITS), OfflineContractException.Reason.EXPIRED);

        var securityDeadline = issued.header().issuedAt().plus(Duration.ofDays(90));
        clock.at(securityDeadline.minus(1, micros));
        assertThat(retention.preview(scope, packageId, null, 1).eligible()).isEmpty();
        clock.at(securityDeadline);
        var security = retention.preview(scope, packageId, null, 1).eligible().get(0);
        assertThat(security.action()).isEqualTo(OfflineRetentionService.Action.REMOVE_SECURITY);
        assertThat(retention.remove(new OfflineRetentionService.Command(UUID.randomUUID(), scope, security)).outcome())
                .isEqualTo(OfflineRetentionService.Outcome.APPLIED);
        assertThat(count("attempt_offline_security_event")).isZero();
        assertThat(count("attempt_offline_package_used")).isEqualTo(1);
        assertThat(count("attempt_offline_removal")).isEqualTo(3);
    }

    @Test void retentionPagesAnExactPackageWithBoundedReadsAndLeavesUnsupportedEvidencePending() {
        grant(ownerId, "ATTEMPT_READ");
        var revision = prepared();
        var first = starts.start(command(revision, AnswerOrder.AUTHORED, "retention-page"));
        var original = offline.issue(offlineCommand(first), OFFLINE_LIMITS);
        var installation = new OfflineRetentionTestInstallation();
        var scope = installation.allow(first.attemptId(), ownerId);
        var retention = offlineRetention(installation);
        var startTime = clock.instant();
        clock.at(startTime.plus(Duration.ofDays(90)));
        observer().selects.clear();
        assertThat(retention.preview(scope, original.header().packageId(), null, 1).nextEvent()).isNull();
        int firstReads = observer().selects.size();
        clock.at(startTime);
        offline.revoke(first.attemptId(), original.header().packageId());
        for (int i = 0; i < 3; i++) {
            quizId = newQuiz();
            var peer = starts.start(command(prepared(), AnswerOrder.AUTHORED, "retention-page-peer-" + i));
            offline.issue(offlineCommand(peer), OFFLINE_LIMITS);
        }
        sql.update("""
                INSERT INTO attempt_offline_security_event (event_id, package_id, manifest_version, kind, recorded_at)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), 2, 'FUTURE', ?)
                """, UUID.randomUUID().toString(), original.header().packageId().toString(),
                LocalDateTime.ofInstant(startTime, ZoneOffset.UTC));
        clock.at(startTime.plus(Duration.ofDays(90)));
        observer().selects.clear();
        var page = retention.preview(scope, original.header().packageId(), null, 1);
        assertThat(page.nextEvent()).isNotNull();
        assertThat(observer().selects).hasSize(firstReads);
        assertThat(observer().selects.stream().filter(statement -> statement.contains("attempt_offline_security_event")))
                .singleElement().satisfies(statement -> assertThat(statement).contains("WHERE package_id=", "LIMIT"));
        var eventIds = new HashSet<UUID>();
        int pending = 0;
        int pages = 0;
        while (true) {
            pages++;
            page.eligible().stream().filter(target -> target.eventId() != null)
                    .forEach(target -> assertThat(eventIds.add(target.eventId())).isTrue());
            pending += page.pending();
            if (page.nextEvent() == null) break;
            assertThat(pages).isLessThan(3);
            page = retention.preview(scope, original.header().packageId(), page.nextEvent(), 1);
        }
        assertThat(pages).isEqualTo(3);
        assertThat(pending).isEqualTo(1);
        assertThat(eventIds).hasSize(2);
        assertThat(count("attempt_offline_security_event")).isEqualTo(6);
    }

    private OfflineRetentionService offlineRetention(OfflineRetentionTestInstallation installation) {
        var guard = new OfflineRetentionGuard(offlineRetentionStore, Optional.of(installation),
                Optional.of(installation), true);
        return new OfflineRetentionServiceImpl(offlineRetentionStore, offlineStore, lifecycle, Optional.of(installation),
                Optional.of(installation), guard, executionAudit, clock, metrics, manager);
    }

    @Test void verifiedEmptyRestoreOpensOnlyItsExactWindow() {
        grant(ownerId, "ATTEMPT_READ");
        var attempt = starts.start(command(prepared(), AnswerOrder.AUTHORED, "offline-empty-restore"));
        var request = offlineCommand(attempt);
        var installation = new OfflineRetentionTestInstallation();
        var scope = installation.allow(attempt.attemptId(), ownerId);
        var guard = new OfflineRetentionGuard(offlineRetentionStore, Optional.of(installation),
                Optional.of(installation), true);
        var restarted = new OfflinePackageServiceImpl(identity, acceptedResponses, lifecycle, attemptAccess, readFacts,
                snapshots, languageProjection, offlineStore, guard, offlineCrypto, clock, metrics, manager);
        var retention = offlineRetention(installation);
        var noIssuance = new OfflineRestoreControl.Operations(UUID.randomUUID(), Optional.empty(), 0, 0);
        var window = new OfflineRestoreControl.Window(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), scope, 0, noIssuance);
        installation.windows.put(attempt.attemptId(), window);
        offlineRejected(() -> restarted.issue(request, OFFLINE_LIMITS), OfflineContractException.Reason.UNAVAILABLE);
        assertThat(retention.replay(scope, 0).complete()).isTrue();
        var original = restarted.issue(request, OFFLINE_LIMITS);
        var packageId = original.header().packageId();
        assertThat(retention.replay(scope, 0).complete()).isTrue();
        assertThat(restarted.verify(attempt.attemptId(), packageId, OFFLINE_LIMITS).protectedBytes())
                .isEqualTo(original.protectedBytes());
        installation.windows.put(attempt.attemptId(), new OfflineRestoreControl.Window(window.restoreId(),
                UUID.randomUUID(), window.lineageId(), window.evidenceId(), scope, 0, noIssuance));
        offlineRejected(() -> restarted.verify(attempt.attemptId(), packageId, OFFLINE_LIMITS),
                OfflineContractException.Reason.UNAVAILABLE);
        offlineRejected(() -> retention.replay(scope, 0), OfflineContractException.Reason.UNAVAILABLE);

        // The retained package has a real ISSUED event. A truncated proof cannot open it.
        var header = original.header();
        var issued = new OfflineRestoreControl.Issuance(packageId, request.commandId(), header.formId(),
                header.version(), header.issuedAt(), header.expiresAt());
        var truncated = new OfflineRestoreControl.Window(UUID.randomUUID(), window.snapshotId(), window.lineageId(),
                UUID.randomUUID(), scope, 0,
                new OfflineRestoreControl.Operations(UUID.randomUUID(), Optional.of(issued), 0, 0));
        installation.windows.put(attempt.attemptId(), truncated);
        offlineRejected(() -> retention.replay(scope, 0), OfflineContractException.Reason.UNAVAILABLE);
        offlineRejected(() -> restarted.verify(attempt.attemptId(), packageId, OFFLINE_LIMITS),
                OfflineContractException.Reason.UNAVAILABLE);
        assertThat(offlineRetentionStore.checkpoint(truncated.restoreId(), attempt.attemptId())).isEmpty();
        assertThat(count("attempt_offline_restore_checkpoint")).isEqualTo(1);
        assertThat(count("attempt_offline_removal")).isZero();
    }

    @Test void offlineIssueAndReplayReadsAreBoundedAcrossSavedForms(TestReporter reporter) {
        grant(ownerId, "ATTEMPT_READ");
        var issueReads = new ArrayList<Integer>();
        var retryReads = new ArrayList<Integer>();
        for (int size : List.of(5, 10, 20)) {
            quizId = newQuiz();
            var ids = mixedDrafts(size);
            var revision = publish(0, ids);
            binding.bind(quizId, revision);
            var request = offlineCommand(starts.start(command(revision, AnswerOrder.AUTHORED, "offline-rows-" + size)));
            observer().selects.clear();
            var issued = offline.issue(request, OFFLINE_LIMITS);
            issueReads.add(observer().selects.size());
            observer().selects.clear();
            assertThat(offline.issue(request, OFFLINE_LIMITS).header()).isEqualTo(issued.header());
            retryReads.add(observer().selects.size());
        }
        assertThat(issueReads).allMatch(n -> n > 0 && n.equals(issueReads.get(0)));
        assertThat(retryReads).allMatch(n -> n > 0 && n < issueReads.get(0) && n.equals(retryReads.get(0)));
        reporter.publishEntry("offlineIssueSelects5_10_20", issueReads.toString());
        reporter.publishEntry("offlineRetrySelects5_10_20", retryReads.toString());
    }

    private static OfflinePackageService.Command offlineCommand(AttemptStartService.Result started) {
        return new OfflinePackageService.Command(started.attemptId(), started.formId(), started.stateVersion(), UUID.randomUUID());
    }

    private OfflinePackageService offlineAt(Clock at) {
        return offlineAt(at, offlineCrypto);
    }

    private OfflinePackageService offlineAt(Clock at, OfflinePackageCrypto crypto) {
        return new OfflinePackageServiceImpl(identity, acceptedResponses, lifecycle, attemptAccess, readFacts,
                snapshots, languageProjection, offlineStore, offlineRetentionGuard, crypto, at, metrics, manager);
    }

    private <T> T offlineAsOwner(Callable<T> action) throws Exception {
        authenticate(username);
        try { return action.call(); }
        finally { SecurityContextHolder.clearContext(); }
    }

    private static void offlineRejected(Runnable request, OfflineContractException.Reason reason) {
        assertThatThrownBy(request::run).isInstanceOfSatisfying(OfflineContractException.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason)).hasNoCause();
    }

    private static void awaitOfflineGate(CountDownLatch gate) {
        try { awaitAssignmentGate(gate); }
        catch (SQLException failure) { throw new AssertionError(failure); }
    }
    private static AttemptStartService.Command timed(AttemptStartService.Command c, Duration duration, Instant close) {
        return new AttemptStartService.Command(c.version(),c.quizId(),c.content(),c.publicationVersion(),c.key(),c.preset(),c.context(),
                c.legacyMode(),c.answerOrder(),c.draftsEnabled(),c.navigation(),c.delivery(),c.selection(),c.attemptLimit(),new TimingPolicy(TimingMode.TOTAL_ATTEMPT,duration,close));
    }

    private static byte[] bytes(UUID id) {
        return java.nio.ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }
    private void finish(UUID attemptId) {
        // Actual #528 terminal writer, not a fake eligibility history. Full submit is tested in #529's fixture.
        tx.executeWithoutResult(s -> {
            var current = lifecycle.lock(attemptId);
            lifecycle.save(attemptId, current.rowVersion(), new uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.State(1,
                    uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.Execution.SUBMITTED,
                    uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.AnswerCollection.COMPLETE));
        });
    }
    private static AttemptStartService.Command limited(AttemptStartService.Command c, Long maximum, Duration cooldown) {
        return new AttemptStartService.Command(c.version(), c.quizId(), c.content(), c.publicationVersion(), c.key(), c.preset(), c.context(),
                c.legacyMode(), c.answerOrder(), c.draftsEnabled(), c.navigation(), c.delivery(), c.selection(),
                new AttemptLimitPolicy(maximum == null ? AttemptLimitMode.UNLIMITED : AttemptLimitMode.FIXED_COUNT, maximum, cooldown));
    }
    private AttemptStartService serviceWithClock(Clock at) {
        return withGate(new AttemptAllowanceServiceImpl(new JdbcAttemptAllowanceRepository(new NamedParameterJdbcTemplate(source)),
                new RetakeEligibilityServiceImpl(at, metrics), new PublicationAttemptEntryReader()), at);
    }

    private AttemptStartService withGate(AttemptAllowanceService gate, Clock at) {
        return new AttemptStartServiceImpl(identity, sources, presets, policies, snapshots, contracts, selector, materializer, subjects, lifecycle, trace,
                new CommandReceiptServiceImpl(new JdbcCommandReceiptRepository(new NamedParameterJdbcTemplate(source)), manager, at, metrics),
                metrics, new JdbcNavigationRepository(new NamedParameterJdbcTemplate(source)), gate, timing, new JdbcUngradedActivityRepository(new NamedParameterJdbcTemplate(source)), manager, practiceLanguages, assignmentStartContexts, sectionedStarts, branchStarts, scenarioFlow, assignedActivities, assignedNotices, formalOpportunities, accommodations);
    }
    private static AttemptStartService.Command selected(AttemptStartService.Command c, Configuration selection) {
        return new AttemptStartService.Command(c.version(), c.quizId(), c.content(), c.publicationVersion(), c.key(), c.preset(),
                c.context(), c.legacyMode(), c.answerOrder(), c.draftsEnabled(), c.navigation(), c.delivery(), selection);
    }
    private Object selectedRace(AttemptStartService.Command command) {
        authenticate(username);
        try { return randomStarts().start(command); }
        catch (AttemptStartException failure) { return failure.reason(); }
        finally { SecurityContextHolder.clearContext(); }
    }

    private AttemptStartService restarted() {
        var receipt = new CommandReceiptServiceImpl(new JdbcCommandReceiptRepository(new NamedParameterJdbcTemplate(source)), manager, clock, metrics);
        return new AttemptStartServiceImpl(identity, sources, presets, policies, snapshots, contracts, selector, materializer,
                subjects, lifecycle, trace, receipt, metrics, new JdbcNavigationRepository(new NamedParameterJdbcTemplate(source)), allowance, timing, new JdbcUngradedActivityRepository(new NamedParameterJdbcTemplate(source)), manager, practiceLanguages, assignmentStartContexts, sectionedStarts, branchStarts, scenarioFlow, assignedActivities, assignedNotices, formalOpportunities, accommodations);
    }
    private Object raced(AttemptStartService.Command command, int isolation) {
        authenticate(username);
        try {
            var independent = new TransactionTemplate(manager); independent.setIsolationLevel(isolation);
            return independent.execute(s -> starts.start(command));
        } catch (AttemptStartException failure) { return failure.reason(); }
        finally { SecurityContextHolder.clearContext(); }
    }
    private void assertNoTargetRows() { TARGET_TABLES.forEach(t -> assertThat(count(t)).as(t).isZero()); }
    private void assertCoherent(AttemptStartService.Result result, int size) {
        tx.executeWithoutResult(s -> {
            var tuple = sql.queryForMap("""
                    SELECT BIN_TO_UUID(t.attempt_id) attempt_id, BIN_TO_UUID(t.form_id) form_id,
                           BIN_TO_UUID(f.quiz_revision_id) form_revision, BIN_TO_UUID(p.quiz_revision_id) policy_revision,
                           l.execution_state, l.answer_collection_state, l.row_version, t.last_sequence,
                           BIN_TO_UUID(u.user_id) user_id
                    FROM attempt_trace_stream t JOIN attempt_form f ON f.id=t.form_id
                    JOIN attempt_policy_snapshot p ON p.id=t.policy_snapshot_id
                    JOIN attempt_lifecycle_state l ON l.attempt_id=t.attempt_id
                    JOIN attempt_participant_subject u ON u.attempt_id=t.attempt_id
                    WHERE t.attempt_id=UUID_TO_BIN(?)
                    """, result.attemptId().toString());
            assertThat(tuple).containsEntry("attempt_id", result.attemptId().toString()).containsEntry("form_id", result.formId().toString())
                    .containsEntry("form_revision", result.quizRevisionId().toString()).containsEntry("policy_revision", result.quizRevisionId().toString())
                    .containsEntry("execution_state", "IN_PROGRESS").containsEntry("answer_collection_state", "NOT_STARTED")
                    .containsEntry("row_version", 1L).containsEntry("last_sequence", 2L);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_form_item WHERE form_id=UUID_TO_BIN(?)", Integer.class, result.formId().toString())).isEqualTo(size);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_command_receipt WHERE attempt_id=UUID_TO_BIN(?) AND status='COMMITTED'", Integer.class, result.attemptId().toString())).isEqualTo(1);
            assertThat(sql.queryForList("SELECT event_type FROM attempt_trace_event WHERE attempt_id=UUID_TO_BIN(?) ORDER BY sequence_number", String.class, result.attemptId().toString()))
                    .containsExactly("FORM_CREATED", "ATTEMPT_STARTED");
        });
        assertThat(count("attempt_lifecycle_state")).isEqualTo(1);
        assertThat(count("attempt_form")).isEqualTo(1);
        assertThat(count("attempts")).isZero();
    }
}
