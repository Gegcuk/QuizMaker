import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPracticeSourceRepository;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import uk.gegc.quizmaker.QuizMakerApplication;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAdministrationAuthority;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAdministration.AccessEntry;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;

/** Compose existing local fixture adapters without including them in the application JAR. */
@Configuration(proxyBeanMethods = false)
@Import({AssignedScenarioLocal.class, RecordingUploadLocal.class, GenerationStartAllowanceLocal.class})
public class SuiteLocal {
    public static void main(String[] args) {
        String catalog = System.getenv("QUIZMAKER_SUITE_CATALOG");
        if (catalog == null || !catalog.matches("quizmaker_suite_[a-f0-9]{12}")
                || !"local".equals(System.getenv("SPRING_PROFILES_ACTIVE"))
                || !System.getenv("SPRING_DATASOURCE_URL").startsWith("jdbc:mysql://mysql:3306/" + catalog + "?")) {
            throw new IllegalStateException("A disposable QuizMaker localhost suite catalog is required.");
        }
        new SpringApplicationBuilder(QuizMakerApplication.class, SuiteLocal.class).run(args);
    }

    @Bean
    AssignmentAdministrationAuthority suiteAdministration(
            JdbcTemplate sql, QuizPracticeSourceRepository actors, Clock clock) {
        var exams = new FormalExamLocal().administrationFixtureAuthority(sql, actors, clock);
        var stops = new AssignmentStopLocal().fixtureStopAuthority(clock);
        return new AssignmentAdministrationAuthority() {
            private AssignmentAdministrationAuthority forHead(Head head) {
                return head.scope().organizationId() == null ? exams : stops;
            }

            @Override public boolean allows(Head head, UUID actor, PermissionName permission) {
                return forHead(head).allows(head, actor, permission);
            }

            @Override public Set<UUID> lockEligibleUsers(Head head, Set<UUID> candidates) {
                return forHead(head).lockEligibleUsers(head, candidates);
            }

            @Override public List<AccessEntry> independentGrants(Head head, UUID after, int limit) {
                return forHead(head).independentGrants(head, after, limit);
            }

            @Override public AuditPolicy auditPolicy(Head head) {
                return forHead(head).auditPolicy(head);
            }
        };
    }
}
