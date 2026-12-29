package uk.gegc.quizmaker.features.attempt.access;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.attempt.api.GuestAttemptAccessHttp;
import uk.gegc.quizmaker.features.attempt.api.GuestCapabilityExchangeController;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService;
import uk.gegc.quizmaker.features.attempt.application.AuthenticatedSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityService;
import uk.gegc.quizmaker.features.attempt.application.GuestCredentialTransport;
import uk.gegc.quizmaker.features.attempt.application.GuestCredentialTransport.Presentation;
import uk.gegc.quizmaker.features.attempt.application.LegacyGuestPracticeLink;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptAccessServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptSubjectServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.GuestAttemptSubjectServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.GuestCapabilityServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.ParticipantSubjectResolverImpl;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.*;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcAttemptAccessRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcAttemptSubjectRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcGuestCapabilityRepository;
import uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService;
import uk.gegc.quizmaker.features.result.application.impl.ResultDisclosureServiceImpl;
import uk.gegc.quizmaker.features.result.domain.model.disclosure.ResultDisclosure;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static uk.gegc.quizmaker.features.attempt.application.AttemptAccessService.GuestOperation.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential.Kind.ACCESS;
import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential.Kind.ENTRY;

@Tag("db-serial")
class GuestAttemptAccessMySqlIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00Z");
    private static final LocalDateTime AT = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    private static final String POLICY_HASH = "0".repeat(64);
    private static final String HEADER = GuestCapabilityExchangeController.ACCESS_HEADER;
    private static final String COOKIE = "__Secure-test-guest-attempt";
    private static final String SCHEMA = "quizmaker_626_" + UUID.randomUUID().toString().replace("-", "");
    private static JdbcTemplate admin;
    private static JdbcTemplate sql;
    private static DataSourceTransactionManager manager;
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final AtomicReference<Instant> time = new AtomicReference<>(NOW);

    @BeforeAll static void database() {
        String port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        if (!port.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid local test port");
        String base = "jdbc:mysql://127.0.0.1:" + port + "/";
        String options = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectTimeout=5000&socketTimeout=30000";
        String user = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
        String password = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
        admin = new JdbcTemplate(new DriverManagerDataSource(base + options, user, password));
        admin.execute("CREATE DATABASE " + SCHEMA + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        var source = new DriverManagerDataSource(base + SCHEMA + options, user, password);
        Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate();
        sql = new JdbcTemplate(source);
        manager = new DataSourceTransactionManager(source);
        sql.execute("CREATE TABLE guest_access_test_effect (attempt_id BINARY(16) PRIMARY KEY)");
    }

    @AfterAll static void cleanup() {
        if (admin != null) admin.execute("DROP DATABASE IF EXISTS " + SCHEMA);
    }

    @AfterEach void closeMetrics() {
        SecurityContextHolder.clearContext();
        metrics.close();
    }

    private final Clock clock = new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        @Override public Instant instant() { return time.get(); }
    };

    private GuestCapabilityServiceImpl capabilities() {
        return capabilities(new JdbcGuestCapabilityRepository(sql));
    }

    private GuestCapabilityServiceImpl capabilities(JdbcGuestCapabilityRepository repository) {
        return new GuestCapabilityServiceImpl(repository, mock(LegacyGuestPracticeLink.class), clock, manager, metrics);
    }

    private AttemptAccessService access() {
        return access(capabilities());
    }

    private AttemptAccessService access(GuestCapabilityService capabilities) {
        var subjects = new JdbcAttemptSubjectRepository(new NamedParameterJdbcTemplate(sql));
        var authenticated = mock(AuthenticatedSubjectResolver.class, invocation -> {
            throw new AssertionError("Guest operations must not enter signed-in resolution");
        });
        var participants = new ParticipantSubjectResolverImpl(capabilities,
                new AttemptSubjectServiceImpl(subjects, manager, metrics), authenticated, manager, metrics);
        return new AttemptAccessServiceImpl(authenticated, new JdbcAttemptAccessRepository(new NamedParameterJdbcTemplate(sql)),
                mock(QuizPracticeSourceService.class), manager, metrics, List.of(), Optional.of(participants));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void mvcResolvesOnlyTheBoundGuestAndOperationWithNoCache(boolean exam) throws Exception {
        var owner = attempt(exam);
        var other = attempt(exam);
        var access = access();
        var mvc = MockMvcBuilders.standaloneSetup(new OperationFixture(new GuestAttemptAccessHttp(access))).build();
        var valid = owner.execute().credential().valueForTransport();
        var view = "/fixture/attempts/" + owner.id();
        mvc.perform(get(view).header(HEADER, valid))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(post(view).cookie(new Cookie(COOKIE, valid)))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        assertThat(effect(owner)).isOne();

        assertDenied(mvc.perform(get("/fixture/attempts/" + other.id()).header(HEADER, valid)));
        assertDenied(mvc.perform(get("/fixture/attempts/" + UUID.randomUUID()).header(HEADER, valid)));
        assertDenied(mvc.perform(get(view).header(HEADER, owner.startCredential().valueForTransport())));
        assertDenied(mvc.perform(get(view).header(HEADER, valid, valid)));
        assertDenied(mvc.perform(get(view).header(HEADER, valid).cookie(new Cookie(COOKIE, valid))));
        assertDenied(mvc.perform(get(view).cookie(new Cookie(COOKIE, valid), new Cookie(COOKIE, valid))));
        assertDenied(mvc.perform(get(view).header(HEADER, valid).header("Authorization", "Bearer test-value")));
        assertDenied(mvc.perform(get(view)));
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated("fixture-user", null, List.of()));
        assertDenied(mvc.perform(get(view).header(HEADER, valid)));
        SecurityContextHolder.clearContext();

        var wrongSubject = grant(other.start(), owner.execute().grant().target().id(), Scope.EXECUTE);
        // Two guests exchanged the same shared invitation and are bound to the same publication.
        var sibling = admitFromSharedInvitation(owner.start().target().resource(), owner.entryCredential());
        var wrongGuest = grant(sibling, owner.id(), Scope.EXECUTE);
        assertThat(wrongGuest.grant().entryId()).isEqualTo(owner.execute().grant().entryId());
        assertThat(wrongGuest.grant().target()).isEqualTo(owner.execute().grant().target());
        assertThat(wrongGuest.grant().subject()).isNotEqualTo(owner.execute().grant().subject());
        assertDenied(mvc.perform(get(view).header(HEADER, wrongSubject.credential().valueForTransport())));
        assertDenied(mvc.perform(get(view).header(HEADER, wrongGuest.credential().valueForTransport())));
        var unknown = UUID.randomUUID();
        var unbound = grant(owner.start(), unknown, Scope.EXECUTE);
        assertDenied(mvc.perform(get("/fixture/attempts/" + unknown).header(HEADER, unbound.credential().valueForTransport())));

        capabilities().revokeEntry(owner.start().target().resource(), owner.entry().id());
        mvc.perform(get(view).header(HEADER, valid).header("If-None-Match", "\"old\""))
                .andExpect(status().isOk()).andExpect(header().doesNotExist("ETag"));
        time.set(owner.execute().grant().expiresAt());
        assertDenied(mvc.perform(get(view).header(HEADER, valid).header("If-None-Match", "\"old\"")));
    }

    @Test void resultAndReviewAreIndependentAndStillRequireReleaseEvidence() {
        var attempt = attempt(true);
        var result = submitAndScore(attempt);
        var scores = grant(attempt.start(), result, Scope.RESULT);
        var review = grant(attempt.start(), result, Scope.REVIEW);
        var access = access();

        deny(() -> access.withGuestAccess(attempt.id(), RESULT, attempt.execute().transport(), GuestAttemptAccessMySqlIntegrationTest::unexpected));
        deny(() -> access.withGuestAccess(attempt.id(), REVIEW, scores.transport(), GuestAttemptAccessMySqlIntegrationTest::unexpected));
        deny(() -> access.withGuestAccess(attempt.id(), RESULT, review.transport(), GuestAttemptAccessMySqlIntegrationTest::unexpected));
        var wrongResult = grant(attempt.start(), submitAndScore(attempt(true)), Scope.RESULT);
        deny(() -> access.withGuestAccess(attempt.id(), RESULT, wrongResult.transport(), GuestAttemptAccessMySqlIntegrationTest::unexpected));

        var hidden = access.withGuestAccess(attempt.id(), RESULT, scores.transport(), authority ->
                disclosure(authority, ResultDisclosure.ReleaseState.PENDING));
        assertThat(hidden.allows(ResultDisclosure.Category.TOTAL_SCORE)).isFalse();
        var published = access.withGuestAccess(attempt.id(), RESULT, scores.transport(), authority ->
                disclosure(authority, ResultDisclosure.ReleaseState.RELEASED));
        assertThat(published.allows(ResultDisclosure.Category.TOTAL_SCORE)).isTrue();
        assertThat(published.allows(ResultDisclosure.Category.CORRECT_ANSWER)).isFalse();
        var reviewed = access.withGuestAccess(attempt.id(), REVIEW, review.transport(), authority ->
                disclosure(authority, ResultDisclosure.ReleaseState.RELEASED));
        assertThat(reviewed.allows(ResultDisclosure.Category.REVIEW)).isFalse();

        capabilities().revokeAccess(scores.grant().target(), scores.grant().id());
        deny(() -> access.withGuestAccess(attempt.id(), RESULT, scores.transport(), GuestAttemptAccessMySqlIntegrationTest::unexpected));
        var authorizedReview = access.withGuestAccess(attempt.id(), REVIEW, review.transport(), authority -> authority.guest().target());
        assertThat(authorizedReview).isEqualTo(review.grant().target());
    }

    @Test void authorizationJoinsTheOwnerTransactionAndRejectsIncompatibleContexts() {
        var attempt = attempt(false);
        var access = access();
        var tx = AttemptTransactions.readCommitted(manager);
        tx.executeWithoutResult(status -> {
            access.withGuestAccess(attempt.id(), ANSWER, attempt.execute().transport(), GuestAttemptAccessMySqlIntegrationTest::writeEffect);
            assertThat(effect(attempt)).isOne();
            status.setRollbackOnly();
        });
        assertThat(effect(attempt)).isZero();
        assertThat(firstUse(attempt.execute().grant())).isNull();
        var failure = new IllegalStateException("synthetic failure after protected write");
        assertThatThrownBy(() -> access.withGuestAccess(attempt.id(), ANSWER, attempt.execute().transport(), authority -> {
            assertThat(writeEffect(authority)).isOne();
            throw failure;
        })).isSameAs(failure);
        assertThat(effect(attempt)).isZero();
        assertThat(firstUse(attempt.execute().grant())).isNull();

        tx.setReadOnly(true);
        assertThatThrownBy(() -> tx.execute(status -> access.withGuestAccess(attempt.id(), VIEW,
                attempt.execute().transport(), GuestAttemptAccessMySqlIntegrationTest::unexpected)))
                .isInstanceOfSatisfying(AttemptTransactionException.class,
                        rejected -> assertThat(rejected.reason()).isEqualTo(AttemptTransactionException.Reason.READ_ONLY));
        var committed = access.withGuestAccess(attempt.id(), ANSWER, attempt.execute().transport(),
                GuestAttemptAccessMySqlIntegrationTest::writeEffect);
        assertThat(committed).isOne();
        assertThat(firstUse(attempt.execute().grant())).isEqualTo(AT);
    }

    @Test void emergencyCancellationDeniesAnswerIndependentlyOfTheLiveGrant() {
        var attempt = attempt(true);
        sql.update("""
                UPDATE attempt_lifecycle_state
                SET row_version=2, execution_state='CANCELLED', answer_collection_state='COMPLETE'
                WHERE attempt_id=UUID_TO_BIN(?)
                """, attempt.id().toString());
        var access = access();
        deny(() -> access.withGuestAccess(attempt.id(), ANSWER, attempt.execute().transport(),
                GuestAttemptAccessMySqlIntegrationTest::unexpected));
        assertThat(firstUse(attempt.execute().grant())).isNull();
        assertThat(effect(attempt)).isZero();
        var state = access.withGuestAccess(attempt.id(), VIEW, attempt.execute().transport(),
                authority -> authority.lifecycle().state().execution());
        assertThat(state.name()).isEqualTo("CANCELLED");
    }

    @ParameterizedTest
    @EnumSource(ContendedRow.class)
    void answerTimeoutReturnsBusyForEitherLockedRow(ContendedRow row) throws Exception {
        var attempt = attempt(false);
        var grant = attempt.execute();
        var access = access();
        var fixture = new OperationFixture(new GuestAttemptAccessHttp(access));
        var mvc = MockMvcBuilders.standaloneSetup(fixture).build();
        var path = "/fixture/attempts/" + attempt.id();
        var credential = grant.credential().valueForTransport();
        var tx = AttemptTransactions.readCommitted(manager);
        var pool = Executors.newSingleThreadExecutor();
        try {
            tx.executeWithoutResult(holder -> {
                if (row == ContendedRow.CAPABILITY) {
                    access.withGuestAccess(attempt.id(), VIEW, grant.transport(), authorized -> null);
                } else {
                    sql.queryForObject("""
                            SELECT row_version FROM attempt_lifecycle_state
                            WHERE attempt_id=UUID_TO_BIN(?) FOR UPDATE
                            """, Long.class, attempt.id().toString());
                }
                holder.setRollbackOnly();
                var waiting = pool.submit(() -> tx.executeWithoutResult(contender -> {
                    contender.setRollbackOnly();
                    sql.execute("SET SESSION innodb_lock_wait_timeout=4");
                    try {
                        mvc.perform(post(path).header(HEADER, credential))
                                .andExpect(status().isConflict())
                                .andExpect(header().string("Cache-Control", "no-store"))
                                .andExpect(jsonPath("$.code").value("GUEST_ATTEMPT_BUSY"));
                    } catch (Exception failure) {
                        throw new AssertionError(failure);
                    }
                }));
                awaitRowWait(waiting, row.table);
                try {
                    waiting.get(10, SECONDS);
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
            });
        } finally {
            pool.shutdownNow();
        }
        assertThat(fixture.answerCalls.get()).isZero();
        assertThat(effect(attempt)).isZero();
        assertThat(firstUse(grant.grant())).isNull();
        mvc.perform(post(path).header(HEADER, credential)).andExpect(status().isOk());
        assertThat(fixture.answerCalls.get()).isOne();
        assertThat(effect(attempt)).isOne();
    }

    @ParameterizedTest
    @CsvSource({"1213,RETRYABLE", "2006,UNAVAILABLE"})
    void capabilityStorageFailuresKeepOnlyTheirSafeCategory(int errorCode, AttemptAccessException.Reason expected) {
        var attempt = attempt(false);
        var grant = attempt.execute();
        var repository = spy(new JdbcGuestCapabilityRepository(sql));
        var databaseFailure = new DataAccessResourceFailureException("synthetic diagnostic",
                new SQLException("synthetic driver diagnostic", "HY000", errorCode));
        doThrow(SafeDataAccess.sanitize(databaseFailure)).when(repository).lockAccess(grant.grant().id());

        var access = access(capabilities(repository));
        assertThatThrownBy(() -> access.withGuestAccess(attempt.id(), ANSWER, grant.transport(),
                GuestAttemptAccessMySqlIntegrationTest::unexpected))
                .isInstanceOfSatisfying(AttemptAccessException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(expected))
                .hasNoCause().hasMessageNotContaining("diagnostic");
        verify(repository).lockAccess(grant.grant().id());
        assertThat(firstUse(grant.grant())).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void revocationAndCommandSerializeThroughTheOwningCommit(boolean useFirst) throws Exception {
        var attempt = attempt(false);
        var independent = attempt(false);
        var access = access();
        var winner = attempt.execute();
        Runnable use = () -> access.withGuestAccess(attempt.id(), ANSWER, winner.transport(),
                GuestAttemptAccessMySqlIntegrationTest::writeEffect);
        Runnable revoke = () -> capabilities().revokeAccess(winner.grant().target(), winner.grant().id());
        var pool = Executors.newFixedThreadPool(2);
        var tx = AttemptTransactions.readCommitted(manager);
        try {
            var contender = tx.execute(status -> {
                if (useFirst) use.run(); else revoke.run();
                var waiting = pool.submit(useFirst ? revoke : () -> deny(use));
                awaitRowWait(waiting, ContendedRow.CAPABILITY.table);
                var unrelated = pool.submit(() -> access.withGuestAccess(independent.id(), ANSWER,
                        independent.execute().transport(), GuestAttemptAccessMySqlIntegrationTest::writeEffect));
                try {
                    assertThat(unrelated.get(10, SECONDS)).isOne();
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
                return waiting;
            });
            contender.get(10, SECONDS);
            assertThat(effect(attempt)).isEqualTo(useFirst ? 1 : 0);
            deny(() -> access.withGuestAccess(attempt.id(), VIEW, winner.transport(), GuestAttemptAccessMySqlIntegrationTest::unexpected));
        } finally {
            pool.shutdownNow();
        }
    }

    private BoundAttempt attempt(boolean exam) {
        var id = UUID.randomUUID();
        var revision = UUID.randomUUID();
        var quiz = UUID.randomUUID();
        var owner = UUID.randomUUID();
        var policy = UUID.randomUUID();
        var form = UUID.randomUUID();
        var preset = exam ? "FORMAL_EXAM" : "FREE_PRACTICE";
        var resource = exam ? new Resource(Family.EXAM, UUID.randomUUID(), UUID.randomUUID())
                : new Resource(Family.PRACTICE, quiz, revision);
        var capability = capabilities();
        var entryCredential = GuestCredential.generate(ENTRY);
        var expiry = NOW.plusSeconds(600);
        var entry = capability.issueEntry(resource, exam ? EntryMode.EXAM_SHARED : EntryMode.PRACTICE_SHARED,
                expiry, expiry, entryCredential);
        var startCredential = GuestCredential.generate(ACCESS);
        var start = capability.exchange(resource, entryCredential, UUID.randomUUID(), startCredential);
        var subjects = new JdbcAttemptSubjectRepository(new NamedParameterJdbcTemplate(sql));
        var binder = new GuestAttemptSubjectServiceImpl(capability, subjects, manager, metrics);
        AttemptTransactions.readCommitted(manager).executeWithoutResult(status -> {
            sql.update("""
                    INSERT INTO quiz_revisions(id,quiz_id,owner_id,schema_version,title,created_at)
                    VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),1,'Access fixture',?)
                    """, revision.toString(), quiz.toString(), owner.toString(), AT);
            if (exam) publishedExam(resource, owner, revision);
            binder.bindOrReplay(id, resource, transport(startCredential));
            sql.update("""
                    INSERT INTO attempt_form(id,schema_version,quiz_revision_id,item_count)
                    VALUES(UUID_TO_BIN(?),1,UUID_TO_BIN(?),0)
                    """, form.toString(), revision.toString());
            sql.update("""
                    INSERT INTO attempt_policy_snapshot(id,schema_version,quiz_revision_id,resolver_version,canonical_version,
                        hash_algorithm,policy_hash,canonical_json)
                    VALUES(UUID_TO_BIN(?),1,UUID_TO_BIN(?),1,1,'SHA-256',?,?)
                    """, policy.toString(), revision.toString(), POLICY_HASH,
                    "{\"preset\":{\"id\":\"" + preset + "\",\"version\":1}}");
            sql.update("""
                    INSERT INTO attempt_lifecycle_state(attempt_id,lifecycle_version,row_version,execution_state,
                        answer_collection_state,created_at,updated_at,started_at,activity_kind)
                    VALUES(UUID_TO_BIN(?),1,1,'IN_PROGRESS','NOT_STARTED',?,?,?,'GRADED')
                    """, id.toString(), AT, AT, AT);
            sql.update("""
                    INSERT INTO attempt_trace_stream(attempt_id,schema_version,policy_snapshot_id,form_id,last_sequence)
                    VALUES(UUID_TO_BIN(?),1,UUID_TO_BIN(?),UUID_TO_BIN(?),2)
                    """, id.toString(), policy.toString(), form.toString());
        });
        return new BoundAttempt(id, revision, policy, form, entry, entryCredential, start, startCredential,
                grant(start, id, Scope.EXECUTE));
    }

    private static void publishedExam(Resource resource, UUID owner, UUID revision) {
        sql.update("INSERT INTO assignments(id,created_at) VALUES(UUID_TO_BIN(?),?)", resource.id().toString(), AT);
        sql.update("""
                INSERT INTO assignment_versions(id,assignment_id,version,schema_version,status,owner_id,scope_kind,
                    quiz_revision_id,content_schema_version,policy_schema_version,preset_id,preset_version,
                    audience_schema_version,audience_kind,audience_source_version_id,audience_members,closes_at,
                    guest_access,guest_display_name,guest_email,recorded_at,formal_exam)
                VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?),1,1,'PUBLISHED',UUID_TO_BIN(?),'PERSONAL',
                    UUID_TO_BIN(?),1,1,'FORMAL_EXAM',1,1,'ROSTER',UUID_TO_BIN(UUID()),JSON_ARRAY(),?,
                    false,'NONE','NONE',?,?)
                """, resource.publication().toString(), resource.id().toString(), owner.toString(),
                revision.toString(), AT.plusHours(1), AT, """
                {"attemptLimit":1,"cooldownSeconds":0,"examTimeZone":"UTC",
                 "release":{"configurationId":"synthetic","publicationVersion":1,"source":"fixture","rule":{}}}
                """);
    }

    private static UUID submitAndScore(BoundAttempt attempt) {
        var submission = UUID.randomUUID();
        var result = UUID.randomUUID();
        AttemptTransactions.readCommitted(manager).executeWithoutResult(status -> {
            sql.update("""
                    UPDATE attempt_lifecycle_state SET row_version=2, execution_state='SUBMITTED',
                        answer_collection_state='COMPLETE', submitted_at=?
                    WHERE attempt_id=UUID_TO_BIN(?)
                    """, AT, attempt.id().toString());
            sql.update("""
                    INSERT INTO attempt_submission(id,schema_version,attempt_id,form_id,policy_snapshot_id,quiz_revision_id,
                        command_id,state_version,accepted_count,unanswered_count,submitted_at)
                    VALUES(UUID_TO_BIN(?),1,UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),
                        UUID_TO_BIN(UUID()),2,1,0,?)
                    """, submission.toString(), attempt.id().toString(), attempt.form().toString(),
                    attempt.policy().toString(), attempt.revision().toString(), AT);
            sql.update("""
                    INSERT INTO attempt_automatic_result(id,schema_version,scoring_contract,submission_id,attempt_id,
                        form_id,policy_snapshot_id,quiz_revision_id,policy_hash,earned_points,possible_points,basis_points,
                        pass_threshold,passed,created_at)
                    VALUES(UUID_TO_BIN(?),1,'binary-result/v1',UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),
                        UUID_TO_BIN(?),UUID_TO_BIN(?),?,1,1,10000,7000,true,?)
                    """, result.toString(), submission.toString(), attempt.id().toString(), attempt.form().toString(),
                    attempt.policy().toString(), attempt.revision().toString(), POLICY_HASH, AT);
        });
        return result;
    }

    private static GuestCredentialTransport transport(GuestCredential credential) {
        return () -> new Presentation(null, credential.valueForTransport(), false);
    }

    private ScopedGrant grant(Grant start, UUID target, Scope scope) {
        var credential = GuestCredential.generate(ACCESS);
        var grant = capabilities().issueAccess(start.id(), start.subject(),
                new Target(start.target().resource(), scope, target), NOW.plusSeconds(900), credential);
        return new ScopedGrant(grant, credential);
    }

    private Grant admitFromSharedInvitation(Resource resource, GuestCredential invitation) {
        var access = GuestCredential.generate(ACCESS);
        var grant = capabilities().exchange(resource, invitation, UUID.randomUUID(), access);
        return capabilities().withAccess(grant.target(), transport(access), admitted -> admitted);
    }

    private ResultDisclosure.Decisions disclosure(AttemptAccessService.GuestAccess authority,
                                                  ResultDisclosure.ReleaseState release) {
        var binding = new ResultDisclosure.Binding(authority.attemptId(), authority.formId(),
                authority.policySnapshotId(), authority.quizRevisionId(), POLICY_HASH);
        var result = authority.guest().target().id();
        var participant = authority.guest().subject().id();
        return new ResultDisclosureServiceImpl(metrics).evaluate(new ResultDisclosure.Context(1,
                new ResultDisclosure.Audience(ResultDisclosure.Access.VERIFIED, authority.attemptId(), participant, participant),
                ResultDisclosure.Policy.formalDefault(binding),
                new ResultDisclosure.AttemptFacts(binding, authority.lifecycle().state()),
                new ResultDisclosure.ResultFacts(1, binding, result, ResultDisclosure.ResultState.FINAL),
                new ResultDisclosure.ReleaseFacts(1, binding, result, release),
                ResultDisclosure.ReviewAccess.WITHHELD, Set.of(ResultDisclosure.Category.values())));
    }

    private static int writeEffect(AttemptAccessService.GuestAccess access) {
        return sql.update("INSERT INTO guest_access_test_effect VALUES(UUID_TO_BIN(?))", access.attemptId().toString());
    }

    private static int effect(BoundAttempt attempt) {
        return sql.queryForObject("SELECT COUNT(*) FROM guest_access_test_effect WHERE attempt_id=UUID_TO_BIN(?)",
                Integer.class, attempt.id().toString());
    }

    private static LocalDateTime firstUse(Grant grant) {
        return sql.queryForObject("SELECT first_used_at FROM guest_access_capabilities WHERE id=UUID_TO_BIN(?)",
                LocalDateTime.class, grant.id().toString());
    }

    private static void deny(Runnable operation) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(AttemptAccessException.class,
                failure -> assertThat(failure.reason()).isEqualTo(AttemptAccessException.Reason.DENIED)).hasNoCause();
    }

    private static Object unexpected(AttemptAccessService.GuestAccess authority) {
        throw new AssertionError("Unauthorized operation reached its work");
    }

    private static void assertDenied(ResultActions response) throws Exception {
        response.andExpect(status().isNotFound()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.code").value("GUEST_ATTEMPT_UNAVAILABLE"))
                .andExpect(jsonPath("$.detail").value("Guest attempt operation could not be completed"));
    }

    private static void awaitRowWait(Future<?> waiter, String table) {
        var deadline = System.nanoTime() + SECONDS.toNanos(10);
        do {
            assertThat(waiter).isNotDone();
            var waiting = admin.queryForObject("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    WHERE l.OBJECT_SCHEMA=? AND l.OBJECT_NAME=?
                    """, Integer.class, SCHEMA, table);
            if (waiting != null && waiting > 0) return;
            try {
                Thread.sleep(20);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
        } while (System.nanoTime() < deadline);
        fail("Expected a row lock wait in " + table);
    }

    private enum ContendedRow {
        CAPABILITY("guest_access_capabilities"), LIFECYCLE("attempt_lifecycle_state");

        private final String table;

        ContendedRow(String table) { this.table = table; }
    }

    private record BoundAttempt(UUID id, UUID revision, UUID policy, UUID form, Entry entry,
                                GuestCredential entryCredential, Grant start,
                                GuestCredential startCredential, ScopedGrant execute) { }

    private record ScopedGrant(Grant grant, GuestCredential credential) {
        GuestCredentialTransport transport() { return GuestAttemptAccessMySqlIntegrationTest.transport(credential); }
    }

    @TestComponent
    @RestController
    static class OperationFixture {
        private final GuestAttemptAccessHttp adapter;
        private final AtomicInteger answerCalls = new AtomicInteger();
        OperationFixture(GuestAttemptAccessHttp adapter) { this.adapter = adapter; }

        @GetMapping("/fixture/attempts/{attemptId}")
        ResponseEntity<?> view(@PathVariable UUID attemptId, HttpServletRequest request) {
            return adapter.execute(request, COOKIE, attemptId, VIEW, access -> Map.of("allowed", true));
        }

        @PostMapping("/fixture/attempts/{attemptId}")
        ResponseEntity<?> answer(@PathVariable UUID attemptId, HttpServletRequest request) {
            return adapter.execute(request, COOKIE, attemptId, ANSWER, access -> {
                answerCalls.incrementAndGet();
                return writeEffect(access);
            });
        }
    }
}
