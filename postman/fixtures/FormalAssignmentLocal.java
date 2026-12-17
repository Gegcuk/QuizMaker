import java.util.Map;
import java.util.UUID;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import uk.gegc.quizmaker.QuizMakerApplication;
import uk.gegc.quizmaker.features.assignment.application.AssignmentManagementAuthority;
import uk.gegc.quizmaker.features.assignment.application.AssignmentSourceVerifier;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.ScopeKind;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.INVALID_REFERENCE;

@Configuration(proxyBeanMethods = false)
public class FormalAssignmentLocal {
    public static void main(String[] args) {
        String url = System.getenv("SPRING_DATASOURCE_URL");
        if (url == null || !url.matches("jdbc:mysql://mysql:3306/quizmaker_1066_[a-f0-9]{12}\\?.+")) {
            throw new IllegalStateException("A disposable QuizMaker #1066 catalog is required.");
        }
        new SpringApplicationBuilder(QuizMakerApplication.class, FormalAssignmentLocal.class).run(args);
    }

    @Bean
    AssignmentManagementAuthority fixtureManagement(JdbcTemplate sql) {
        return context -> context.scope().kind() == ScopeKind.PERSONAL && !sql.query("""
                SELECT 1 FROM fixture_formal_scope
                WHERE assignment_id=UUID_TO_BIN(?) AND author_id=UUID_TO_BIN(?) FOR SHARE
                """, (row, index) -> row.getInt(1), context.assignmentId().toString(), context.actorId().toString()).isEmpty();
    }

    @Bean
    AssignmentSourceVerifier fixtureSource(JdbcTemplate sql) {
        return (actor, scope, definition) -> {
            var roster = sql.query("""
                    SELECT BIN_TO_UUID(s.member_id), BIN_TO_UUID(s.audience_id)
                    FROM fixture_formal_scope s JOIN quiz_revisions q ON q.id=s.revision_id
                    WHERE s.author_id=UUID_TO_BIN(?) AND s.revision_id=UUID_TO_BIN(?) AND q.owner_id=s.author_id FOR SHARE
                    """, (row, index) -> new Entry(UUID.fromString(row.getString(1)), UUID.fromString(row.getString(2))),
                    actor.toString(), definition.quizRevisionId().toString());
            if (scope.kind() != ScopeKind.PERSONAL || roster.size() != 1
                    || !definition.audience().sourceVersionId().equals(roster.get(0).audience())
                    || !definition.audience().memberIds().equals(java.util.List.of(roster.get(0).member()))) {
                throw new AssignmentPublicationException(INVALID_REFERENCE);
            }
            return Map.of(roster.get(0).member(), "Local participant");
        };
    }

    private record Entry(UUID member, UUID audience) { }
}
