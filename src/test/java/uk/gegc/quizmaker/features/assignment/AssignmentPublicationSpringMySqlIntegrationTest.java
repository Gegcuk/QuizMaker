package uk.gegc.quizmaker.features.assignment;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.StatementCreatorUtils;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.assignment.application.*;
import uk.gegc.quizmaker.features.assignment.api.AssignmentDraftController;
import uk.gegc.quizmaker.features.assignment.api.AssignmentDraftErrorHandler;
import uk.gegc.quizmaker.features.assignment.api.AssignmentPublishController;
import uk.gegc.quizmaker.features.assignment.api.AssignmentPublishErrorHandler;
import uk.gegc.quizmaker.features.assignment.application.impl.AssignmentPublicationServiceImpl;
import uk.gegc.quizmaker.features.assignment.application.impl.AssignmentAdministrationServiceImpl;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAdministration.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.infra.repository.JdbcAssignmentAdministrationRepository;
import uk.gegc.quizmaker.features.assignment.infra.repository.JdbcAssignmentPublicationRepository;
import uk.gegc.quizmaker.features.attempt.audit.application.impl.ExecutionAuditServiceImpl;
import uk.gegc.quizmaker.features.attempt.audit.infra.JdbcExecutionAuditRepository;
import uk.gegc.quizmaker.features.result.application.impl.ReleaseConfigurationReaderImpl;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcReleaseConfigurationRepository;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import uk.gegc.quizmaker.features.user.application.impl.AuthenticatedUserLookupImpl;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.shared.config.TransactionConfig;
import uk.gegc.quizmaker.shared.security.MembershipResolver;
import uk.gegc.quizmaker.shared.transaction.SafeJpaTransactionManager;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static uk.gegc.quizmaker.features.assignment.AssignmentFixtures.*;
import static uk.gegc.quizmaker.features.assignment.AssignmentPublicationMySqlIntegrationTest.login;
import static uk.gegc.quizmaker.features.assignment.AssignmentPublicationMySqlIntegrationTest.rejected;
import static uk.gegc.quizmaker.features.assignment.AssignmentPublicationMySqlIntegrationTest.await;
import static uk.gegc.quizmaker.features.assignment.AssignmentPublicationMySqlIntegrationTest.waitForHeadLockWait;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.*;
import static uk.gegc.quizmaker.features.user.domain.model.PermissionName.*;

/** Production service/repository/identity proxies, real UserRepository and SafeJpaTransactionManager.
 * Source/membership and SQL-backed scope-role readers are explicit local integration fixtures.
 */
@Tag("db-serial")
@DataJpaTest(showSql=false)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test-mysql")
@TestPropertySource(properties={"spring.jpa.hibernate.ddl-auto=none","spring.flyway.enabled=true",
        "spring.datasource.hikari.transaction-isolation=TRANSACTION_REPEATABLE_READ"})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners=AssignmentPublicationSpringMySqlIntegrationTest.SchemaCleanup.class,
        mergeMode=TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@Import({AssignmentPublicationServiceImpl.class,JdbcAssignmentPublicationRepository.class,
        ReleaseConfigurationReaderImpl.class, JdbcReleaseConfigurationRepository.class,
        AssignmentAdministrationServiceImpl.class,JdbcAssignmentAdministrationRepository.class,
        ExecutionAuditServiceImpl.class,JdbcExecutionAuditRepository.class,
        AuthenticatedUserLookupImpl.class,TransactionConfig.class,AssignmentPublicationSpringMySqlIntegrationTest.Config.class})
