package uk.gegc.quizmaker.features.attempt.access;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.attempt.api.GuestAttemptAccessHttp;
import uk.gegc.quizmaker.features.attempt.api.GuestCapabilityExchangeController;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService;
import uk.gegc.quizmaker.features.attempt.application.AuthenticatedSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityExchange;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityService;
import uk.gegc.quizmaker.features.attempt.application.GuestCredentialTransport.Presentation;
import uk.gegc.quizmaker.features.attempt.application.GuestCredentialTransport;
import uk.gegc.quizmaker.features.attempt.application.GuestRestoreControl;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionAuthority.Control;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionAuthority.Protection;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionService.Command;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionService.Kind;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionService.Outcome;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionService;
import uk.gegc.quizmaker.features.attempt.application.LegacyGuestPracticeLink;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptAccessServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptSubjectServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.GuestAttemptSubjectServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.GuestCapabilityExchangeImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.GuestCapabilityServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.GuestRecoveryGuard;
import uk.gegc.quizmaker.features.attempt.application.impl.GuestRetentionServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.ParticipantSubjectResolverImpl;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.application.impl.ExecutionAuditServiceImpl;
import uk.gegc.quizmaker.features.attempt.audit.infra.JdbcExecutionAuditRepository;
import uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.*;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectException;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptSubjectRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcAttemptAccessRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcAttemptSubjectRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcGuestCapabilityRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcGuestRetentionRepository;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.features.auth.infra.ratelimit.MySqlAuthRateLimitStore;
import uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService;
import uk.gegc.quizmaker.features.result.application.impl.ResultDisclosureServiceImpl;
import uk.gegc.quizmaker.features.result.domain.model.disclosure.ResultDisclosure;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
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
        sql.execute("CREATE TABLE test_guest_scope (publication_id BINARY(16) PRIMARY KEY)");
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

    private GuestRetentionFixture installation(Resource... resources) {
        for (Resource resource : resources) {
            sql.update("INSERT INTO test_guest_scope VALUES(UUID_TO_BIN(?))", resource.publication().toString());
        }
        return new GuestRetentionFixture(sql, clock, UUID.randomUUID());
    }

    private GuestRecoveryGuard guard(GuestRetentionFixture installation) {
        return new GuestRecoveryGuard(new JdbcGuestRetentionRepository(sql),
                List.of(installation), List.of(installation), true, false);
    }

    private GuestCapabilityService managed(GuestRetentionFixture installation) {
        return new GuestCapabilityServiceImpl(new JdbcGuestCapabilityRepository(sql),
                mock(LegacyGuestPracticeLink.class), clock, manager, metrics, guard(installation));
    }

    private GuestRetentionService retention(GuestRetentionFixture installation) {
        var audit = new ExecutionAuditServiceImpl(new JdbcExecutionAuditRepository(sql), manager, clock);
        return retention(installation, audit);
    }

    private GuestRetentionService retention(GuestRetentionFixture installation, ExecutionAuditService audit) {
        return new GuestRetentionServiceImpl(new JdbcGuestRetentionRepository(sql),
                List.of(installation), List.of(installation), guard(installation), audit, clock, metrics, manager);
    }

    private GuestCapabilityExchange exchange(GuestRetentionFixture installation) {
        var capabilities = managed(installation);
        var resolver = new ParticipantSubjectResolverImpl(capabilities,
                new AttemptSubjectServiceImpl(new JdbcAttemptSubjectRepository(new NamedParameterJdbcTemplate(sql)),
                        manager, metrics, guard(installation)), mock(AuthenticatedSubjectResolver.class), manager, metrics);
        var settings = new AuthRateLimitProperties();
        settings.setKeySecret("fixture".repeat(8));
        return new GuestCapabilityExchangeImpl(capabilities, resolver, new MySqlAuthRateLimitStore(
                sql, new ObjectMapper(), manager, settings, clock), settings, manager, metrics);
    }

    private static GuestCapabilityExchange.Command exchangeFor(BoundAttempt attempt) {
        return new GuestCapabilityExchange.Command(attempt.entry().resource(), attempt.entryCredential().valueForTransport(),
                UUID.randomUUID(), GuestCapabilityExchange.Transport.WEB, "192.0.2.1", false);
    }

    private static int count(String table) {
        return sql.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private static void unavailable(Runnable operation) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(GuestAccessException.class,
                failure -> assertThat(failure.reason()).isEqualTo(GuestAccessException.Reason.UNAVAILABLE)).hasNoCause();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void retentionUsesTwoExactCutoffsAndNeverReopensAnAttemptSlot(boolean exam) {
        var owner = attempt(exam);
        var result = submitAndScore(owner);
        var resource = owner.entry().resource();
        var installation = installation(resource);
        var scope = installation.scope(resource);
        var service = retention(installation);
        var revoked = NOW.plusSeconds(300);
        time.set(revoked);
        managed(installation).revokeAccess(owner.execute().grant().target(), owner.execute().grant().id());
        var deadline = owner.entry().expiresAt().plus(Duration.ofDays(30));
        time.set(deadline.minusNanos(1000));
        assertThat(service.preview(scope, Kind.BINDING, null, 10).eligible()).isEmpty();
        time.set(deadline);
        var target = service.preview(scope, Kind.BINDING, null, 10).eligible().get(0);
        var command = new Command(UUID.randomUUID(), scope, target);
        var effect = service.remove(command);
        assertThat(effect.outcome()).isEqualTo(Outcome.APPLIED);
        assertThat(effect.removedAt()).isEqualTo(deadline);
        assertThat(effect.backupDeadline()).isEqualTo(deadline.plus(Duration.ofDays(30)));
        assertThat(effect.backup()).isEqualTo(GuestRetentionService.Backup.PENDING);
        time.set(deadline.plusNanos(1000));
        assertThat(service.remove(command)).isEqualTo(effect);
        assertThat(service.preview(scope, Kind.BINDING, null, 10).eligible()).isEmpty();
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_participant_subject s JOIN attempt_automatic_result r ON r.attempt_id=s.attempt_id
                WHERE r.id=UUID_TO_BIN(?) AND s.subject_type='RETIRED_GUEST' AND s.guest_subject_id IS NULL
                    AND s.guest_entry_id IS NULL AND s.user_id IS NULL AND r.basis_points=10000
                """, Integer.class, result.toString())).isOne();
        assertThatThrownBy(() -> managed(installation).resolve(owner.start().target(), transport(owner.startCredential())))
                .isInstanceOf(GuestAccessException.class);
        var nextAccess = service.preview(scope, Kind.ACCESS, null, 10).eligible();
        assertThat(nextAccess).hasSize(1);
        assertThat(service.remove(new Command(command.id(), scope, nextAccess.get(0))).outcome()).isEqualTo(Outcome.CONFLICT);
        assertThat(service.remove(new Command(UUID.randomUUID(), scope, nextAccess.get(0))).outcome()).isEqualTo(Outcome.APPLIED);
        var entry = service.preview(scope, Kind.ENTRY, null, 10).eligible().get(0);
        assertThat(service.remove(new Command(UUID.randomUUID(), scope, entry)).outcome()).isEqualTo(Outcome.APPLIED);
        unavailable(() -> managed(installation).issueEntry(resource, owner.entry().mode(),
                deadline.plusSeconds(100), deadline.plusSeconds(100), owner.entryCredential()));
        var fresh = GuestCredential.generate(ENTRY);
        managed(installation).issueEntry(resource, owner.entry().mode(), deadline.plusSeconds(100), deadline.plusSeconds(100), fresh);
        var freshAccess = GuestCredential.generate(ACCESS);
        var first = managed(installation).exchange(resource, fresh, UUID.randomUUID(), freshAccess);
        var bind = new GuestAttemptSubjectServiceImpl(managed(installation),
                new JdbcAttemptSubjectRepository(new NamedParameterJdbcTemplate(sql)), manager, metrics);
        assertThatThrownBy(() -> AttemptTransactions.readCommitted(manager).executeWithoutResult(status ->
                bind.bindOrReplay(owner.id(), resource, transport(freshAccess))))
                .isInstanceOf(AttemptSubjectException.class);
        assertThat(firstUse(first)).isNull();

        assertThat(service.preview(scope, Kind.SECURITY, null, 50).eligible()).isEmpty();
        time.set(revoked.plus(Duration.ofDays(90)).minusNanos(1000));
        assertThat(service.preview(scope, Kind.SECURITY, null, 50).eligible()).hasSize(4);
        time.set(revoked.plus(Duration.ofDays(90)));
        var security = service.preview(scope, Kind.SECURITY, null, 50).eligible();
        assertThat(security).hasSize(5);
        var withdrawal = security.stream().filter(t -> t.source().at().equals(revoked)).findFirst().orElseThrow();
        assertThat(service.remove(new Command(UUID.randomUUID(), scope, withdrawal)).outcome()).isEqualTo(Outcome.APPLIED);
        time.set(clock.instant().plusNanos(1000));
        assertThat(service.preview(scope, Kind.SECURITY, null, 50).eligible()).hasSize(4);
    }

    @Test void retentionKeepsAnIndependentResultGrantAndClassifiesEachCandidate() {
        var owner = attempt(true);
        var result = submitAndScore(owner);
        var resource = owner.entry().resource();
        var installation = installation(resource);
        var scope = installation.scope(resource);
        var service = retention(installation);
        var capability = managed(installation);
        var credential = GuestCredential.generate(ACCESS);
        var target = new Target(resource, Scope.RESULT, result);
        capability.issueAccess(owner.start().id(), owner.start().subject(), target, NOW.plus(Duration.ofDays(45)), credential);
        time.set(NOW.plus(Duration.ofDays(31)));
        assertThat(service.preview(scope, Kind.BINDING, null, 10).pending()).isOne();
        var available = access(capability).withGuestAccess(owner.id(), RESULT, transport(credential), a -> a.guest().target());
        assertThat(available).isEqualTo(target);
        installation.authorized = false;
        assertThatThrownBy(() -> service.preview(scope, Kind.ACCESS, null, 10)).isInstanceOf(GuestAccessException.class);
        installation.authorized = true;
        var foreign = new GuestRetentionService.Scope(scope.installationId(), UUID.randomUUID(), resource);
        assertThatThrownBy(() -> service.preview(foreign, Kind.ACCESS, null, 10)).isInstanceOf(GuestAccessException.class);
        installation.policy = 2;
        assertThat(service.preview(scope, Kind.ACCESS, null, 10).pending()).isEqualTo(3);
        installation.policy = 1;
        var before = service.preview(scope, Kind.ACCESS, null, 10);
        assertThat(before.eligible()).hasSize(2);
        var candidate = before.eligible().get(0);
        var command = new Command(UUID.randomUUID(), scope, candidate);
        for (var protection : List.of(Protection.PRESERVATION_CONFLICT, Protection.SCHEDULING_HOLD, Protection.UNKNOWN)) {
            installation.controls.put(candidate.source().id(), new Control(2, protection));
            assertThat(service.remove(command).outcome()).isEqualTo(Outcome.PENDING);
            assertThat(service.preview(scope, Kind.ACCESS, null, 10).pending()).isOne();
        }
        installation.controls.put(candidate.source().id(), new Control(3, Protection.CLEAR));
        assertThat(service.remove(command).outcome()).isEqualTo(Outcome.PENDING);
        assertThat(service.remove(new Command(UUID.randomUUID(), scope, before.eligible().get(1))).outcome())
                .isEqualTo(Outcome.APPLIED);
        var current = service.preview(scope, Kind.ACCESS, null, 10).eligible().get(0);
        sql.update("UPDATE guest_access_capabilities SET subject_id=UUID_TO_BIN(UUID()) WHERE id=UUID_TO_BIN(?)",
                current.source().id().toString());
        assertThat(service.remove(new Command(UUID.randomUUID(), scope, current)).outcome()).isEqualTo(Outcome.PENDING);
        assertThat(access(capability).withGuestAccess(owner.id(), RESULT, transport(credential),
                a -> a.guest().target()).id()).isEqualTo(result);
    }

    @Test void retentionRollbackAfterAuditAndLostAcknowledgementLeaveOneEffect() {
        var owner = attempt(false);
        var installation = installation(owner.entry().resource());
        var scope = installation.scope(owner.entry().resource());
        time.set(NOW.plus(Duration.ofDays(31)));
        var service = retention(installation);
        var command = new Command(UUID.randomUUID(), scope, service.preview(scope, Kind.BINDING, null, 10).eligible().get(0));
        int receipts = count("guest_retention_receipt");
        int audits = count("execution_audit_fact");
        var reached = new AtomicInteger();
        var audit = spy(new ExecutionAuditServiceImpl(new JdbcExecutionAuditRepository(sql), manager, clock));
        org.mockito.Mockito.doAnswer(invocation -> {
            invocation.callRealMethod();
            assertThat(count("guest_retention_receipt")).isEqualTo(receipts + 1);
            assertThat(count("execution_audit_fact")).isEqualTo(audits + 1);
            reached.incrementAndGet();
            throw new DataAccessResourceFailureException("synthetic failure after durable writes");
        }).when(audit).record(org.mockito.ArgumentMatchers.any());
        unavailable(() -> retention(installation, audit).remove(command));
        assertThat(reached).hasValue(1);
        assertThat(count("guest_retention_receipt")).isEqualTo(receipts);
        assertThat(count("execution_audit_fact")).isEqualTo(audits);
        assertThat(service.preview(scope, Kind.BINDING, null, 10).eligible()).containsExactly(command.target());
        var loseAcknowledgement = spy(new ExecutionAuditServiceImpl(new JdbcExecutionAuditRepository(sql), manager, clock));
        org.mockito.Mockito.doAnswer(invocation -> {
            var evidence = invocation.callRealMethod();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() {
                    reached.incrementAndGet();
                    throw new DataAccessResourceFailureException("lost acknowledgement");
                }
            });
            return evidence;
        }).when(loseAcknowledgement).record(org.mockito.ArgumentMatchers.any());
        unavailable(() -> retention(installation, loseAcknowledgement).remove(command));
        assertThat(reached).hasValue(2);
        time.set(clock.instant().plusSeconds(60));
        var replayed = retention(installation).remove(command);
        assertThat(replayed.removedAt()).isEqualTo(NOW.plus(Duration.ofDays(31)));
        assertThat(count("guest_retention_receipt")).isEqualTo(receipts + 1);
        assertThat(count("execution_audit_fact")).isEqualTo(audits + 1);
        installation.actor = UUID.randomUUID();
        assertThat(service.remove(command).outcome()).isEqualTo(Outcome.CONFLICT);
    }

    @Test void exchangeActivationWithoutIndependentCoverageAndStaleBindingReadsFailClosed() {
        var owner = attempt(false);
        var resource = owner.entry().resource();
        var installation = installation(resource);
        var missing = new GuestRecoveryGuard(new JdbcGuestRetentionRepository(sql), List.of(), List.of(), false, true);
        var closed = new GuestCapabilityServiceImpl(new JdbcGuestCapabilityRepository(sql),
                mock(LegacyGuestPracticeLink.class), clock, manager, metrics, missing);
        unavailable(() -> closed.exchange(resource, owner.entryCredential(), UUID.randomUUID(), GuestCredential.generate(ACCESS)));
        var subjects = new JdbcAttemptSubjectRepository(new NamedParameterJdbcTemplate(sql));
        var reader = new AttemptSubjectServiceImpl(subjects, manager, metrics, guard(installation));
        var found = reader.read(owner.id());
        var stale = mock(AttemptSubjectRepository.class);
        org.mockito.Mockito.when(stale.read(owner.id())).thenReturn(found);
        time.set(NOW.plus(Duration.ofDays(31)));
        var service = retention(installation);
        var scope = installation.scope(resource);
        var removal = new Command(UUID.randomUUID(), scope, service.preview(scope, Kind.BINDING, null, 1).eligible().get(0));
        assertThat(service.remove(removal).outcome()).isEqualTo(Outcome.APPLIED);
        assertThatThrownBy(() -> new AttemptSubjectServiceImpl(stale, manager, metrics, guard(installation)).read(owner.id()))
                .isInstanceOf(AttemptSubjectException.class);
    }

    @Test void restoredRevocationGuardsExchangeResolutionAndOperationUntilEvidenceIsComplete() {
        var owner = attempt(true);
        var other = attempt(false);
        var resource = owner.entry().resource();
        var installation = installation(resource, other.entry().resource());
        var scope = installation.scope(resource);
        var command = exchangeFor(owner);
        var exchange = exchange(installation).exchange(command);
        var execute = owner.execute();
        var result = submitAndScore(owner);
        var scores = grant(owner.start(), result, Scope.RESULT);
        var actual = access(managed(installation)).withGuestAccess(owner.id(), VIEW, execute.transport(), a -> a.attemptId());
        assertThat(actual).isEqualTo(owner.id());
        try (var snapshot = new GuestRetentionFixture.Snapshot(sql)) {
            time.set(NOW.plusSeconds(20));
            managed(installation).revokeAccess(execute.grant().target(), execute.grant().id());
            deny(() -> access(managed(installation)).withGuestAccess(owner.id(), VIEW, execute.transport(),
                    GuestAttemptAccessMySqlIntegrationTest::unexpected));
            var fresh = snapshot.restore(scope, clock);
            var recovery = retention(fresh);
            var window = fresh.window;
            var restored = managed(fresh);
            var projection = access(restored);
            var typed = new AttemptSubjectServiceImpl(new JdbcAttemptSubjectRepository(new NamedParameterJdbcTemplate(sql)),
                    manager, metrics, guard(fresh));
            assertThatThrownBy(() -> typed.read(owner.id())).isInstanceOf(AttemptSubjectException.class);
            assertThatThrownBy(() -> projection.withGuestAccess(owner.id(), VIEW, execute.transport(),
                    GuestAttemptAccessMySqlIntegrationTest::unexpected)).isInstanceOfSatisfying(AttemptAccessException.class,
                    failure -> assertThat(failure.reason()).isEqualTo(AttemptAccessException.Reason.UNAVAILABLE));
            assertThatThrownBy(() -> exchange(fresh).exchange(command)).isInstanceOfSatisfying(GuestCapabilityExchange.Rejected.class,
                    failure -> assertThat(failure.reason()).isEqualTo(GuestCapabilityExchange.Rejected.Reason.UNAVAILABLE));
            fresh.missing = true;
            unavailable(() -> recovery.replay(scope, window.restoreId(), 0));
            unavailable(() -> restored.resolve(owner.start().target(), transport(owner.startCredential())));
            fresh.missing = false;
            fresh.incomplete = true;
            assertThat(recovery.replay(scope, window.restoreId(), 1).outcome()).isEqualTo(Outcome.CONFLICT);
            for (long i = 0; i < window.steps(); i++) {
                var progress = recovery.replay(scope, window.restoreId(), i);
                assertThat(progress.position()).isEqualTo(i + 1);
                assertThat(progress.complete()).isFalse();
            }
            assertThat(recovery.replay(scope, window.restoreId(), window.steps()).outcome()).isEqualTo(Outcome.PENDING);
            unavailable(() -> restored.resolve(owner.start().target(), transport(owner.startCredential())));
            fresh.incomplete = false;
            assertThat(retention(fresh).replay(scope, window.restoreId(), window.steps()).complete()).isTrue();
            assertThat(retention(fresh).replay(scope, window.restoreId(), 0).complete()).isTrue();
            deny(() -> projection.withGuestAccess(owner.id(), VIEW, execute.transport(),
                    GuestAttemptAccessMySqlIntegrationTest::unexpected));
            assertThat(sql.queryForObject("SELECT withdrawn_at FROM guest_access_capabilities WHERE id=UUID_TO_BIN(?)",
                    LocalDateTime.class, execute.grant().id().toString())).isEqualTo(AT.plusSeconds(20));
            assertScoreAndSubmission(owner, result);
            var released = projection.withGuestAccess(owner.id(), RESULT, scores.transport(),
                    authority -> disclosure(authority, ResultDisclosure.ReleaseState.RELEASED));
            assertThat(released.allows(ResultDisclosure.Category.TOTAL_SCORE)).isTrue();
            assertThat(exchange(fresh).exchange(command).credential().fingerprint(ACCESS))
                    .isEqualTo(exchange.credential().fingerprint(ACCESS));
            var allowed = projection.withGuestAccess(other.id(), VIEW, other.execute().transport(), a -> a.attemptId());
            assertThat(allowed).isEqualTo(other.id());
            fresh.window = new GuestRestoreControl.Window(scope, window.restoreId(), UUID.randomUUID(),
                    window.lineageId(), window.evidenceId(), window.steps());
            unavailable(() -> restored.resolve(owner.start().target(), transport(owner.startCredential())));
        }
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void replayLeavesChangedIdentityIntactEvenWithMatchingIdAndTime(Kind kind) {
        var owner = attempt(false);
        var resource = owner.entry().resource();
        var installation = installation(resource);
        var scope = installation.scope(resource);
        var store = new JdbcGuestRetentionRepository(sql);
        var service = retention(installation);
        try (var snapshot = new GuestRetentionFixture.Snapshot(sql)) {
            // Simulate drift between the authenticated snapshot and the eventual removal.
            time.set(NOW.plusSeconds(10));
            var id = switch (kind) {
                case BINDING -> owner.id();
                case ENTRY -> owner.entry().id();
                case ACCESS -> owner.start().id();
                case SECURITY -> store.page(resource, kind, null, 1, clock.instant()).get(0).source().id();
            };
            var before = store.lock(resource, kind, id, clock.instant()).orElseThrow().source();
            var update = switch (kind) {
                case BINDING -> "UPDATE attempt_participant_subject SET guest_subject_id=UUID_TO_BIN(UUID()) WHERE attempt_id";
                case ENTRY -> "UPDATE guest_entry_capabilities SET mode='PRACTICE_ONE_TIME' WHERE id";
                case ACCESS -> "UPDATE guest_access_capabilities SET subject_id=UUID_TO_BIN(UUID()) WHERE id";
                case SECURITY -> "UPDATE guest_security_event SET source_id=UUID_TO_BIN(UUID()) WHERE id";
            };
            assertThat(sql.update(update + "=UUID_TO_BIN(?)", id.toString())).isOne();
            // A real withdrawal must not excuse a change to immutable identity.
            if (kind == Kind.ACCESS) managed(installation).revokeAccess(owner.start().target(), id);
            if (kind == Kind.ENTRY) managed(installation).revokeEntry(resource, id);
            time.set(NOW.plus(Duration.ofDays(kind == Kind.SECURITY ? 91 : 32)));
            var target = service.preview(scope, kind, null, 10).eligible().stream()
                    .filter(t -> t.source().id().equals(id)).findFirst().orElseThrow();
            assertThat(target.source().at()).isEqualTo(before.at());
            assertThat(target.source().digest().equals(before.digest())).isFalse();
            var command = new Command(UUID.randomUUID(), scope, target);
            assertThat(service.remove(command).outcome()).isEqualTo(Outcome.APPLIED);
            var fresh = snapshot.restore(scope, clock);
            int audits = count("execution_audit_fact");
            for (int retry = 0; retry < 2; retry++) {
                var result = retention(fresh).replay(scope, fresh.window.restoreId(), 0);
                assertThat(result.outcome()).isEqualTo(Outcome.PENDING);
                assertThat(result.position()).isZero();
                assertThat(result.complete()).isFalse();
            }
            assertThat(store.lock(resource, kind, id, clock.instant()).orElseThrow().source()).isEqualTo(before);
            assertThat(store.receipt(command.id())).isEmpty();
            assertThat(store.checkpoint(resource, fresh.window.restoreId())).isEmpty();
            assertThat(count("execution_audit_fact")).isEqualTo(audits);
            unavailable(() -> managed(fresh).resolve(owner.start().target(), transport(owner.startCredential())));
        }
    }

    @ParameterizedTest
    @EnumSource(value = Kind.class, names = {"ENTRY", "ACCESS"})
    void replayAcceptsOnlyIndependentlyConfirmedWithdrawalAfterSnapshot(Kind kind) {
        replayWithdrawal(kind, 0, false);
    }

    @ParameterizedTest
    @EnumSource(value = Kind.class, names = {"ENTRY", "ACCESS"})
    void replayCanRetireAfterWithdrawalHasAlreadyBeenApplied(Kind kind) {
        replayWithdrawal(kind, 1, false);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void retirementCanPrecedeFollowOrSeparateFirstUseAndWithdrawal(int eventsFirst) {
        replayWithdrawal(Kind.ACCESS, eventsFirst, true);
    }

    private void replayWithdrawal(Kind kind, int eventsFirst, boolean includeFirstUse) {
        var owner = attempt(false);
        var resource = owner.entry().resource();
        var installation = installation(resource);
        var scope = installation.scope(resource);
        var service = retention(installation);
        var grant = includeFirstUse ? owner.execute().grant() : owner.start();
        try (var snapshot = new GuestRetentionFixture.Snapshot(sql)) {
            if (includeFirstUse) {
                time.set(NOW.plusSeconds(5));
                access(managed(installation)).withGuestAccess(owner.id(), VIEW, owner.execute().transport(), a -> a.attemptId());
            }
            time.set(NOW.plusSeconds(10).plusNanos(123456000));
            var id = kind == Kind.ACCESS ? grant.id() : owner.entry().id();
            if (kind == Kind.ACCESS) managed(installation).revokeAccess(grant.target(), id);
            else managed(installation).revokeEntry(resource, id);
            time.set(NOW.plus(Duration.ofDays(32)));
            var target = service.preview(scope, kind, null, 10).eligible().stream()
                    .filter(t -> t.source().id().equals(id)).findFirst().orElseThrow();
            var command = new Command(UUID.randomUUID(), scope, target);
            var original = service.remove(command);
            assertThat(original.outcome()).isEqualTo(Outcome.APPLIED);
            var fresh = snapshot.restore(scope, clock, eventsFirst);
            var window = fresh.window;
            assertThat(window.steps()).isEqualTo(includeFirstUse ? 3 : 2);
            var store = new JdbcGuestRetentionRepository(sql);
            int audits = count("execution_audit_fact");
            for (long i = 0; i < window.steps(); i++) {
                if (i == eventsFirst) {
                    var row = store.lock(resource, kind, id, clock.instant()).orElseThrow();
                    assertThat(row.source().equals(target.source())).isEqualTo(i == window.steps() - 1);
                    fresh.withholdTransitions = true;
                    var pending = retention(fresh).replay(scope, window.restoreId(), i);
                    assertThat(pending.outcome()).isEqualTo(Outcome.PENDING);
                    assertThat(pending.position()).isEqualTo(i);
                    assertThat(store.receipt(command.id())).isEmpty();
                    assertThat(store.lock(resource, kind, id, clock.instant())).contains(row);
                    fresh.withholdTransitions = false;
                }
                var applied = retention(fresh).replay(scope, window.restoreId(), i);
                assertThat(applied.outcome()).isEqualTo(Outcome.APPLIED);
                assertThat(applied.position()).isEqualTo(i + 1);
                assertThat(applied.complete()).isEqualTo(i + 1 == window.steps());
                if (i == eventsFirst) assertThat(applied.original()).isEqualTo(original);
                assertThat(retention(fresh).replay(scope, window.restoreId(), i)).isEqualTo(applied);
            }
            assertThat(retention(fresh).replay(scope, window.restoreId(), eventsFirst).complete()).isTrue();
            assertThat(store.lock(resource, kind, id, clock.instant())).isEmpty();
            assertThat(store.receipt(command.id()).orElseThrow().command()).isEqualTo(command);
            assertThat(count("execution_audit_fact")).isEqualTo(audits + (int) window.steps());
            assertThat(fresh.verifyRemaining(window)).isTrue();
        }
    }

    private enum ReplayDrift { IDENTITY, GRANT_TIME, EVENT_TIME }

    @ParameterizedTest
    @EnumSource(ReplayDrift.class)
    void alreadyReplayedWithdrawalCannotHideDrift(ReplayDrift drift) {
        var owner = attempt(false);
        var resource = owner.entry().resource();
        var installation = installation(resource);
        var scope = installation.scope(resource);
        var grant = owner.start();
        var id = grant.id().toString();
        var other = UUID.randomUUID().toString();
        var service = retention(installation);
        var store = new JdbcGuestRetentionRepository(sql);
        try (var snapshot = new GuestRetentionFixture.Snapshot(sql)) {
            if (drift == ReplayDrift.IDENTITY) {
                sql.update("UPDATE guest_access_capabilities SET subject_id=UUID_TO_BIN(?) WHERE id=UUID_TO_BIN(?)", other, id);
            }
            time.set(NOW.plusSeconds(10));
            managed(installation).revokeAccess(grant.target(), grant.id());
            time.set(NOW.plus(Duration.ofDays(32)));
            var target = service.preview(scope, Kind.ACCESS, null, 10).eligible().stream()
                    .filter(t -> t.source().id().equals(grant.id())).findFirst().orElseThrow();
            var command = new Command(UUID.randomUUID(), scope, target);
            assertThat(service.remove(command).outcome()).isEqualTo(Outcome.APPLIED);
            var fresh = snapshot.restore(scope, clock, 1);
            var restoreId = fresh.window.restoreId();
            assertThat(retention(fresh).replay(scope, restoreId, 0).position()).isOne();
            int changed = switch (drift) {
                // The working row now matches the receipt but no longer matches the authenticated snapshot.
                case IDENTITY -> sql.update("UPDATE guest_access_capabilities SET subject_id=UUID_TO_BIN(?) WHERE id=UUID_TO_BIN(?)",
                        other, id);
                case GRANT_TIME -> sql.update("""
                        UPDATE guest_access_capabilities SET withdrawn_at=withdrawn_at + INTERVAL 1 MICROSECOND
                        WHERE id=UUID_TO_BIN(?)
                        """, id);
                case EVENT_TIME -> sql.update("""
                        UPDATE guest_security_event SET recorded_at=recorded_at + INTERVAL 1 MICROSECOND
                        WHERE source_id=UUID_TO_BIN(?) AND kind='WITHDRAWN'
                        """, id);
            };
            assertThat(changed).isOne();
            var row = store.lock(resource, Kind.ACCESS, grant.id(), clock.instant()).orElseThrow();
            assertThat(row.source().equals(target.source())).isEqualTo(drift != ReplayDrift.GRANT_TIME);
            var checkpoint = store.checkpoint(resource, restoreId).orElseThrow();
            int audits = count("execution_audit_fact");
            int keys = count("guest_retired_key");
            for (int retry = 0; retry < 2; retry++) {
                var result = retention(fresh).replay(scope, restoreId, 1);
                assertThat(result.outcome()).isEqualTo(Outcome.PENDING);
                assertThat(result.position()).isOne();
                assertThat(result.complete()).isFalse();
            }
            assertThat(store.receipt(command.id())).isEmpty();
            assertThat(store.checkpoint(resource, restoreId)).contains(checkpoint);
            assertThat(store.lock(resource, Kind.ACCESS, grant.id(), clock.instant())).contains(row);
            assertThat(count("execution_audit_fact")).isEqualTo(audits);
            assertThat(count("guest_retired_key")).isEqualTo(keys);
            unavailable(() -> managed(fresh).resolve(owner.start().target(), transport(owner.startCredential())));
        }
    }

    @Test void missingIssuanceBetweenSnapshotAndRemovalCannotCertifyTheDenialKey() {
        var resource = new Resource(Family.PRACTICE, UUID.randomUUID(), UUID.randomUUID());
        var installation = installation(resource);
        var scope = installation.scope(resource);
        int keys = count("guest_retired_key");
        try (var snapshot = new GuestRetentionFixture.Snapshot(sql)) {
            var invitation = GuestCredential.generate(ENTRY);
            var expiry = NOW.plusSeconds(600);
            managed(installation).issueEntry(resource, EntryMode.PRACTICE_SHARED, expiry, expiry, invitation);
            time.set(NOW.plus(Duration.ofDays(32)));
            var service = retention(installation);
            var command = new Command(UUID.randomUUID(), scope, service.preview(scope, Kind.ENTRY, null, 1).eligible().get(0));
            var original = service.remove(command);
            assertThat(original.outcome()).isEqualTo(Outcome.APPLIED);
            assertThat(count("guest_retired_key")).isEqualTo(keys + 1);
            var fresh = snapshot.restore(scope, clock);
            var window = fresh.window;
            for (long i = 0; i < window.steps(); i++) {
                assertThat(retention(fresh).replay(scope, window.restoreId(), i).complete()).isFalse();
            }
            assertThat(retention(fresh).replay(scope, window.restoreId(), 0).original()).isEqualTo(original);
            assertThat(retention(fresh).replay(scope, window.restoreId(), window.steps()).outcome()).isEqualTo(Outcome.PENDING);
            assertThat(count("guest_retired_key")).isEqualTo(keys);
            var later = clock.instant().plusSeconds(600);
            unavailable(() -> managed(fresh).issueEntry(resource, EntryMode.PRACTICE_SHARED, later, later, invitation));
        }
    }

    @Test void concurrentCommandIdAcrossPublicationsReportsConflictOnFirstResponse() throws Exception {
        var first = attempt(false).entry().resource();
        var second = attempt(false).entry().resource();
        var installation = installation(first, second);
        time.set(NOW.plus(Duration.ofDays(32)));
        var id = UUID.randomUUID();
        var commands = List.of(first, second).stream().map(resource -> {
            var scope = installation.scope(resource);
            return new Command(id, scope, retention(installation).preview(scope, Kind.BINDING, null, 1).eligible().get(0));
        }).toList();
        var barrier = new CyclicBarrier(2);
        var reads = new AtomicInteger();
        var connections = java.util.concurrent.ConcurrentHashMap.<Long>newKeySet();
        var store = spy(new JdbcGuestRetentionRepository(sql));
        org.mockito.Mockito.doAnswer(invocation -> {
            var result = invocation.callRealMethod();
            connections.add(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
            if (reads.incrementAndGet() <= 2) {
                assertThat(result).isEqualTo(Optional.empty());
                barrier.await(10, SECONDS);
            }
            return result;
        }).when(store).receipt(id);
        var service = new GuestRetentionServiceImpl(store, List.of(installation), List.of(installation), guard(installation),
                new ExecutionAuditServiceImpl(new JdbcExecutionAuditRepository(sql), manager, clock), clock, metrics, manager);
        int audits = count("execution_audit_fact");
        int receipts = count("guest_retention_receipt");
        var pool = Executors.newFixedThreadPool(2);
        try {
            var calls = commands.stream().map(c -> pool.submit(() -> service.remove(c))).toList();
            var results = List.of(calls.get(0).get(20, SECONDS), calls.get(1).get(20, SECONDS));
            assertThat(results).extracting(GuestRetentionService.Working::outcome)
                    .containsExactlyInAnyOrder(Outcome.APPLIED, Outcome.CONFLICT);
            assertThat(reads).hasValue(3);
            // DriverManagerDataSource opens a fresh physical connection for each transaction.
            assertThat(connections).hasSize(3);
            for (int i = 0; i < commands.size(); i++) {
                var command = commands.get(i);
                assertThat(retention(installation).remove(command)).isEqualTo(results.get(i));
                var remaining = retention(installation).preview(command.scope(), Kind.BINDING, null, 1).eligible();
                if (results.get(i).outcome() == Outcome.APPLIED) assertThat(remaining).isEmpty();
                else assertThat(remaining).containsExactly(command.target());
            }
            assertThat(count("execution_audit_fact")).isEqualTo(audits + 1);
            assertThat(count("guest_retention_receipt")).isEqualTo(receipts + 1);
        } finally { pool.shutdownNow(); }
    }

    @Test void restoredRemovalReplaysOnceWithOriginalTimeEvenAfterCheckpointFailure() {
        var owner = attempt(false);
        var ownerResult = submitAndScore(owner);
        var other = attempt(true);
        var otherResult = submitAndScore(other);
        var resource = owner.entry().resource();
        var installation = installation(resource, other.entry().resource());
        var credential = GuestCredential.generate(ACCESS);
        var target = new Target(other.entry().resource(), Scope.RESULT, otherResult);
        managed(installation).issueAccess(other.start().id(), other.start().subject(), target,
                NOW.plus(Duration.ofDays(60)), credential);
        var scope = installation.scope(resource);
        time.set(NOW.plus(Duration.ofDays(32)));
        try (var snapshot = new GuestRetentionFixture.Snapshot(sql)) {
            var service = retention(installation);
            var command = new Command(UUID.randomUUID(), scope, service.preview(scope, Kind.BINDING, null, 10).eligible().get(0));
            var original = service.remove(command);
            assertThat(original.outcome()).isEqualTo(Outcome.APPLIED);
            time.set(clock.instant().plusSeconds(1));
            for (var kind : List.of(Kind.ACCESS, Kind.ENTRY)) {
                for (var candidate : service.preview(scope, kind, null, 10).eligible()) {
                    assertThat(service.remove(new Command(UUID.randomUUID(), scope, candidate)).outcome())
                            .isEqualTo(Outcome.APPLIED);
                }
            }
            time.set(clock.instant().plus(Duration.ofDays(10)));
            var fresh = snapshot.restore(scope, clock);
            var window = fresh.window;
            var recovery = retention(fresh);
            fresh.controls.put(owner.id(), new Control(2, Protection.PRESERVATION_CONFLICT));
            assertThat(recovery.replay(scope, window.restoreId(), 0).outcome()).isEqualTo(Outcome.PENDING);
            fresh.controls.put(owner.id(), new Control(3, Protection.SCHEDULING_HOLD));
            var store = spy(new JdbcGuestRetentionRepository(sql));
            var reached = new AtomicInteger();
            org.mockito.Mockito.doAnswer(invocation -> {
                invocation.callRealMethod();
                assertThat(store.receipt(command.id())).isPresent();
                assertThat(store.checkpoint(resource, window.restoreId())).isPresent();
                reached.incrementAndGet();
                throw new DataAccessResourceFailureException("after checkpoint");
            }).when(store).save(org.mockito.ArgumentMatchers.eq(resource), org.mockito.ArgumentMatchers.eq(window.restoreId()),
                    org.mockito.ArgumentMatchers.any());
            var failing = new GuestRetentionServiceImpl(store, List.of(fresh), List.of(fresh), guard(fresh),
                    new ExecutionAuditServiceImpl(new JdbcExecutionAuditRepository(sql), manager, clock), clock, metrics, manager);
            unavailable(() -> failing.replay(scope, window.restoreId(), 0));
            assertThat(reached).hasValue(1);
            assertThat(store.receipt(command.id())).isEmpty();
            assertThat(store.checkpoint(resource, window.restoreId())).isEmpty();
            assertThat(sql.queryForObject("SELECT subject_type FROM attempt_participant_subject WHERE attempt_id=UUID_TO_BIN(?)",
                    String.class, owner.id().toString())).isEqualTo("CAPABILITY_GUEST");
            assertThat(recovery.replay(scope, window.restoreId(), 0).original()).isEqualTo(original);
            for (long i = 1; i < window.steps(); i++) recovery.replay(scope, window.restoreId(), i);
            var replay = retention(fresh).replay(scope, window.restoreId(), 0);
            assertThat(replay.complete()).isTrue();
            assertThat(replay.original()).isEqualTo(original);
            assertScoreAndSubmission(owner, ownerResult);
            assertScoreAndSubmission(other, otherResult);
            var results = access(managed(fresh));
            var released = results.withGuestAccess(other.id(), RESULT, transport(credential),
                    authority -> disclosure(authority, ResultDisclosure.ReleaseState.RELEASED));
            assertThat(released.allows(ResultDisclosure.Category.TOTAL_SCORE)).isTrue();
            deny(() -> results.withGuestAccess(owner.id(), RESULT, transport(credential),
                    GuestAttemptAccessMySqlIntegrationTest::unexpected));
            for (var kind : List.of(Kind.BINDING, Kind.ENTRY, Kind.ACCESS)) {
                assertThat(recovery.preview(scope, kind, null, 10).eligible()).isEmpty();
            }
            var later = clock.instant().plusSeconds(600);
            unavailable(() -> managed(fresh).issueEntry(resource, owner.entry().mode(), later, later, owner.entryCredential()));
            assertThat(sql.queryForObject("SELECT subject_type FROM attempt_participant_subject WHERE attempt_id=UUID_TO_BIN(?)",
                    String.class, owner.id().toString())).isEqualTo("RETIRED_GUEST");
        }
    }

    @Test void retentionWaitsForRevocationAndRejectsTheChangedPreviewWhileAnotherPublicationProgresses() throws Exception {
        var owner = attempt(false);
        var other = attempt(false);
        var resource = owner.entry().resource();
        var installation = installation(resource, other.entry().resource());
        var scope = installation.scope(resource);
        time.set(NOW.plus(Duration.ofDays(32)));
        var service = retention(installation);
        var target = service.preview(scope, Kind.ACCESS, null, 10).eligible().stream()
                .filter(t -> t.source().id().equals(owner.start().id())).findFirst().orElseThrow();
        var command = new Command(UUID.randomUUID(), scope, target);
        var otherScope = installation.scope(other.entry().resource());
        var otherCommand = new Command(UUID.randomUUID(), otherScope,
                service.preview(otherScope, Kind.BINDING, null, 10).eligible().get(0));
        var pool = Executors.newFixedThreadPool(2);
        try {
            var contender = AttemptTransactions.readCommitted(manager).execute(status -> {
                managed(installation).revokeAccess(owner.start().target(), owner.start().id());
                var waiting = pool.submit(() -> service.remove(command));
                awaitRowWait(waiting, "test_guest_scope");
                try {
                    assertThat(pool.submit(() -> service.remove(otherCommand)).get(10, SECONDS).outcome()).isEqualTo(Outcome.APPLIED);
                } catch (Exception error) { throw new AssertionError(error); }
                return waiting;
            });
            assertThat(contender.get(10, SECONDS).outcome()).isEqualTo(Outcome.PENDING);
            assertThat(service.preview(scope, Kind.ACCESS, null, 10).eligible()).doesNotContain(target);
        } finally { pool.shutdownNow(); }
    }

    @Test void retentionPreviewUsesOneIndexedPageAndOneBatchOfDecisionsAcrossMultipleGuests() {
        var owner = attempt(false);
        var resource = owner.entry().resource();
        var installation = installation(resource);
        var scope = installation.scope(resource);
        var service = retention(installation);
        time.set(NOW.plus(Duration.ofDays(31)));
        assertThat(service.preview(scope, Kind.BINDING, null, 10).eligible()).hasSize(1);
        long one = installation.selects;
        time.set(NOW);
        var capability = managed(installation);
        var binder = new GuestAttemptSubjectServiceImpl(capability,
                new JdbcAttemptSubjectRepository(new NamedParameterJdbcTemplate(sql)), manager, metrics);
        for (int i = 0; i < 4; i++) {
            var access = GuestCredential.generate(ACCESS);
            capability.exchange(resource, owner.entryCredential(), UUID.randomUUID(), access);
            AttemptTransactions.readCommitted(manager).executeWithoutResult(status ->
                    binder.bindOrReplay(UUID.randomUUID(), resource, transport(access)));
        }
        time.set(NOW.plus(Duration.ofDays(31)));
        var all = service.preview(scope, Kind.BINDING, null, 10);
        assertThat(all.eligible()).hasSize(5);
        assertThat(installation.selects).isEqualTo(one).isEqualTo(2);
        assertThat(installation.controlCalls).isEqualTo(2);
        var first = service.preview(scope, Kind.BINDING, null, 3);
        var second = service.preview(scope, Kind.BINDING, first.next(), 3);
        assertThat(second.next()).isNull();
        assertThat(java.util.stream.Stream.concat(first.eligible().stream(), second.eligible().stream()).toList())
                .isEqualTo(all.eligible());
        sql.update("UPDATE guest_security_event SET schema_version=2 WHERE publication_id=UUID_TO_BIN(?)",
                resource.publication().toString());
        assertThat(service.preview(scope, Kind.SECURITY, null, 50).pending()).isGreaterThan(1);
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

    private static void assertScoreAndSubmission(BoundAttempt attempt, UUID result) {
        assertThat(sql.queryForObject("""
                SELECT r.basis_points FROM attempt_automatic_result r
                JOIN attempt_submission s ON s.id=r.submission_id AND s.attempt_id=r.attempt_id
                    AND s.form_id=r.form_id AND s.policy_snapshot_id=r.policy_snapshot_id
                    AND s.quiz_revision_id=r.quiz_revision_id
                WHERE r.id=UUID_TO_BIN(?) AND r.attempt_id=UUID_TO_BIN(?) AND r.form_id=UUID_TO_BIN(?)
                    AND r.policy_snapshot_id=UUID_TO_BIN(?) AND r.quiz_revision_id=UUID_TO_BIN(?)
                    AND r.passed AND r.earned_points=1 AND r.possible_points=1
                """, Integer.class, result.toString(), attempt.id().toString(), attempt.form().toString(),
                attempt.policy().toString(), attempt.revision().toString())).isEqualTo(10000);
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
