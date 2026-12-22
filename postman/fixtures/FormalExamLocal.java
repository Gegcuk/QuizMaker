import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import uk.gegc.quizmaker.QuizMakerApplication;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAdministrationAuthority;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAdministration.AccessEntry;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPracticeSourceRepository;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;

@Configuration(proxyBeanMethods = false)
@Import(AssignedScenarioLocal.class)
public class FormalExamLocal {
    public static void main(String[] args) {
        String url = System.getenv("SPRING_DATASOURCE_URL");
        if (url == null || !url.matches("jdbc:mysql://mysql:3306/quizmaker_668_[a-f0-9]{12}\\?.+")) {
            throw new IllegalStateException("A disposable QuizMaker #668 catalog is required.");
        }
        new SpringApplicationBuilder(QuizMakerApplication.class, FormalExamLocal.class).run(args);
    }

    @Bean
    @ConditionalOnExpression("${quizmaker.assignments.deadline-extensions-enabled:false} || "
            + "${quizmaker.assignments.attempt-adjustments-enabled:false}")
    AssignmentAdministrationAuthority administrationFixtureAuthority(JdbcTemplate sql, QuizPracticeSourceRepository actors, Clock clock) {
        UUID installation = UUID.randomUUID();
        return new AssignmentAdministrationAuthority() {
            @Override public boolean allows(Head head, UUID actor, PermissionName permission) {
                return head.ownerId().equals(actor) && actors.lockPermissions(actor).contains(permission.name());
            }

            @Override public Set<UUID> lockEligibleUsers(Head head, Set<UUID> candidates) {
                return sql.query("""
                        SELECT BIN_TO_UUID(author_id),BIN_TO_UUID(member_id) FROM fixture_scenario_scope
                        WHERE assignment_id=UUID_TO_BIN(?) AND author_id=UUID_TO_BIN(?) FOR SHARE
                        """, (row, index) -> Set.of(UUID.fromString(row.getString(1)), UUID.fromString(row.getString(2))),
                        head.assignmentId().toString(), head.ownerId().toString()).stream().flatMap(Set::stream)
                        .filter(candidates::contains).collect(java.util.stream.Collectors.toUnmodifiableSet());
            }

            @Override public List<AccessEntry> independentGrants(Head head, UUID after, int limit) {
                return List.of();
            }

            @Override public AuditPolicy auditPolicy(Head head) {
                return new AuditPolicy(installation, 1, clock.instant().plusSeconds(3600));
            }
        };
    }
}
