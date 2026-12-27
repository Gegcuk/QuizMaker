import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.time.Clock;
import java.time.temporal.ChronoUnit;

import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.QuizMakerApplication;
import uk.gegc.quizmaker.features.assignment.application.AssignmentManagementAuthority;
import uk.gegc.quizmaker.features.assignment.application.AssignmentParticipantAuthority;
import uk.gegc.quizmaker.features.assignment.application.AssignmentSourceVerifier;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.ScopeKind;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Binding;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Verification;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionAuthority;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.Purpose;
import uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService;
import uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.application.QuizScenarioRevisionService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraph;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizScenarioAuthoringRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPracticeSourceRepository;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.INVALID_REFERENCE;

@Configuration(proxyBeanMethods = false)
public class AssignedScenarioLocal {
    public static void main(String[] args) {
        String url = System.getenv("SPRING_DATASOURCE_URL");
        if (url == null || !url.matches("jdbc:mysql://mysql:3306/quizmaker_1075_[a-f0-9]{12}\\?.+")) {
            throw new IllegalStateException("A disposable QuizMaker #1075 catalog is required.");
        }
        new SpringApplicationBuilder(QuizMakerApplication.class, AssignedScenarioLocal.class).run(args);
    }

    @Bean
    @ConditionalOnProperty(name = "quizmaker.fixture.retained-scenario.enabled", havingValue = "true")
    ApplicationRunner retainedScenario(JdbcTemplate sql, Environment environment, Clock clock,
            QuizScenarioRevisionService publications, QuestionRevisionContractService contracts,
            QuizScenarioAuthoringRepository authorReceipts, PlatformTransactionManager transactions) {
        // A historical graph can contain a later item that today's authoring API rejects.
        return args -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var source = UUID.fromString(environment.getRequiredProperty("quizmaker.fixture.retained-scenario.source"));
            var revision = UUID.fromString(environment.getRequiredProperty("quizmaker.fixture.retained-scenario.revision"));
            var access = sql.queryForMap("""
                    SELECT BIN_TO_UUID(r.quiz_id) AS quiz, BIN_TO_UUID(r.owner_id) AS owner
                    FROM quiz_revisions r JOIN fixture_scenario_scope s ON s.revision_id=r.id AND s.author_id=r.owner_id
                    WHERE r.id=UUID_TO_BIN(?)
                    """, source.toString());
            var quiz = UUID.fromString((String) access.get("quiz"));
            var owner = UUID.fromString((String) access.get("owner"));
            var opening = retainedItem(0, "The retained scenario can open", null, clock);
            var unsupported = retainedItem(1, "A historical item has an attachment",
                    "https://example.invalid/fixture.png", clock);
            var entry = UUID.randomUUID();
            var next = UUID.randomUUID();
            var terminal = UUID.randomUUID();
            var items = List.of(opening, unsupported);
            var graph = new ScenarioGraph(1, entry, List.of(
                    new ScenarioGraph.Node(entry, 0, ScenarioGraph.NodeType.ITEM, opening.id()),
                    new ScenarioGraph.Node(next, 1, ScenarioGraph.NodeType.ITEM, unsupported.id()),
                    new ScenarioGraph.Node(terminal, 2, ScenarioGraph.NodeType.TERMINAL, null)), List.of(
                    new ScenarioGraph.Edge(UUID.randomUUID(), entry, next, 1, ScenarioGraph.EdgeType.CONDITIONAL, 1,
                            "{\"operator\":\"SCORE_IS\",\"value\":\"FULL_CREDIT\"}"),
                    new ScenarioGraph.Edge(UUID.randomUUID(), entry, terminal, 0, ScenarioGraph.EdgeType.DEFAULT, null, null),
                    new ScenarioGraph.Edge(UUID.randomUUID(), next, terminal, 0, ScenarioGraph.EdgeType.DEFAULT, null, null)));
            var retained = new QuizRevision(revision, quiz, owner, 4, "Retained media fixture", null, clock.instant(),
                    items, List.of(), List.of(), graph);
            publications.publish(owner, retained);
            contracts.bindPublication(owner, revision,
                    items.stream().map(item -> SupportedQuestionContracts.binding(item.question())).toList());
            // This synthetic author receipt is used only for admission, never for author-command replay.
            authorReceipts.record(quiz, owner, UUID.randomUUID(), new QuizScenarioAuthoringRepository.Receipt(revision, new byte[32]));
        });
    }

    private static QuizRevision.Item retainedItem(int position, String prompt, String attachment, Clock clock) {
        var question = new QuestionRevision(UUID.randomUUID(), UUID.randomUUID(), 1, QuestionType.TRUE_FALSE,
                Difficulty.EASY, prompt, "{\"answer\":true}", null, null, attachment, null, clock.instant(), List.of());
        return new QuizRevision.Item(UUID.randomUUID(), position, question);
    }

    @Bean
    AssignmentManagementAuthority fixtureManagement(JdbcTemplate sql, QuizPracticeSourceRepository users) {
        return context -> context.scope().kind() == ScopeKind.PERSONAL
                && users.lockPermissions(context.actorId()).contains(context.action().permission().name())
                && !sql.query("""
                SELECT 1 FROM fixture_scenario_scope WHERE assignment_id=UUID_TO_BIN(?)
                    AND author_id=UUID_TO_BIN(?) FOR SHARE
                """, (row, index) -> true, context.assignmentId().toString(), context.actorId().toString()).isEmpty();
    }

    @Bean
    AssignmentSourceVerifier fixtureSource(JdbcTemplate sql) {
        return (actor, scope, definition) -> {
            var members = definition.audience().memberIds();
            if (scope.kind() != ScopeKind.PERSONAL || members.isEmpty()) {
                throw new AssignmentPublicationException(INVALID_REFERENCE);
            }
            var roster = sql.query("""
                    SELECT BIN_TO_UUID(f.member_id) FROM fixture_scenario_scope f
                    JOIN quiz_revisions r ON r.id=f.revision_id AND r.owner_id=f.author_id
                    WHERE f.author_id=UUID_TO_BIN(?) AND f.revision_id=UUID_TO_BIN(?)
                        AND f.roster_id=UUID_TO_BIN(?) FOR SHARE
                    """, (row, index) -> UUID.fromString(row.getString(1)), actor.toString(),
                    definition.quizRevisionId().toString(), definition.audience().sourceVersionId().toString());
            if (roster.size() != members.size() || !Set.copyOf(roster).equals(Set.copyOf(members))) {
                throw new AssignmentPublicationException(INVALID_REFERENCE);
            }
            return roster.stream().collect(Collectors.toUnmodifiableMap(member -> member, member -> "Local scenario learner"));
        };
    }

    @Bean
    ScenarioInspectionAuthority fixtureInspection(JdbcTemplate sql, Clock clock) {
        var installation = UUID.fromString("10770000-0000-4000-8000-000000000001");
        return new ScenarioInspectionAuthority() {
            private Grant grant() {
                return new Grant(installation, null, Purpose.DISPUTE, clock.instant().plus(90, ChronoUnit.DAYS), false);
            }

            @Override public Optional<Grant> graph(UUID actor, UUID quiz, UUID revision) {
                // Production inspection still checks the current author and source rights.
                return Optional.of(grant());
            }

            @Override public Optional<Grant> history(UUID actor, UUID quiz, UUID revision, UUID assignment,
                    UUID publication, UUID organization, UUID learner, UUID attempt) {
                if (organization != null) return Optional.empty();
                return sql.query("""
                        SELECT 1 FROM fixture_scenario_history_grant g
                        JOIN fixture_scenario_scope s ON s.assignment_id=g.assignment_id
                        WHERE g.assignment_id=UUID_TO_BIN(?) AND g.actor_id=UUID_TO_BIN(?)
                          AND s.member_id=UUID_TO_BIN(?) AND s.revision_id=UUID_TO_BIN(?) FOR SHARE
                        """, (row, index) -> grant(), assignment.toString(), actor.toString(), learner.toString(),
                        revision.toString()).stream().findFirst();
            }
        };
    }

    @Bean
    AssignmentParticipantAuthority fixtureParticipant(JdbcTemplate sql, QuizPracticeSourceRepository users) {
        return new AssignmentParticipantAuthority() {
            @Override public Access lockAccess(Binding binding, UUID revision) {
                var granted = lockAttemptAccess(binding, revision, PermissionName.ATTEMPT_CREATE);
                return granted == null ? null : granted.access();
            }

            @Override public AttemptAccess lockAttemptAccess(Binding binding, UUID revision, PermissionName required) {
                if (binding.scope().kind() != ScopeKind.PERSONAL) return null;
                var permissions = users.lockPermissions(binding.subjectId());
                if (!permissions.contains(required.name()) || sql.query("""
                        SELECT 1 FROM fixture_scenario_scope WHERE assignment_id=UUID_TO_BIN(?)
                            AND author_id=UUID_TO_BIN(?) AND revision_id=UUID_TO_BIN(?)
                            AND member_id=UUID_TO_BIN(?) FOR SHARE
                        """, (row, index) -> true, binding.assignmentId().toString(), binding.ownerId().toString(),
                        revision.toString(), binding.subjectId().toString()).isEmpty()) return null;
                return new AttemptAccess(new Access(Verification.VERIFIED, Verification.VERIFIED, Verification.NOT_APPLICABLE),
                        permissions.contains(PermissionName.ATTEMPT_CREATE.name()));
            }
        };
    }
}