class AssignmentPublicationSpringMySqlIntegrationTest {
    static final String SCHEMA="assignment_spring_"+UUID.randomUUID().toString().replace("-","");
    static final UUID SCHOOL_B=UUID.randomUUID();
    static final UUID OTHER_AUTHOR = UUID.randomUUID();
    private static final UUID RECEIVER = UUID.randomUUID();
    private static final UUID MANAGER = UUID.randomUUID();
    private static final UUID FOREIGN_TEACHER = UUID.randomUUID();
    static final String CREATE_DRAFT = "/api/v1/assignments/drafts";
    private static final String DRAFT_METRIC = "quizmaker.assignment.publication";
    private static final String MEMBER_DESIGNATION = "Participant A";
    static final String PORT=System.getenv().getOrDefault("TEST_MYSQL_PORT","3306");
    static final String ADMIN=System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME","root");
    static final String PASSWORD=System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD","root");
    static final String OPTIONS="?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
    static String server() {
        if(!PORT.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid test MySQL port");
        return "jdbc:mysql://127.0.0.1:"+PORT+"/";
    }
    @DynamicPropertySource static void database(DynamicPropertyRegistry p) {
        p.add("spring.datasource.url",()->server()+SCHEMA+OPTIONS+"&createDatabaseIfNotExist=true");
        p.add("spring.datasource.username",()->ADMIN); p.add("spring.datasource.password",()->PASSWORD);
    }
    public static class SchemaCleanup extends AbstractTestExecutionListener {
        @Override public int getOrder() { return 1000; }
        @Override public void afterTestClass(TestContext ignored) {
            new JdbcTemplate(new DriverManagerDataSource(server()+OPTIONS,ADMIN,PASSWORD)).execute("DROP DATABASE IF EXISTS "+SCHEMA);
        }
    }
    static class State {
        final Set<UUID> memberships=new HashSet<>();
        final AtomicInteger sourceCalls=new AtomicInteger();
        final List<String> isolations=Collections.synchronizedList(new ArrayList<>());
        final Map<UUID, Set<UUID>> additionalMemberships = new HashMap<>();
        final AtomicInteger eligibilityReads = new AtomicInteger();
        boolean sourceAvailable;
        AssignmentAuthorityFixture scoped;

        boolean member(UUID actor, UUID organization) {
            return actor.equals(OWNER) ? memberships.contains(organization)
                    : additionalMemberships.getOrDefault(actor, Set.of()).contains(organization);
        }
    }
    @TestConfiguration(proxyBeanMethods=false)
    @EnableMethodSecurity
    static class Config {
        @Bean State state() { return new State(); }
        @Bean Clock clock() { return Clock.fixed(TIME,ZoneOffset.UTC); }
        @Bean SimpleMeterRegistry metrics() { return new SimpleMeterRegistry(); }
        @Bean ObjectMapper mapper() { return new ObjectMapper().findAndRegisterModules(); }
        @Bean AssignmentManagementAuthority authority(JdbcTemplate sql,State state) {
            state.scoped=new AssignmentAuthorityFixture(sql);
            return context->{
                state.isolations.add(sql.queryForObject("SELECT @@transaction_isolation",String.class));
                return state.scoped.allows(context);
            };
        }
        @Bean MembershipResolver memberships(State state) {
            return new MembershipResolver() {
                @Override public boolean isMemberOfOrganization(UUID actor,UUID organization) {
                    return state.member(actor, organization);
                }
            };
        }
        @Bean AssignmentSourceVerifier sources(State state) {
            return (actor,scope,definition)->{
                state.sourceCalls.incrementAndGet();
                if(!state.sourceAvailable || !Set.of(OWNER, RECEIVER, MANAGER).contains(actor)
                        || !Set.of(definition(), draftWithLaterOpening()).contains(definition))
                    throw new AssignmentPublicationException(INVALID_REFERENCE);
                return Map.of(MEMBER, MEMBER_DESIGNATION);
            };
        }
        @Bean AssignmentAdministrationAuthority administrationAuthority(JdbcTemplate sql, State state) {
            var named = new NamedParameterJdbcTemplate(sql);
            return new AssignmentAdministrationAuthority() {
                @Override public boolean allows(Head assignment, UUID actor, PermissionName permission) {
                    return !sql.query("""
                            SELECT 1 FROM fixture_assignment_administration WHERE assignment_id=UUID_TO_BIN(?)
                              AND user_id=UUID_TO_BIN(?) AND permission=? AND (owner_only=FALSE OR user_id=UUID_TO_BIN(?))
                            FOR SHARE
                            """, (row, index) -> 1, assignment.assignmentId().toString(), actor.toString(),
                            permission.name(), assignment.ownerId().toString()).isEmpty();
                }

                @Override public Set<UUID> lockEligibleUsers(Head assignment, Set<UUID> candidates) {
                    state.eligibilityReads.incrementAndGet();
                    return new HashSet<>(named.query("""
                            SELECT BIN_TO_UUID(user_id) FROM users WHERE BIN_TO_UUID(user_id) IN (:candidates)
                                AND is_active=TRUE AND is_deleted=FALSE FOR SHARE
                            """, Map.of("candidates", candidates.stream().map(UUID::toString).toList()),
                            (row, index) -> UUID.fromString(row.getString(1))).stream()
                            .filter(actor -> assignment.scope().kind() == ScopeKind.PERSONAL
                                    || state.member(actor, assignment.scope().organizationId())).toList());
                }

                @Override public List<AccessEntry> independentGrants(Head assignment, UUID after, int limit) {
                    boolean organization = assignment.scope().kind() == ScopeKind.ORGANIZATION;
                    var source = organization ? Source.INHERITED_ORGANIZATION : Source.INDEPENDENT_ASSIGNMENT;
                    var parameters = new MapSqlParameterSource("assignment", assignment.assignmentId().toString())
                            .addValue("after", after == null ? new UUID(0, 0).toString() : after.toString())
                            .addValue("limit", limit);
                    if (organization) {
                        var members = Stream.concat(Stream.of(OWNER), state.additionalMemberships.keySet().stream())
                                .filter(user -> state.member(user, assignment.scope().organizationId()))
                                .map(UUID::toString).distinct().toList();
                        if (members.isEmpty()) return List.of();
                        parameters.addValue("members", members);
                    }
                    return named.query("""
                            SELECT BIN_TO_UUID(g.grant_id), BIN_TO_UUID(g.user_id), g.permission
                            FROM fixture_assignment_administration g JOIN users u ON u.user_id=g.user_id
                            WHERE g.assignment_id=UUID_TO_BIN(:assignment) AND g.owner_only=FALSE
                              AND g.grant_id>UUID_TO_BIN(:after) AND u.is_active=TRUE AND u.is_deleted=FALSE
                            """ + (organization ? " AND BIN_TO_UUID(g.user_id) IN (:members)" : "") + """
                             ORDER BY g.grant_id LIMIT :limit FOR SHARE
                            """, parameters, (row, index) -> new AccessEntry(UUID.fromString(row.getString(1)),
                            UUID.fromString(row.getString(2)), PrincipalKind.USER, Set.of(PermissionName.valueOf(row.getString(3))), source));
                }

                @Override public AuditPolicy auditPolicy(Head assignment) {
                    return new AuditPolicy(ORGANIZATION, 1, TIME.plus(Duration.ofDays(30)));
                }
            };
        }
    }
    @Autowired AssignmentPublicationService service;
    @Autowired AssignmentAdministrationService administration;
    @Autowired AuthenticatedUserLookup users;
    @Autowired PlatformTransactionManager manager;
    @Autowired JdbcTemplate sql;
    @Autowired DataSource dataSource;
    @Autowired ObjectMapper mapper;
    @Autowired SimpleMeterRegistry metrics;
    @Autowired State state;
    @MockitoSpyBean JdbcAssignmentPublicationRepository repository;
    @MockitoSpyBean JdbcExecutionAuditRepository auditRepository;
    @PersistenceContext EntityManager entityManager;

    @BeforeEach void fixtures() {
        state.memberships.clear(); state.memberships.addAll(Set.of(ORGANIZATION,SCHOOL_B));
        state.isolations.clear(); state.scoped.requests.clear(); state.sourceCalls.set(0); state.sourceAvailable=true;
        state.additionalMemberships.clear();
        state.eligibilityReads.set(0);
        sql.execute("""
                CREATE TABLE IF NOT EXISTS fixture_assignment_administration (
                    assignment_id BINARY(16) NOT NULL, user_id BINARY(16) NOT NULL,
                    permission VARCHAR(40) NOT NULL, owner_only BOOLEAN NOT NULL, grant_id BINARY(16) NOT NULL,
                    PRIMARY KEY(assignment_id,user_id,permission)
                ) ENGINE=InnoDB
                """);
        sql.update("DELETE FROM fixture_assignment_administration");
        sql.update("INSERT IGNORE INTO users(user_id,username,email,password) VALUES(UUID_TO_BIN(?),'author','authority@example.invalid','not-a-login')",OWNER.toString());
        sql.update("INSERT IGNORE INTO quiz_revisions(id,quiz_id,owner_id,schema_version,title,created_at) VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),1,'Source fixture',?)",
                CONTENT.toString(),UUID.randomUUID().toString(),OWNER.toString(),Timestamp.from(TIME));
        sql.update("INSERT IGNORE INTO roles(role_name,description,is_default) VALUES('scope-teacher','Local fixture',false),('scope-student','Local fixture',false)");
        long teacher=sql.queryForObject("SELECT role_id FROM roles WHERE role_name='scope-teacher'",Long.class);
        long student=sql.queryForObject("SELECT role_id FROM roles WHERE role_name='scope-student'",Long.class);
        for(long role:List.of(teacher,student)) sql.update("INSERT IGNORE INTO user_roles(user_id,role_id) VALUES(UUID_TO_BIN(?),?)",OWNER.toString(),role);
        sql.update("INSERT IGNORE INTO role_permissions(role_id,permission_id) SELECT ?,permission_id FROM permissions WHERE permission_name IN ('ASSIGNMENT_CREATE','ASSIGNMENT_PUBLISH')",teacher);
        AssignmentAuthorityFixture.createTable(sql); sql.update("DELETE FROM fixture_assignment_role_scopes");
        AssignmentAuthorityFixture.bind(sql,OWNER,teacher,ScopeKind.ORGANIZATION,ORGANIZATION);
        AssignmentAuthorityFixture.bind(sql,OWNER,student,ScopeKind.ORGANIZATION,SCHOOL_B);
        login("author");
    }
    @AfterEach void clearIdentity() { SecurityContextHolder.clearContext(); }
    Save create(UUID organization) { return new Save(UUID.randomUUID(),0,UUID.randomUUID(),new Scope(ScopeKind.ORGANIZATION,organization),definition()); }
    Publish publish(Result draft) { return new Publish(draft.captured().snapshot().assignmentId(),draft.version(),UUID.randomUUID()); }
    int count(UUID id,String table) { return sql.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE assignment_id=UUID_TO_BIN(?)",Integer.class,id.toString()); }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void transferPreservesIndependentRightsAndExactSnapshotsAndReauthorizesReplay(boolean retain) {
        seedManagementUsers();
        var draft = service.create(create(ORGANIZATION));
        var publication = service.publish(publish(draft));
        var id = publication.captured().snapshot().assignmentId();
        adminGrant(id, OWNER, ASSIGNMENT_TRANSFER, true);
        adminGrant(id, OWNER, ASSIGNMENT_DELEGATE, true);
        adminGrant(id, OWNER, ASSIGNMENT_PUBLISH, false);
        var delegation = administration.delegate(command(id, publication.version()), MANAGER, ASSIGNMENT_CREATE);
        var transfer = command(id, delegation.version());
        var retained = retain ? Set.of(ASSIGNMENT_CREATE) : Set.<PermissionName>of();
        var result = administration.transfer(transfer, RECEIVER, retained);
        assertThat(result.ownerId()).isEqualTo(RECEIVER);
        assertThat(result.version()).isEqualTo(delegation.version() + 1);
        rejected(() -> administration.transfer(transfer, RECEIVER, retained), UNAVAILABLE);
        rejected(() -> administration.access(id, null, 20), UNAVAILABLE);
        if (retain) assertThat(service.draft(id).captured()).isEqualTo(draft.captured());
        else rejected(() -> service.draft(id), UNAVAILABLE);
        assertThat(service.current(id).orElseThrow().captured()).isEqualTo(publication.captured());

        login("management-receiver");
        clearInvocations(repository);
        var page = administration.access(id, null, 1);
        assertThat(page.ownerId()).isEqualTo(RECEIVER);
        assertThat(page.participation()).isEqualTo(new Participation(AudienceKind.GROUP, false));
        var entries = new ArrayList<>(page.entries());
        while (page.next() != null) {
            page = administration.access(id, page.next(), 1);
            entries.addAll(page.entries());
        }
        assertThat(entries).extracting(AccessEntry::id).doesNotHaveDuplicates();
        assertThat(entries).anyMatch(e -> e.principalId().equals(OWNER) && e.source() == Source.INHERITED_ORGANIZATION);
        assertThat(entries).anyMatch(e -> e.id().equals(delegation.grantId()) && e.principalId().equals(MANAGER));
        assertThat(entries.stream().filter(e -> e.source() == Source.RETAINED).count()).isEqualTo(retain ? 1 : 0);
        verify(repository, never()).snapshot(any(), any(), any());
        assertThat(service.read(id, publication.captured().snapshot().id()).captured()).isEqualTo(publication.captured());

        login("author");
        adminGrant(id, OWNER, ASSIGNMENT_TRANSFER, false);
        assertThat(administration.transfer(transfer, RECEIVER, retained)).isEqualTo(result);
        rejected(() -> administration.transfer(transfer, MANAGER, retained), CONFLICT);
        assertThat(count(id, "assignment_management_receipts")).isEqualTo(2);
        assertThat(managementAudits(id)).containsExactlyInAnyOrder("TRANSFER_ASSIGNMENT", "CHANGE_ASSIGNMENT_ACCESS");
        assertThat(sql.queryForObject("""
                SELECT retain_draft FROM assignment_management_receipts WHERE assignment_id=UUID_TO_BIN(?)
                    AND operation='TRANSFER'
                """, Boolean.class, id.toString())).isEqualTo(retain);
        assertThat(count(id, "assignment_versions")).isEqualTo(1);
    }

    @Test void delegatedEditUsesTheExistingWriterAndCanBeRevokedWithoutChangingTheOwner() {
        seedManagementUsers();
        var draft = service.create(create(ORGANIZATION));
        var id = draft.captured().snapshot().assignmentId();
        adminGrant(id, OWNER, ASSIGNMENT_DELEGATE, true);
        var grant = command(id, draft.version());
        var granted = administration.delegate(grant, MANAGER, ASSIGNMENT_CREATE);
        assertThat(administration.delegate(grant, MANAGER, ASSIGNMENT_CREATE)).isEqualTo(granted);
        var page = administration.access(id, null, 1);

        login("management-manager");
        assertThat(service.draft(id).captured()).isEqualTo(draft.captured());
        var saved = service.save(new Save(id, granted.version(), UUID.randomUUID(), draft.captured().snapshot().scope(),
                draftWithLaterOpening()));
        assertThat(saved.captured().snapshot().ownerId()).isEqualTo(OWNER);
        rejected(() -> service.publish(publish(saved)), UNAVAILABLE);
        rejected(() -> administration.delegate(command(id, saved.version()), RECEIVER, ASSIGNMENT_CREATE), UNAVAILABLE);

        login("author");
        rejected(() -> administration.access(id, page.next(), 1), STALE);
        var revoke = command(id, saved.version());
        var revoked = administration.revoke(revoke, granted.grantId());
        assertThat(administration.revoke(revoke, granted.grantId())).isEqualTo(revoked);
        assertThat(administration.access(id, null, 100).entries()).isEmpty();
        login("management-manager");
        rejected(() -> service.draft(id), UNAVAILABLE);
        assertThat(count(id, "assignment_management_receipts")).isEqualTo(2);
        assertThat(managementAudits(id)).containsExactly("CHANGE_ASSIGNMENT_ACCESS", "CHANGE_ASSIGNMENT_ACCESS");
    }

    @Test void scopeAndOperationAuthorityBothRecheckBeforeChangingAccess() {
        seedManagementUsers();
        var draft = service.create(create(ORGANIZATION));
        var id = draft.captured().snapshot().assignmentId();
        var other = service.create(create(SCHOOL_B));
        var otherId = other.captured().snapshot().assignmentId();
        adminGrant(id, OWNER, ASSIGNMENT_DELEGATE, true);
        adminGrant(otherId, FOREIGN_TEACHER, ASSIGNMENT_TRANSFER, false);
        adminGrant(id, MANAGER, ASSIGNMENT_DELEGATE, false);
        var first = command(id, draft.version());
        rejected(() -> administration.transfer(first, RECEIVER, Set.of()), UNAVAILABLE);
        login("management-foreign");
        rejected(() -> administration.transfer(first, RECEIVER, Set.of()), UNAVAILABLE);
        assertThat(administration.transfer(command(otherId, other.version()), RECEIVER, Set.of()).ownerId()).isEqualTo(RECEIVER);
        login("management-manager");
        rejected(() -> administration.delegate(first, RECEIVER, ASSIGNMENT_PUBLISH), UNAVAILABLE);
        assertThat(count(id, "assignment_management_grants")).isZero();
        assertThat(managementAudits(id)).isEmpty();
        login("author");
        assertThat(administration.delegate(first, MANAGER, ASSIGNMENT_CREATE).grantId()).isNotNull();
    }

    @Test void auditFailureRollsBackReachedWritesAndOriginalRetryCommitsOnce() {
        seedManagementUsers();
        var draft = service.create(create(ORGANIZATION));
        var id = draft.captured().snapshot().assignmentId();
        adminGrant(id, OWNER, ASSIGNMENT_DELEGATE, true);
        adminGrant(id, OWNER, ASSIGNMENT_TRANSFER, true);
        var transfer = command(id, draft.version());
        var reached = new AtomicBoolean();
        doAnswer(call -> {
            assertThat(currentOwner(id)).isEqualTo(RECEIVER);
            assertThat(count(id, "assignment_management_grants")).isEqualTo(1);
            assertThat(count(id, "assignment_management_receipts")).isEqualTo(1);
            reached.set(true);
            return call.callRealMethod();
        }).when(auditRepository).append(any(), any());
        sql.execute("""
                CREATE TRIGGER fail_assignment_audit BEFORE INSERT ON execution_audit_delivery FOR EACH ROW
                SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'synthetic post-fact failure'
                """);
        try {
            assertThatThrownBy(() -> rc().executeWithoutResult(tx ->
                    rejected(() -> administration.transfer(transfer, RECEIVER, Set.of(ASSIGNMENT_CREATE)), PERSISTENCE_UNAVAILABLE)))
                    .isInstanceOf(UnexpectedRollbackException.class);
        } finally {
            sql.execute("DROP TRIGGER fail_assignment_audit");
        }
        assertThat(reached).isTrue();
        assertThat(currentOwner(id)).isEqualTo(OWNER);
        assertThat(count(id, "assignment_management_grants")).isZero();
        assertThat(count(id, "assignment_management_receipts")).isZero();
        assertThat(managementAudits(id)).isEmpty();
        assertThat(administration.transfer(transfer, RECEIVER, Set.of(ASSIGNMENT_CREATE)).ownerId()).isEqualTo(RECEIVER);
        assertThat(managementAudits(id)).containsExactly("TRANSFER_ASSIGNMENT");
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM execution_audit_delivery d JOIN execution_audit_fact f ON f.fact_id=d.fact_id
                WHERE f.resource_id=UUID_TO_BIN(?)
                """, Integer.class, id.toString())).isEqualTo(1);
    }

    @Test void competingTransfersSerializeAndAnotherAssignmentCommitsWhileTheWinnerIsOpen() throws Exception {
        seedManagementUsers();
        var draft = service.create(create(ORGANIZATION));
        var peer = service.create(create(ORGANIZATION));
        var id = draft.captured().snapshot().assignmentId();
        var peerId = peer.captured().snapshot().assignmentId();
        adminGrant(id, OWNER, ASSIGNMENT_TRANSFER, false);
        adminGrant(peerId, OWNER, ASSIGNMENT_TRANSFER, false);
        var first = command(id, draft.version());
        var second = command(id, draft.version());
        var independent = command(peerId, peer.version());
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(3);
        try {
            var winner = executor.submit(() -> {
                login("author");
                rc().executeWithoutResult(tx -> {
                    administration.transfer(first, RECEIVER, Set.of());
                    reached.countDown();
                    await(release);
                });
            });
            await(reached);
            var loser = executor.submit(() -> {
                login("author");
                rejected(() -> administration.transfer(second, MANAGER, Set.of()), STALE);
            });
            waitForHeadLockWait(sql, SCHEMA);
            var other = executor.submit(() -> {
                login("author");
                return administration.transfer(independent, RECEIVER, Set.of());
            });
            assertThat(other.get(10, TimeUnit.SECONDS).ownerId()).isEqualTo(RECEIVER);
            assertThat(currentOwner(peerId)).isEqualTo(RECEIVER);
            assertThat(currentOwner(id)).isEqualTo(OWNER);
            release.countDown();
            winner.get(10, TimeUnit.SECONDS);
            loser.get(10, TimeUnit.SECONDS);
            assertThat(currentOwner(id)).isEqualTo(RECEIVER);
            assertThat(managementAudits(id)).containsExactly("TRANSFER_ASSIGNMENT");
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test void accessChecksCurrentEligibleUsersInOneBatchAtBothPageSizes() {
        seedManagementUsers();
        var draft = service.create(create(ORGANIZATION));
        var id = draft.captured().snapshot().assignmentId();
        adminGrant(id, OWNER, ASSIGNMENT_DELEGATE, true);
        var version = draft.version();
        for (int number = 0; number < 12; number++) {
            var principal = UUID.randomUUID();
            managementUser(principal, "page-user-" + number, Set.of(ORGANIZATION));
            version = administration.delegate(command(id, version), principal, ASSIGNMENT_CREATE).version();
        }
        var reads = state.eligibilityReads.get();
        var small = administration.access(id, null, 1);
        assertThat(small.entries()).hasSize(1);
        assertThat(state.eligibilityReads.get() - reads).isEqualTo(2);
        state.additionalMemberships.remove(small.entries().get(0).principalId());
        reads = state.eligibilityReads.get();
        var large = administration.access(id, null, 100);
        assertThat(large.entries()).hasSize(11);
        assertThat(state.eligibilityReads.get() - reads).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void personalTransferListsIndependentGrantsWithOrWithoutALocalGrant(boolean retainDraft) {
        seedManagementUsers();
        long teacher = sql.queryForObject("SELECT role_id FROM roles WHERE role_name='scope-teacher'", Long.class);
        AssignmentAuthorityFixture.bind(sql, OWNER, teacher, ScopeKind.PERSONAL, OWNER);
        AssignmentAuthorityFixture.bind(sql, RECEIVER, teacher, ScopeKind.PERSONAL, RECEIVER);
        var id = UUID.randomUUID();
        var initial = service.create(new Save(id, 0, UUID.randomUUID(), new Scope(ScopeKind.PERSONAL, null), definition()));
        adminGrant(id, OWNER, ASSIGNMENT_TRANSFER, true);
        adminGrant(id, OWNER, ASSIGNMENT_DELEGATE, true);
        adminGrant(id, MANAGER, ASSIGNMENT_CREATE, false);
        adminGrant(id, FOREIGN_TEACHER, ASSIGNMENT_PUBLISH, false);
        var moved = administration.transfer(command(id, initial.version()), RECEIVER,
                retainDraft ? Set.of(ASSIGNMENT_CREATE) : Set.of());

        login("management-manager");
        assertThat(service.draft(id).captured()).isEqualTo(initial.captured());
        login("management-receiver");
        var page = administration.access(id, null, 1);
        var entries = new ArrayList<AccessEntry>();
        int expected = retainDraft ? 3 : 2;
        for (int index = 0; index < expected; index++) {
            assertThat(page.ownerId()).isEqualTo(moved.ownerId());
            assertThat(page.entries()).hasSize(1);
            entries.addAll(page.entries());
            if (index < expected - 1) {
                assertThat(page.next()).isNotNull();
                page = administration.access(id, page.next(), 1);
            }
        }
        assertThat(page.next()).isNull();
        assertThat(entries).extracting(AccessEntry::id).doesNotHaveDuplicates();
        assertThat(entries).anyMatch(e -> e.principalId().equals(MANAGER) && e.permissions().equals(Set.of(ASSIGNMENT_CREATE))
                && e.source() == Source.INDEPENDENT_ASSIGNMENT);
        assertThat(entries).anyMatch(e -> e.principalId().equals(FOREIGN_TEACHER) && e.permissions().equals(Set.of(ASSIGNMENT_PUBLISH))
                && e.source() == Source.INDEPENDENT_ASSIGNMENT);
        assertThat(entries.stream().filter(e -> e.source() == Source.RETAINED).count()).isEqualTo(retainDraft ? 1 : 0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void transferRecognizesAnEffectiveEditorWithoutAnOrganizationTeacherRole(boolean independent) {
        seedManagementUsers();
        var draft = service.create(create(ORGANIZATION));
        var id = draft.captured().snapshot().assignmentId();
        adminGrant(id, OWNER, ASSIGNMENT_DELEGATE, true);
        adminGrant(id, OWNER, ASSIGNMENT_TRANSFER, true);
        long beforeEdit = draft.version();
        if (independent) adminGrant(id, MANAGER, ASSIGNMENT_CREATE, false);
        else beforeEdit = administration.delegate(command(id, draft.version()), MANAGER, ASSIGNMENT_CREATE).version();

        login("management-manager");
        var saved = service.save(new Save(id, beforeEdit, UUID.randomUUID(), draft.captured().snapshot().scope(),
                draftWithLaterOpening()));
        login("author");
        var moved = administration.transfer(command(id, saved.version()), MANAGER, Set.of());
        assertThat(currentOwner(id)).isEqualTo(MANAGER);
        login("management-manager");
        var access = administration.access(id, null, 20);
        assertThat(access.version()).isEqualTo(moved.version());
        assertThat(access.ownerPermissions()).contains(ASSIGNMENT_CREATE);
        assertThat(service.draft(id).captured()).isEqualTo(saved.captured());
    }

    @Test void transferRejectsAnEditorWithAnUnrelatedOrRevokedGrant() {
        seedManagementUsers();
        var draft = service.create(create(ORGANIZATION));
        var other = service.create(create(ORGANIZATION));
        var id = draft.captured().snapshot().assignmentId();
        var otherId = other.captured().snapshot().assignmentId();
        adminGrant(id, OWNER, ASSIGNMENT_DELEGATE, true);
        adminGrant(id, OWNER, ASSIGNMENT_TRANSFER, true);
        adminGrant(otherId, OWNER, ASSIGNMENT_TRANSFER, true);
        var grant = administration.delegate(command(id, draft.version()), MANAGER, ASSIGNMENT_CREATE);
        rejected(() -> administration.transfer(command(otherId, other.version()), MANAGER, Set.of()), UNAVAILABLE);
        var revoked = administration.revoke(command(id, grant.version()), grant.grantId());
        rejected(() -> administration.transfer(command(id, revoked.version()), MANAGER, Set.of()), UNAVAILABLE);

        assertThat(currentOwner(id)).isEqualTo(OWNER);
        assertThat(currentOwner(otherId)).isEqualTo(OWNER);
        assertThat(managementAudits(id)).containsExactly("CHANGE_ASSIGNMENT_ACCESS", "CHANGE_ASSIGNMENT_ACCESS");
        assertThat(managementAudits(otherId)).isEmpty();
    }

    @Test void successiveTransferRetainsCurrentLocalEditingPermission() {
        seedManagementUsers();
        var draft = service.create(create(ORGANIZATION));
        var id = draft.captured().snapshot().assignmentId();
        adminGrant(id, OWNER, ASSIGNMENT_TRANSFER, true);
        adminGrant(id, OWNER, ASSIGNMENT_DELEGATE, true);
        var delegation = administration.delegate(command(id, draft.version()), MANAGER, ASSIGNMENT_CREATE);
        var first = administration.transfer(command(id, delegation.version()), MANAGER, Set.of());
        assertThat(first.ownerId()).isEqualTo(MANAGER);
        adminGrant(id, MANAGER, ASSIGNMENT_TRANSFER, true);
        adminGrant(id, MANAGER, ASSIGNMENT_DELEGATE, true);

        login("management-manager");
        var before = administration.access(id, null, 20);
        assertThat(before.ownerPermissions()).contains(ASSIGNMENT_TRANSFER, ASSIGNMENT_DELEGATE, ASSIGNMENT_CREATE)
                .doesNotContain(ASSIGNMENT_PUBLISH);
        var saved = service.save(new Save(id, first.version(), UUID.randomUUID(), draft.captured().snapshot().scope(),
                draftWithLaterOpening()));
        var second = command(id, saved.version());
        rejected(() -> administration.transfer(second, RECEIVER, Set.of(ASSIGNMENT_PUBLISH)), UNAVAILABLE);
        assertThat(currentOwner(id)).isEqualTo(MANAGER);
        assertThat(count(id, "assignment_management_receipts")).isEqualTo(2);
        assertThat(managementAudits(id)).containsExactlyInAnyOrder("CHANGE_ASSIGNMENT_ACCESS", "TRANSFER_ASSIGNMENT");
        var moved = administration.transfer(second, RECEIVER, Set.of(ASSIGNMENT_CREATE));
        assertThat(currentOwner(id)).isEqualTo(RECEIVER);
        rejected(() -> administration.transfer(second, RECEIVER, Set.of(ASSIGNMENT_CREATE)), UNAVAILABLE);
        assertThat(count(id, "assignment_management_receipts")).isEqualTo(3);
        assertThat(managementAudits(id)).containsExactlyInAnyOrder(
                "CHANGE_ASSIGNMENT_ACCESS", "TRANSFER_ASSIGNMENT", "TRANSFER_ASSIGNMENT");

        login("management-receiver");
        assertThat(service.draft(id).captured()).isEqualTo(saved.captured());
        var grants = administration.access(id, null, 20).entries();
        assertThat(grants).anyMatch(e -> e.id().equals(delegation.grantId()) && e.principalId().equals(MANAGER)
                && e.source() == Source.DELEGATED);
        assertThat(grants).anyMatch(e -> e.principalId().equals(MANAGER) && e.source() == Source.RETAINED
                && e.permissions().equals(Set.of(ASSIGNMENT_CREATE)));
        adminGrant(id, RECEIVER, ASSIGNMENT_DELEGATE, true);
        administration.revoke(command(id, moved.version()), delegation.grantId());
        login("management-manager");
        assertThat(service.draft(id).captured()).isEqualTo(saved.captured());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void independentAccessPageFiltersIneligibleAccountsBeforeApplyingTheLimit(boolean deactivate) {
        seedManagementUsers();
        var departing = UUID.randomUUID();
        var username = "departing-" + departing.toString().substring(0, 12);
        managementUser(departing, username, Set.of(ORGANIZATION, SCHOOL_B));
        var draft = service.create(create(ORGANIZATION));
        var id = draft.captured().snapshot().assignmentId();
        adminGrant(id, OWNER, ASSIGNMENT_TRANSFER, true);
        adminGrant(id, departing, ASSIGNMENT_CREATE, false);
        adminGrant(id, FOREIGN_TEACHER, ASSIGNMENT_CREATE, false);
        sql.update("""
                UPDATE fixture_assignment_administration SET grant_id=UUID_TO_BIN(?)
                WHERE assignment_id=UUID_TO_BIN(?) AND user_id=UUID_TO_BIN(?)
                """, new UUID(0, 1).toString(), id.toString(), departing.toString());
        sql.update("""
                UPDATE fixture_assignment_administration SET grant_id=UUID_TO_BIN(?)
                WHERE assignment_id=UUID_TO_BIN(?) AND user_id=UUID_TO_BIN(?)
                """, new UUID(0, 2).toString(), id.toString(), FOREIGN_TEACHER.toString());
        administration.transfer(command(id, draft.version()), RECEIVER, Set.of());

        login("management-receiver");
        var before = administration.access(id, null, 1);
        assertThat(before.entries()).extracting(AccessEntry::principalId).containsExactly(departing);
        assertThat(before.next()).isNotNull();
        assertThat(administration.access(id, before.next(), 1).entries())
                .extracting(AccessEntry::principalId).containsExactly(FOREIGN_TEACHER);
        if (deactivate) {
            assertThat(sql.update("UPDATE users SET is_active=FALSE WHERE user_id=UUID_TO_BIN(?)", departing.toString())).isEqualTo(1);
        } else {
            state.additionalMemberships.put(departing, Set.of(SCHOOL_B));
        }
        var after = administration.access(id, null, 1);
        assertThat(after.entries()).extracting(AccessEntry::principalId).containsExactly(FOREIGN_TEACHER);
        assertThat(after.next()).isNull();
        login(username);
        rejected(() -> service.draft(id), UNAVAILABLE);
    }

    private void seedManagementUsers() {
        managementUser(RECEIVER, "management-receiver", Set.of(ORGANIZATION, SCHOOL_B));
        managementUser(MANAGER, "management-manager", Set.of(ORGANIZATION));
        managementUser(FOREIGN_TEACHER, "management-foreign", Set.of(ORGANIZATION, SCHOOL_B));
        long teacher = sql.queryForObject("SELECT role_id FROM roles WHERE role_name='scope-teacher'", Long.class);
        for (var actor : List.of(RECEIVER, FOREIGN_TEACHER)) {
            sql.update("INSERT IGNORE INTO user_roles (user_id,role_id) VALUES (UUID_TO_BIN(?),?)", actor.toString(), teacher);
            AssignmentAuthorityFixture.bind(sql, actor, teacher, ScopeKind.ORGANIZATION, SCHOOL_B);
        }
        AssignmentAuthorityFixture.bind(sql, RECEIVER, teacher, ScopeKind.ORGANIZATION, ORGANIZATION);
        AssignmentAuthorityFixture.bind(sql, OWNER, teacher, ScopeKind.ORGANIZATION, SCHOOL_B);
    }

    private void managementUser(UUID user, String name, Set<UUID> organizations) {
        sql.update("INSERT IGNORE INTO users(user_id,username,email,password) VALUES (UUID_TO_BIN(?),?,?,'not-a-login')",
                user.toString(), name, name + "@example.invalid");
        state.additionalMemberships.put(user, organizations);
    }

    private void adminGrant(UUID assignment, UUID user, PermissionName permission, boolean ownerOnly) {
        sql.update("""
                INSERT INTO fixture_assignment_administration VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),?,?,UUID_TO_BIN(?))
                ON DUPLICATE KEY UPDATE owner_only=?
                """, assignment.toString(), user.toString(), permission.name(), ownerOnly, UUID.randomUUID().toString(), ownerOnly);
    }

    private static Command command(UUID id, long version) { return new Command(id, version, UUID.randomUUID()); }

    private TransactionTemplate rc() {
        var transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction;
    }

    private UUID currentOwner(UUID assignment) {
        return UUID.fromString(sql.queryForObject("""
                SELECT BIN_TO_UUID(owner_id) FROM assignment_publication_heads WHERE assignment_id=UUID_TO_BIN(?)
                """, String.class, assignment.toString()));
    }

    private List<String> managementAudits(UUID assignment) {
        return sql.query("SELECT operation FROM execution_audit_fact WHERE resource_id=UUID_TO_BIN(?)",
                (row, index) -> row.getString(1), assignment.toString());
    }
    void restoredPoolIsolation() throws Exception {
        try(Connection connection=dataSource.getConnection()) { assertThat(connection.getTransactionIsolation()).isEqualTo(Connection.TRANSACTION_REPEATABLE_READ); }
    }

    @Test void realProxiesAndJpaEnforceCurrentScopedAuthorityOnEveryOperationAndReplay() throws Exception {
        assertThat(manager).isInstanceOf(SafeJpaTransactionManager.class);
        assertThat(AopUtils.isAopProxy(service)).isTrue(); assertThat(AopUtils.isAopProxy(repository)).isTrue();
        assertThat(AopUtils.isAopProxy(users)).isTrue();
        var create=create(ORGANIZATION); var draft=service.create(create); var publish=publish(draft); var result=service.publish(publish);
        var edit=new Save(create.assignmentId(),result.version(),UUID.randomUUID(),create.scope(),create.definition());
        var saved=service.save(edit);
        state.sourceAvailable=false;
        assertThat(service.draft(create.assignmentId()).captured()).isEqualTo(saved.captured());
        assertThat(service.current(create.assignmentId()).orElseThrow().captured()).isEqualTo(result.captured());
        assertThat(service.read(create.assignmentId(),result.captured().snapshot().id()).captured()).isEqualTo(result.captured());
        assertThat(service.create(create).replayed()).isTrue(); assertThat(service.save(edit).replayed()).isTrue();
        assertThat(service.publish(publish).replayed()).isTrue();
        assertThat(state.scoped.requests).extracting(AssignmentManagementAuthority.Context::action).containsAll(EnumSet.allOf(AssignmentManagementAuthority.Action.class));
        assertThat(state.scoped.requests).allSatisfy(c->{ assertThat(c.actorId()).isEqualTo(OWNER); assertThat(c.assignmentId()).isEqualTo(create.assignmentId()); assertThat(c.scope()).isEqualTo(create.scope()); });
        sql.update("DELETE FROM fixture_assignment_role_scopes WHERE scope_id=UUID_TO_BIN(?)",ORGANIZATION.toString());
        for(Runnable operation:List.<Runnable>of(()->service.create(create),()->service.save(edit),
                ()->service.draft(create.assignmentId()),()->service.current(create.assignmentId()),
                ()->service.read(create.assignmentId(),result.captured().snapshot().id()))) rejected(operation,UNAVAILABLE);
        rejected(()->service.publish(publish),FORBIDDEN);
        assertThat(count(create.assignmentId(),"assignment_publication_receipts")).isEqualTo(3);
        assertThat(count(create.assignmentId(),"assignment_versions")).isEqualTo(1);
        assertThat(state.isolations).containsOnly("READ-COMMITTED"); restoredPoolIsolation();
    }
    @Test void aStudentMembershipAndAGlobalTeacherRoleDoNotAuthorizeSchoolBCreation() {
        var b=create(SCHOOL_B); rejected(()->service.create(b),UNAVAILABLE);
        assertThat(state.sourceCalls).hasValue(0);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM assignments WHERE id=UUID_TO_BIN(?)",Integer.class,b.assignmentId().toString())).isZero();
        for(String table:List.of("assignment_drafts","assignment_versions","assignment_publication_heads","assignment_publication_receipts")) assertThat(count(b.assignmentId(),table)).isZero();
        assertThat(service.create(create(ORGANIZATION)).captured().snapshot().scope().organizationId()).isEqualTo(ORGANIZATION);
    }
    @Test void jdbcPublicationAndReceiptJoinTheJpaCallersRollback() throws Exception {
        var draft=service.create(create(ORGANIZATION)); var publish=publish(draft);
        var outer=new TransactionTemplate(manager); outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var success = publishMetrics("success");
        var rolledBack = publishMetrics("rolled_back");
        outer.executeWithoutResult(status->{
            var owner=entityManager.find(User.class,OWNER); owner.setDisplayName("Unrelated caller change"); entityManager.flush();
            assertThat(((Number)entityManager.createNativeQuery("SELECT CONNECTION_ID()").getSingleResult()).longValue())
                    .isEqualTo(sql.queryForObject("SELECT CONNECTION_ID()",Long.class));
            assertThat(service.publish(publish).replayed()).isFalse(); assertThat(entityManager.contains(owner)).isTrue();
            assertThat(count(publish.assignmentId(),"assignment_versions")).isEqualTo(1);
            assertThat(publishMetrics("success")).isEqualTo(success);
            assertThat(publishMetrics("rolled_back")).isEqualTo(rolledBack);
            status.setRollbackOnly();
        });
        assertThat(service.current(publish.assignmentId())).isEmpty();
        assertThat(count(publish.assignmentId(),"assignment_versions")).isZero();
        assertThat(count(publish.assignmentId(),"assignment_publication_receipts")).isEqualTo(1);
        assertThat(sql.queryForObject("SELECT display_name FROM users WHERE user_id=UUID_TO_BIN(?)",String.class,OWNER.toString())).isNull();
        assertThat(publishMetrics("success")).isEqualTo(success);
        assertThat(publishMetrics("rolled_back")).isEqualTo(rolledBack.plusOne());

        outer.executeWithoutResult(status -> {
            assertThat(service.publish(publish).replayed()).isFalse();
            assertThat(publishMetrics("success")).isEqualTo(success);
        });
        assertThat(publishMetrics("success")).isEqualTo(success.plusOne());
        assertThat(count(publish.assignmentId(), "assignment_versions")).isEqualTo(1);
        assertThat(count(publish.assignmentId(), "assignment_publication_receipts")).isEqualTo(2);

        var replayed = publishMetrics("replayed");
        outer.executeWithoutResult(status -> {
            assertThat(service.publish(publish).replayed()).isTrue();
            assertThat(publishMetrics("replayed")).isEqualTo(replayed);
        });
        assertThat(publishMetrics("replayed")).isEqualTo(replayed.plusOne());
        restoredPoolIsolation();
    }

    private PublishMetrics publishMetrics(String outcome) {
        return new PublishMetrics(metrics.counter("quizmaker.assignment.publication", "operation", "publish", "outcome", outcome).count(),
                metrics.timer("quizmaker.assignment.publication.duration", "operation", "publish", "outcome", outcome).count());
    }

    private record PublishMetrics(double count, long timings) {
        PublishMetrics plusOne() { return new PublishMetrics(count + 1, timings + 1); }
    }
    @Test void aReachedInsertFailureRollsBackThroughTheRepositoryAndJpaProxiesThenRetries() {
        var draft=service.create(create(ORGANIZATION)); var publish=publish(draft); var reached=new AtomicBoolean();
        JdbcAssignmentPublicationRepository target=AopTestUtils.getUltimateTargetObject(repository);
        doAnswer(invocation->{
            invocation.callRealMethod(); Captured capture=invocation.getArgument(0);
            if(capture.snapshot().status()==Status.PUBLISHED) {
                assertThat(count(publish.assignmentId(),"assignment_versions")).isEqualTo(1);
                reached.set(true); throw new AssignmentPublicationException(UNAVAILABLE);
            }
            return null;
        }).when(target).insert(any(Captured.class));
        rejected(()->service.publish(publish),UNAVAILABLE); assertThat(reached).isTrue();
        assertThat(service.current(publish.assignmentId())).isEmpty(); assertThat(count(publish.assignmentId(),"assignment_versions")).isZero();
        assertThat(count(publish.assignmentId(),"assignment_publication_receipts")).isEqualTo(1);
        doCallRealMethod().when(target).insert(any(Captured.class));
        assertThat(service.publish(publish).replayed()).isFalse(); assertThat(service.publish(publish).replayed()).isTrue();
    }
    @Test void methodSecurityDeniesUnauthenticatedEntryBeforeTheAuthorityBoundary() {
        var create=create(ORGANIZATION); SecurityContextHolder.clearContext();
        assertThatThrownBy(()->service.create(create)).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        assertThat(state.scoped.requests).isEmpty(); assertThat(state.sourceCalls).hasValue(0);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM assignments WHERE id=UUID_TO_BIN(?)",Integer.class,create.assignmentId().toString())).isZero();
    }
    @Test void incompatibleJpaCallersAreRejectedWithoutInvokingTheAuthorityBoundary() {
        var create=create(ORGANIZATION); var outer=new TransactionTemplate(manager);
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        outer.executeWithoutResult(status->rejected(()->service.create(create),UNSUPPORTED_TRANSACTION));
        assertThat(state.scoped.requests).isEmpty(); assertThat(state.sourceCalls).hasValue(0);
    }

    @Test
    void httpDraftLifecycleKeepsTheOriginalAcknowledgementAndPublishedSnapshot() throws Exception {
        var mvc = draftMvc();
        var initial = create(ORGANIZATION);
        var path = draftPath(initial.assignmentId());
        var body = draftCommand(initial);
        var created = mvc.perform(post(CREATE_DRAFT).contentType(MediaType.APPLICATION_JSON).content(body.toString()))
                .andExpect(status().isCreated()).andExpect(header().string("Location", path))
                .andExpect(jsonPath("$.version").value(1)).andExpect(jsonPath("$.draftNumber").value(1))
                .andExpect(jsonPath("$.ownerId").doesNotExist()).andExpect(jsonPath("$.designations").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertThat(service.current(initial.assignmentId())).isEmpty();
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(content().json(created));

        // A later published version is set up through the real separately owned writer.
        var published = service.publish(publish(service.draft(initial.assignmentId())));
        var edit = new Save(initial.assignmentId(), published.version(), UUID.randomUUID(), initial.scope(),
                draftWithLaterOpening());
        var replacement = draftCommand(edit);
        var saved = mvc.perform(put(path).contentType(MediaType.APPLICATION_JSON).content(replacement.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(3))
                .andExpect(jsonPath("$.draftNumber").value(2))
                .andExpect(jsonPath("$.configuration.availability.opensAt").value(TIME.plusSeconds(600).toString()))
                .andReturn().getResponse().getContentAsString();
        mvc.perform(put(path).contentType(MediaType.APPLICATION_JSON).content(replacement.toString()))
                .andExpect(status().isOk()).andExpect(content().json(saved));
        mvc.perform(post(CREATE_DRAFT).contentType(MediaType.APPLICATION_JSON).content(body.toString()))
                .andExpect(status().isCreated()).andExpect(content().json(created));
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(content().json(saved));

        mvc.perform(put(path).contentType(MediaType.APPLICATION_JSON)
                        .content(replacement.deepCopy().put("expectedVersion", 3).toString()))
                .andExpect(status().isConflict());
        mvc.perform(put(path).contentType(MediaType.APPLICATION_JSON)
                        .content(replacement.deepCopy().put("commandId", UUID.randomUUID().toString()).toString()))
                .andExpect(status().isConflict());
        assertThat(service.current(initial.assignmentId()).orElseThrow().captured()).isEqualTo(published.captured());
        assertThat(count(initial.assignmentId(), "assignment_drafts")).isEqualTo(2);
        assertThat(count(initial.assignmentId(), "assignment_publication_receipts")).isEqualTo(3);
        restoredPoolIsolation();
    }

    @Test
    void draftPublicationAndExactReplayBindPrivateValuesWithoutLoggingThem() throws Exception {
        var mvc = draftMvc();
        var initial = create(ORGANIZATION);
        var replacement = new Save(initial.assignmentId(), 1, UUID.randomUUID(), initial.scope(), draftWithLaterOpening());
        var publish = new Publish(initial.assignmentId(), 2, UUID.randomUUID());
        String path = draftPath(initial.assignmentId());
        var logger = (Logger) LoggerFactory.getLogger(StatementCreatorUtils.class);
        var previousLevel = logger.getLevel();
        boolean previousAdditivity = logger.isAdditive();
        var trace = new ListAppender<ILoggingEvent>();
        trace.start();
        logger.addAppender(trace);
        logger.setAdditive(false);
        logger.setLevel(Level.TRACE);
        try {
            mvc.perform(post(CREATE_DRAFT).contentType(MediaType.APPLICATION_JSON).content(draftCommand(initial).toString()))
                    .andExpect(status().isCreated());
            mvc.perform(put(path).contentType(MediaType.APPLICATION_JSON).content(draftCommand(replacement).toString()))
                    .andExpect(status().isOk());
            String acknowledgement = performPublish(mvc, publish).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            performPublish(mvc, publish).andExpect(status().isOk()).andExpect(content().json(acknowledgement));
        } finally {
            logger.setLevel(previousLevel);
            logger.setAdditive(previousAdditivity);
            logger.detachAppender(trace);
            trace.stop();
        }

        var stored = sql.query("""
                SELECT audience_members, participant_designations FROM assignment_drafts
                WHERE assignment_id=UUID_TO_BIN(?) ORDER BY version
                """, (row, number) -> List.of(row.getString(1), row.getString(2)), initial.assignmentId().toString());
        assertThat(stored).hasSize(2);
        for (var row : stored) {
            assertThat(mapper.readTree(row.get(0))).isEqualTo(mapper.createArrayNode().add(MEMBER.toString()));
            assertThat(mapper.readTree(row.get(1))).isEqualTo(mapper.createObjectNode().put(MEMBER.toString(), MEMBER_DESIGNATION));
        }
        var messages = trace.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(messages).anyMatch(message -> message.contains(initial.assignmentId().toString()));
        assertThat(messages).anyMatch(message -> message.contains("[private SQL text]"));
        for (String value : List.of(OWNER.toString(), initial.commandId().toString(), replacement.commandId().toString(),
                publish.commandId().toString(), MEMBER.toString(), MEMBER_DESIGNATION)) {
            assertThat(messages.stream().anyMatch(message -> message.contains(value)))
                    .as("Private identifiers and designations are absent from JDBC TRACE").isFalse();
        }
        assertThat(count(initial.assignmentId(), "assignment_versions")).isEqualTo(1);
        assertThat(count(initial.assignmentId(), "assignment_publication_receipts")).isEqualTo(3);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "{\"%s\":17}", "{\"%s\":true}", "{\"%s\":null}", "{\"%s\":[]}", "{\"%s\":{}}",
            "{\"%1$s\":\"First designation\", \"%1$S\":\"Second designation\"}"
    })
    void damagedStoredAudienceReturnsInternalErrorOnReadAndExactReplay(String jsonTemplate) throws Exception {
        var mvc = draftMvc();
        var initial = create(ORGANIZATION);
        String body = createDraftWithStoredDesignations(mvc, initial, jsonTemplate.formatted(MEMBER));
        var post = post(CREATE_DRAFT).contentType(MediaType.APPLICATION_JSON).content(body);

        assertAll(
                () -> mvc.perform(get(draftPath(initial.assignmentId()))).andExpect(status().isInternalServerError())
                        .andExpect(jsonPath("$.detail").value("The assignment draft could not be processed.")),
                () -> mvc.perform(post).andExpect(status().isInternalServerError())
                        .andExpect(jsonPath("$.detail").value("The assignment draft could not be processed.")),
                () -> assertThat(count(initial.assignmentId(), "assignment_drafts")).isEqualTo(1),
                () -> assertThat(count(initial.assignmentId(), "assignment_publication_receipts")).isEqualTo(1),
                () -> assertThat(state.sourceCalls).hasValue(1)
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"%s\":\"17\"}", "{\"%S\":\"17\"}"})
    void numericLookingTextRemainsAValidStoredDesignation(String jsonTemplate) throws Exception {
        var mvc = draftMvc();
        var initial = create(ORGANIZATION);
        String body = createDraftWithStoredDesignations(mvc, initial, jsonTemplate.formatted(MEMBER));
        mvc.perform(get(draftPath(initial.assignmentId()))).andExpect(status().isOk());
        mvc.perform(post(CREATE_DRAFT).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated());
        assertThat(service.draft(initial.assignmentId()).captured().designations()).containsExactlyEntriesOf(Map.of(MEMBER, "17"));
        assertThat(count(initial.assignmentId(), "assignment_drafts")).isEqualTo(1);
        assertThat(count(initial.assignmentId(), "assignment_publication_receipts")).isEqualTo(1);
    }

    private String createDraftWithStoredDesignations(MockMvc mvc, Save initial, String storedJson) throws Exception {
        String body = draftCommand(initial).toString();
        // Seed the exact stored JSON without removing the snapshot immutability guard.
        sql.execute("""
                CREATE TRIGGER fixture_assignment_missing_designation BEFORE INSERT ON assignment_drafts FOR EACH ROW
                SET NEW.participant_designations = IF(NEW.assignment_id = UUID_TO_BIN('%s'),
                    CAST('%s' AS JSON), NEW.participant_designations)
                """.formatted(initial.assignmentId(), storedJson));
        try {
            mvc.perform(post(CREATE_DRAFT).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated());
        } finally {
            sql.execute("DROP TRIGGER fixture_assignment_missing_designation");
        }
        String actualJson = sql.queryForObject("""
                SELECT participant_designations FROM assignment_drafts
                WHERE assignment_id=UUID_TO_BIN(?) AND JSON_LENGTH(audience_members)=1
                """, String.class, initial.assignmentId().toString());
        assertThat(mapper.readTree(actualJson)).isEqualTo(mapper.readTree(storedJson));
        return body;
    }

    @Test
    void countsEachDraftRejectionOnTheBoundaryThatHandledIt() throws Exception {
        var mvc = draftMvc();
        var initial = create(ORGANIZATION);
        var draft = service.create(initial);
        var rejectedCreate = create(ORGANIZATION);
        var rejectedEdit = new Save(initial.assignmentId(), draft.version(), UUID.randomUUID(), initial.scope(), initial.definition());
        var badReference = draftCommand(rejectedCreate);
        ((ObjectNode) badReference.get("configuration")).put("quizRevisionId", UUID.randomUUID().toString());
        double before = totalDraftMetricCount();
        double createBefore = draftMetricCount("create", "invalid_configuration");
        double editBefore = draftMetricCount("save", "invalid_configuration");
        double referenceBefore = draftMetricCount("create", "invalid_reference");

        mvc.perform(post(CREATE_DRAFT).contentType(MediaType.APPLICATION_JSON).content(emptyWindow(rejectedCreate)))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(put(draftPath(initial.assignmentId())).contentType(MediaType.APPLICATION_JSON).content(emptyWindow(rejectedEdit)))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(post(CREATE_DRAFT).contentType(MediaType.APPLICATION_JSON).content(badReference.toString()))
                .andExpect(status().isUnprocessableEntity());

        assertAll(
                () -> assertThat(draftMetricCount("create", "invalid_configuration") - createBefore).isEqualTo(1),
                () -> assertThat(draftMetricCount("save", "invalid_configuration") - editBefore).isEqualTo(1),
                () -> assertThat(draftMetricCount("create", "invalid_reference") - referenceBefore).isEqualTo(1),
                () -> assertThat(totalDraftMetricCount() - before).isEqualTo(3)
        );
        assertThat(service.draft(initial.assignmentId())).isEqualTo(draft);
        assertThat(count(rejectedCreate.assignmentId(), "assignment_publication_receipts")).isZero();
    }

    private String emptyWindow(Save command) {
        var body = draftCommand(command);
        var availability = (ObjectNode) body.at("/configuration/availability");
        availability.set("closesAt", availability.get("opensAt"));
        return body.toString();
    }

    private double draftMetricCount(String operation, String outcome) {
        return metrics.find(DRAFT_METRIC).tags("operation", operation, "outcome", outcome)
                .counters().stream().mapToDouble(Counter::count).sum();
    }

    private double totalDraftMetricCount() {
        return metrics.find(DRAFT_METRIC).counters().stream().mapToDouble(Counter::count).sum();
    }

    @Test
    void httpDenialsAndFailedWriteLeaveNoDraftOrReceiptAndAllowExactRetry() throws Exception {
        var mvc = draftMvc();
        var initial = create(ORGANIZATION);
        var path = draftPath(initial.assignmentId());
        var command = draftCommand(initial);
        var invalidSource = command.deepCopy();
        ((ObjectNode) invalidSource.get("configuration")).put("quizRevisionId", UUID.randomUUID().toString());
        mvc.perform(post(CREATE_DRAFT).contentType(MediaType.APPLICATION_JSON).content(invalidSource.toString()))
                .andExpect(status().isUnprocessableEntity());
        var wrongOrganization = draftCommand(create(SCHOOL_B)).put("assignmentId", initial.assignmentId().toString());
        mvc.perform(post(CREATE_DRAFT).contentType(MediaType.APPLICATION_JSON).content(wrongOrganization.toString()))
                .andExpect(status().isNotFound());
        assertThat(count(initial.assignmentId(), "assignment_publication_heads")).isZero();

        JdbcAssignmentPublicationRepository target = AopTestUtils.getUltimateTargetObject(repository);
        var reached = new AtomicBoolean();
        doAnswer(invocation -> {
            invocation.callRealMethod();
            assertThat(count(initial.assignmentId(), "assignment_drafts")).isEqualTo(1);
            reached.set(true);
            throw new IllegalStateException("Private backend diagnostic");
        }).when(target).insert(any(Captured.class));
        mvc.perform(post(CREATE_DRAFT).contentType(MediaType.APPLICATION_JSON).content(command.toString()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("Private backend diagnostic"))));
        assertThat(reached).isTrue();
        for (String table : List.of("assignment_drafts", "assignment_publication_heads", "assignment_publication_receipts")) {
            assertThat(count(initial.assignmentId(), table)).isZero();
        }
        doCallRealMethod().when(target).insert(any(Captured.class));
        mvc.perform(post(CREATE_DRAFT).contentType(MediaType.APPLICATION_JSON).content(command.toString()))
                .andExpect(status().isCreated());
        sql.update("""
                INSERT IGNORE INTO users(user_id,username,email,password)
                VALUES(UUID_TO_BIN(?),'other-author','other-author@example.invalid','not-a-login')
                """, OTHER_AUTHOR.toString());
        login("other-author");
        var denied = mvc.perform(get(path)).andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        var absent = mvc.perform(get(draftPath(UUID.randomUUID()))).andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString();
        for (String field : List.of("type", "title", "status", "detail")) {
            assertThat(mapper.readTree(denied).path(field)).isEqualTo(mapper.readTree(absent).path(field));
        }
        login("author");
        sql.update("DELETE FROM fixture_assignment_role_scopes WHERE scope_id=UUID_TO_BIN(?)", ORGANIZATION.toString());
        mvc.perform(get(path)).andExpect(status().isNotFound());
        mvc.perform(post(CREATE_DRAFT).contentType(MediaType.APPLICATION_JSON).content(command.toString()))
                .andExpect(status().isNotFound());
        assertThat(count(initial.assignmentId(), "assignment_drafts")).isEqualTo(1);
        assertThat(count(initial.assignmentId(), "assignment_publication_receipts")).isEqualTo(1);
        restoredPoolIsolation();
    }

    @Test
    void twoHttpReplacementsAtTheSameVersionSerializeWithOneCommittedEdit() throws Exception {
        var mvc = draftMvc();
        var initial = create(ORGANIZATION);
        var draft = service.create(initial);
        var edit = new Save(initial.assignmentId(), draft.version(), UUID.randomUUID(), initial.scope(), draftWithLaterOpening());
        var path = draftPath(initial.assignmentId());
        String first = draftCommand(edit).toString();
        String other = draftCommand(edit).put("commandId", UUID.randomUUID().toString()).toString();
        var inserted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        JdbcAssignmentPublicationRepository target = AopTestUtils.getUltimateTargetObject(repository);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            inserted.countDown();
            await(release);
            return null;
        }).when(target).insert(any(Captured.class));
        var workers = Executors.newFixedThreadPool(2);
        try {
            var winner = workers.submit(() -> replaceAsAuthor(mvc, path, first, 200));
            await(inserted);
            var peer = workers.submit(() -> replaceAsAuthor(mvc, path, other, 409));
            waitForHeadLockWait(sql, SCHEMA);
            release.countDown();
            String acknowledgement = winner.get(20, TimeUnit.SECONDS);
            peer.get(20, TimeUnit.SECONDS);
            mvc.perform(get(path)).andExpect(status().isOk()).andExpect(content().json(acknowledgement));
            assertThat(count(initial.assignmentId(), "assignment_drafts")).isEqualTo(2);
            assertThat(count(initial.assignmentId(), "assignment_publication_receipts")).isEqualTo(2);
        } finally {
            release.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
        restoredPoolIsolation();
    }

    private MockMvc draftMvc() {
        var json = new MappingJackson2HttpMessageConverter(mapper.copy().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS));
        return MockMvcBuilders.standaloneSetup(new AssignmentDraftController(service), new AssignmentPublishController(service))
                .setControllerAdvice(new AssignmentDraftErrorHandler(metrics), new AssignmentPublishErrorHandler(metrics))
                .setMessageConverters(json).build();
    }

    @Test
    void httpPublicationReplaysItsOriginalSummaryAfterASecondVersionIsPublished() throws Exception {
        var mvc = draftMvc();
        var initial = create(ORGANIZATION);
        mvc.perform(post(CREATE_DRAFT).contentType(MediaType.APPLICATION_JSON).content(draftCommand(initial).toString()))
                .andExpect(status().isCreated());
        UUID id = initial.assignmentId();
        var first = new Publish(id, 1, UUID.randomUUID());
        var firstResponse = performPublish(mvc, first).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2)).andExpect(jsonPath("$.publicationNumber").value(1))
                .andExpect(jsonPath("$.quizRevisionId").value(CONTENT.toString()))
                .andExpect(jsonPath("$.publishedAt").value(TIME.toString()))
                .andExpect(jsonPath("$.validationFindings").isEmpty())
                .andExpect(jsonPath("$.configuration").doesNotExist()).andExpect(jsonPath("$.designations").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        var firstVersion = service.current(id).orElseThrow().captured();
        assertThat(mapper.readTree(firstResponse).path("publicationId").asText()).isEqualTo(firstVersion.snapshot().id().toString());

        performPublish(mvc, new Publish(id, 1, UUID.randomUUID())).andExpect(status().isConflict());
        performPublish(mvc, new Publish(id, 2, first.commandId())).andExpect(status().isConflict());
        performPublish(mvc, new Publish(id, 2, UUID.randomUUID())).andExpect(status().isOk())
                .andExpect(content().json(firstResponse));
        var edited = service.save(new Save(id, 2, UUID.randomUUID(), initial.scope(), draftWithLaterOpening()));
        performPublish(mvc, publish(edited)).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(4)).andExpect(jsonPath("$.publicationNumber").value(2));
        performPublish(mvc, first).andExpect(status().isOk()).andExpect(content().json(firstResponse));
        assertThat(service.read(id, firstVersion.snapshot().id()).captured()).isEqualTo(firstVersion);
        assertThat(service.current(id).orElseThrow().captured().snapshot().definition()).isEqualTo(draftWithLaterOpening());
        assertThat(count(id, "assignment_versions")).isEqualTo(2);
        assertThat(count(id, "assignment_publication_receipts")).isEqualTo(5);
    }

    @Test
    void httpPublicationDeniesForeignOwnersWrongScopeAndRevokedRightsBeforeWriting() throws Exception {
        var mvc = draftMvc();
        var draft = service.create(create(ORGANIZATION));
        var command = publish(draft);
        UUID id = command.assignmentId();
        sql.update("""
                INSERT IGNORE INTO users(user_id,username,email,password)
                VALUES(UUID_TO_BIN(?),'other-author','other-author@example.invalid','not-a-login')
                """, OTHER_AUTHOR.toString());
        login("other-author");
        var denied = performPublish(mvc, command).andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        var absent = performPublish(mvc, new Publish(UUID.randomUUID(), 1, UUID.randomUUID()))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        for (String field : List.of("type", "status", "title", "detail")) {
            assertThat(mapper.readTree(denied).path(field)).isEqualTo(mapper.readTree(absent).path(field));
        }
        login("author");
        state.memberships.remove(ORGANIZATION);
        performPublish(mvc, command).andExpect(status().isNotFound());
        state.memberships.add(ORGANIZATION);
        state.sourceAvailable = false;
        performPublish(mvc, command).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.validationFindings[0]").value("INVALID_REFERENCE"));
        assertThat(service.current(id)).isEmpty();
        assertThat(count(id, "assignment_versions")).isZero();
        assertThat(count(id, "assignment_publication_receipts")).isEqualTo(1);

        state.sourceAvailable = true;
        performPublish(mvc, command).andExpect(status().isOk());
        sql.update("DELETE FROM fixture_assignment_role_scopes WHERE scope_id=UUID_TO_BIN(?)", ORGANIZATION.toString());
        performPublish(mvc, command).andExpect(status().isForbidden());
        performPublish(mvc, new Publish(id, 2, UUID.randomUUID())).andExpect(status().isForbidden());
        assertThat(count(id, "assignment_versions")).isEqualTo(1);
        assertThat(count(id, "assignment_publication_receipts")).isEqualTo(2);
    }

    @Test
    void httpPublicationRejectsAnAssignmentIdWithAShortenedUuidSegmentWithoutWriting() throws Exception {
        var mvc = draftMvc();
        var initial = create(ORGANIZATION);
        UUID id = UUID.fromString("00" + UUID.randomUUID().toString().substring(2));
        var draft = service.create(new Save(id, 0, initial.commandId(), initial.scope(), initial.definition()));
        var publish = publish(draft);

        mvc.perform(post("/api/v1/assignments/{assignmentId}/publish", id.toString().substring(2))
                        .header("Idempotency-Key", publish.commandId()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":1}"))
                .andExpect(status().isBadRequest());
        assertThat(service.current(id)).isEmpty();
        assertThat(service.draft(id).version()).isEqualTo(1);
        assertThat(count(id, "assignment_versions")).isZero();
        assertThat(count(id, "assignment_publication_receipts")).isEqualTo(1);

        performPublish(mvc, publish).andExpect(status().isOk());
        assertThat(count(id, "assignment_versions")).isEqualTo(1);
        assertThat(count(id, "assignment_publication_receipts")).isEqualTo(2);
    }

    @Test
    void httpPublicationReportsReachedInsertFailureAndAllowsTheSameCommandToSucceed() throws Exception {
        var mvc = draftMvc();
        var command = publish(service.create(create(ORGANIZATION)));
        UUID id = command.assignmentId();
        var reached = new AtomicBoolean();
        JdbcAssignmentPublicationRepository target = AopTestUtils.getUltimateTargetObject(repository);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            assertThat(count(id, "assignment_versions")).isEqualTo(1);
            reached.set(true);
            throw new IllegalStateException("Synthetic insert fault");
        }).when(target).insert(any(Captured.class));
        performPublish(mvc, command).andExpect(status().isServiceUnavailable())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Synthetic insert fault"))));
        assertThat(reached).isTrue();
        assertThat(service.current(id)).isEmpty();
        assertThat(service.draft(id).version()).isEqualTo(1);
        assertThat(count(id, "assignment_versions")).isZero();
        assertThat(count(id, "assignment_publication_receipts")).isEqualTo(1);

        doCallRealMethod().when(target).insert(any(Captured.class));
        performPublish(mvc, command).andExpect(status().isOk());
        performPublish(mvc, command).andExpect(status().isOk());
        assertThat(count(id, "assignment_versions")).isEqualTo(1);
        assertThat(count(id, "assignment_publication_receipts")).isEqualTo(2);
        restoredPoolIsolation();
    }

    private ResultActions performPublish(MockMvc mvc, Publish command) throws Exception {
        return mvc.perform(post("/api/v1/assignments/{assignmentId}/publish", command.assignmentId())
                .header("Idempotency-Key", command.commandId().toString()).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.createObjectNode().put("expectedVersion", command.expectedVersion()).toString()));
    }

    private static String replaceAsAuthor(MockMvc mvc, String path, String body, int status) throws Exception {
        login("author");
        try {
            return mvc.perform(put(path).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().is(status)).andReturn().getResponse().getContentAsString();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private ObjectNode draftCommand(Save draft) {
        ObjectNode configuration = mapper.valueToTree(draft.definition());
        configuration.set("scope", mapper.valueToTree(draft.scope()));
        var policy = (ObjectNode) configuration.get("policy");
        var preset = policy.remove("preset");
        policy.put("presetId", preset.path("id").asText());
        policy.put("presetVersion", preset.path("version").asInt());
        var availability = (ObjectNode) configuration.get("availability");
        availability.put("opensAt", draft.definition().availability().opensAt().toString());
        availability.put("closesAt", draft.definition().availability().closesAt().toString());
        var body = mapper.createObjectNode().put("commandId", draft.commandId().toString());
        if (draft.expectedVersion() == 0) body.put("assignmentId", draft.assignmentId().toString());
        else body.put("expectedVersion", draft.expectedVersion());
        return body.set("configuration", configuration);
    }

    private static Definition draftWithLaterOpening() {
        var initial = definition();
        return new Definition(initial.quizRevisionId(), initial.contentSchemaVersion(), initial.policy(), initial.audience(),
                new Availability(TIME.plusSeconds(600), initial.availability().closesAt()), initial.capacity(), initial.guests());
    }

    private static String draftPath(UUID id) {
        return "/api/v1/assignments/" + id + "/draft";
    }
}
