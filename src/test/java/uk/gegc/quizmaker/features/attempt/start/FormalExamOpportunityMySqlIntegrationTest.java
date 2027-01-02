package uk.gegc.quizmaker.features.attempt.start;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy;
import uk.gegc.quizmaker.features.attempt.api.FormalExamOpportunityController;
import uk.gegc.quizmaker.features.attempt.api.FormalExamStartController;
import uk.gegc.quizmaker.features.attempt.api.PublicPracticeStartErrorHandler;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.repository.FormalExamOpportunityRepository.Closure;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.*;

/** Formal starts, retake eligibility, disclosure and finalization use fresh exams. */
class FormalExamOpportunityMySqlIntegrationTest extends AttemptStartFixture {
    @BeforeEach void prepareQuiz() { createOwnerAndQuiz(); }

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
            gradeSubmission(submission);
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
        var predecessor = gradeSubmission(submitAnswers(first, 16, true));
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

    private List<UUID> sourceOccurrences(UUID formId) {
        return tx.execute(status -> formRepository.findByIds(ownerId, List.of(formId)).get(0).items()
                .stream().map(FixedForm.Item::sourceItemId).toList());
    }
}
