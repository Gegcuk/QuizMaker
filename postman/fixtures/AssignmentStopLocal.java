import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import uk.gegc.quizmaker.QuizMakerApplication;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAdministrationAuthority;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAdministration.AccessEntry;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;

@Configuration(proxyBeanMethods = false)
public class AssignmentStopLocal {
    public static void main(String[] args) {
        String url = System.getenv("SPRING_DATASOURCE_URL");
        if (url == null || !url.matches("jdbc:mysql://mysql:3306/quizmaker_798_[a-f0-9]{12}\\?.+"))
            throw new IllegalStateException("A disposable QuizMaker #798 catalog is required.");
        new SpringApplicationBuilder(QuizMakerApplication.class, AssignmentStopLocal.class).run(args);
    }

    @Bean
    AssignmentAdministrationAuthority fixtureStopAuthority(Clock clock) {
        UUID scope = UUID.fromString(System.getenv("QUIZMAKER_798_FIXTURE_SCOPE"));
        return new AssignmentAdministrationAuthority() {
            @Override public boolean allows(Head head, UUID actor, PermissionName permission) {
                return scope.equals(head.scope().organizationId()) && head.ownerId().equals(actor)
                        && permission == PermissionName.ASSIGNMENT_REVOKE;
            }

            @Override public Set<UUID> lockEligibleUsers(Head head, Set<UUID> candidates) {
                return scope.equals(head.scope().organizationId()) && candidates.contains(head.ownerId())
                        ? Set.of(head.ownerId()) : Set.of();
            }

            @Override public List<AccessEntry> independentGrants(Head head, UUID after, int limit) {
                return List.of();
            }

            @Override public AuditPolicy auditPolicy(Head head) {
                return new AuditPolicy(scope, 1, clock.instant().plusSeconds(3600));
            }
        };
    }
}
