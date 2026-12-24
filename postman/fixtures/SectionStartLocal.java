import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import uk.gegc.quizmaker.QuizMakerApplication;
import uk.gegc.quizmaker.features.attempt.application.AttemptPolicyResolver;
import uk.gegc.quizmaker.features.attempt.application.SectionExecutionPolicyService;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.DeliveryMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.NavigationMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.NavigationPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.NavigationRules;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.BuiltInPracticePreset;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.*;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.GlobalPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.TimeoutScope;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy;
import uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService;
import uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Prepares the internal policy and contract bindings for an existing synthetic publication. */
public final class SectionStartLocal {
    public static void main(String[] args) {
        String url = System.getenv("SPRING_DATASOURCE_URL");
        if (args.length != 4 || url == null || !url.matches("jdbc:mysql://mysql:3306/quizmaker_(?:1079|suite)_[a-f0-9]{12}\\?.+")) {
            throw new IllegalStateException("A disposable section start catalog and its fixture references are required.");
        }
        var quiz = UUID.fromString(args[0]);
        var owner = UUID.fromString(args[1]);
        var revisionId = UUID.fromString(args[3]);
        try (var app = new SpringApplicationBuilder(QuizMakerApplication.class).run(
                "--spring.config.additional-location=file:/app/config/application-local.properties",
                "--spring.flyway.enabled=false", "--quizmaker.attempts.practice-flow-enabled=false",
                "--quizmaker.attempt-expiry.enabled=false",
                "--server.port=0", "--management.server.port=0")) {
            var sql = app.getBean(JdbcTemplate.class);
            if (!Boolean.TRUE.equals(sql.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM quizzes q JOIN users u ON q.creator_id=u.user_id
                        JOIN quiz_revisions r ON r.quiz_id=q.quiz_id AND r.owner_id=u.user_id
                        WHERE q.quiz_id=UUID_TO_BIN(?) AND u.user_id=UUID_TO_BIN(?) AND u.username=?
                          AND r.id=UUID_TO_BIN(?) AND q.title LIKE 'Local section start %')
                    """, Boolean.class, quiz.toString(), owner.toString(), args[2], revisionId.toString()))) {
                throw new IllegalStateException("The prepared section fixture publication is missing.");
            }
            var principal = org.springframework.security.core.userdetails.User.withUsername(args[2])
                    .password("unused-local-fixture-value").authorities(List.of()).build();
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));

            var revision = app.getBean(QuizRevisionRepository.class).findById(owner, revisionId).orElseThrow();
            app.getBean(QuestionRevisionContractService.class).bind(owner, revisionId,
                    revision.items().stream().map(item -> SupportedQuestionContracts.binding(item.question())).toList());
            var navigation = new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, false, false));
            var delivery = DeliveryMode.ONE_AT_A_TIME;
            var allowed = new AllowedChoices(Set.of(), Set.of(), Set.of(), Set.of(navigation), Set.of(delivery));
            var authored = new SourceOverrides(OverrideSource.AUTHOR, 1, allowed,
                    List.of(new NavigationChoice(navigation), new DeliveryChoice(delivery)));
            var base = app.getBean(AttemptPolicyResolver.class).resolveSectionBase(revision, BuiltInPracticePreset.REFERENCE,
                    List.of(authored));
            var settings = new SectionExecutionPolicyService.Settings(SectionExecutionPolicy.VERSION,
                    new GlobalPolicy(base, true, Duration.ofMinutes(10), null, TimeoutScope.CLOSE_SECTION),
                    SectionExecutionPolicy.CompletionMode.SUBMIT_SECTION, List.of());
            var saved = app.getBean(SectionExecutionPolicyService.class).publish(
                    new SectionExecutionPolicyService.Command(quiz, revisionId, UUID.randomUUID(), settings));
            System.out.println("SECTION_START_POLICY " + saved.id());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
