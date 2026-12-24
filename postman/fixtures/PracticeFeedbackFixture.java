import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.TaskManagementConfigUtils;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import uk.gegc.quizmaker.QuizMakerApplication;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.BuiltInPracticePreset;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.LegacyPracticeRequest;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.question.application.PublishedQuestionContractService;
import java.util.List;
import java.util.UUID;

/** Prepares #701 bindings and, for #605 only, starts a real #600 attempt in the disposable local catalog. */
public final class PracticeFeedbackFixture {
    public static void main(String[] args) {
        String catalog = args[0];
        boolean suite = catalog.matches("quizmaker_suite_[a-f0-9]{12}") && catalog.equals(System.getenv("QUIZMAKER_SUITE_CATALOG"));
        boolean publicPractice = catalog.matches("quizmaker609[a-f0-9]{12}")
                || (suite && args.length == 6 && "public".equals(args[5]));
        if (!(suite || publicPractice || catalog.matches("quizmaker605[a-f0-9]{12}")) || !System.getenv("SPRING_DATASOURCE_URL")
                .startsWith("jdbc:mysql://mysql:3306/" + catalog + "?"))
            throw new IllegalStateException("A disposable practice fixture catalog is required.");
        var quiz = UUID.fromString(args[1]);
        var revision = UUID.fromString(args[2]);
        try (var app = new SpringApplicationBuilder(QuizMakerApplication.class, FixtureOnly.class).run(
                "--spring.config.additional-location=file:/app/config/application-local.properties",
                "--spring.flyway.enabled=false", "--server.port=0", "--management.server.port=0")) {
            if (!catalog.equals(app.getBean(JdbcTemplate.class).queryForObject("SELECT DATABASE()", String.class)))
                throw new IllegalStateException("Unexpected catalog.");
            var principal = new org.springframework.security.core.userdetails.User(args[4], "", List.of());
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(principal, null, List.of()));
            app.getBean(PublishedQuestionContractService.class).bind(quiz, revision);
            if (publicPractice) {
                System.out.println("Q609_BOUND");
                return;
            }
            var command = new AttemptStartService.Command(1, quiz,
                    new ContentPolicy(revision, 1, FormMode.PRECOMPUTED, SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED),
                    Long.parseLong(args[3]), CommandReceipt.Key.from("local-q605-" + UUID.randomUUID()),
                    BuiltInPracticePreset.REFERENCE, LegacyPracticeRequest.LaunchContext.ORDINARY,
                    "ALL_AT_ONCE", AnswerOrder.AUTHORED);
            System.out.println("Q605_ATTEMPT " + app.getBean(AttemptStartService.class).start(command).attemptId());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class FixtureOnly {
        @Bean static BeanFactoryPostProcessor disableBackgroundWork() {
            return factory -> {
                var registry = (BeanDefinitionRegistry) factory;
                for (String name : List.of(TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME,
                        "dataInitializer", "billingDataInitializer")) {
                    if (registry.containsBeanDefinition(name)) registry.removeBeanDefinition(name);
                }
            };
        }
    }
}
