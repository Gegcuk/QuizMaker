import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.time.Clock;
import java.time.temporal.ChronoUnit;

import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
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
            if (scope.kind() != ScopeKind.PERSONAL || definition.audience().memberIds().size() != 1) {
                throw new AssignmentPublicationException(INVALID_REFERENCE);
            }
            UUID member = definition.audience().memberIds().get(0);
            boolean verified = !sql.query("""
                    SELECT 1 FROM fixture_scenario_scope f
                    JOIN quiz_revisions r ON r.id=f.revision_id AND r.owner_id=f.author_id
                    WHERE f.author_id=UUID_TO_BIN(?) AND f.revision_id=UUID_TO_BIN(?)
                        AND f.roster_id=UUID_TO_BIN(?) AND f.member_id=UUID_TO_BIN(?) FOR SHARE
                    """, (row, index) -> true, actor.toString(), definition.quizRevisionId().toString(),
                    definition.audience().sourceVersionId().toString(), member.toString()).isEmpty();
            if (!verified) throw new AssignmentPublicationException(INVALID_REFERENCE);
            return Map.of(member, "Local scenario learner");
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
