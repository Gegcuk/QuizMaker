import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import uk.gegc.quizmaker.QuizMakerApplication;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.BuiltInPracticePreset;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.LegacyPracticeRequest;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.question.application.PublishedQuestionContractService;

import java.util.List;
import java.util.UUID;

/** Bind real publications. Only the server can choose the two draft policies for folder 68. */
public final class PracticeConcurrencyLocal {
    public static void main(String[] args) {
        String catalog = args[0];
        if (!catalog.matches("quizmaker_(?:938|suite)_[a-f0-9]{12}") || !"local".equals(System.getenv("SPRING_PROFILES_ACTIVE"))
                || !System.getenv("SPRING_DATASOURCE_URL").startsWith("jdbc:mysql://mysql:3306/" + catalog + "?")) {
            throw new IllegalStateException("A disposable localhost concurrency catalog is required.");
        }
        try (var app = new SpringApplicationBuilder(QuizMakerApplication.class, PracticeFeedbackFixture.FixtureOnly.class)
                .run("--spring.config.additional-location=file:/app/config/application-local.properties",
                        "--spring.flyway.enabled=false", "--server.port=0", "--management.server.port=0")) {
            if (!catalog.equals(app.getBean(JdbcTemplate.class).queryForObject("SELECT DATABASE()", String.class))) {
                throw new IllegalStateException("Unexpected catalog.");
            }
            for (int i = 1; i < args.length; i += 5) {
                String mode = args[i];
                var principal = new org.springframework.security.core.userdetails.User(args[i + 1], "", List.of());
                SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken(principal, null, List.of()));
                UUID quiz = UUID.fromString(args[i + 2]);
                UUID revision = UUID.fromString(args[i + 3]);
                app.getBean(PublishedQuestionContractService.class).bind(quiz, revision);
                if (mode.equals("public")) continue;
                if (!List.of("draft", "editable").contains(mode)) throw new IllegalArgumentException("Unknown policy.");
                var command = new AttemptStartService.Command(1, quiz,
                        new ContentPolicy(revision, 1, FormMode.PRECOMPUTED, SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED),
                        Long.parseLong(args[i + 4]), CommandReceipt.Key.from("local-938-" + UUID.randomUUID()),
                        BuiltInPracticePreset.REFERENCE, LegacyPracticeRequest.LaunchContext.ORDINARY,
                        "ALL_AT_ONCE", AnswerOrder.AUTHORED, true, new NavigationPolicy(NavigationMode.FREE),
                        DeliveryMode.ALL_AT_ONCE, QuestionSelection.Configuration.all(),
                        new AttemptLimitPolicy(AttemptLimitMode.UNLIMITED), new TimingPolicy(TimingMode.NONE),
                        mode.equals("editable") ? new AttemptStartService.EditableConfiguration(false) : null);
                System.out.println("Q938 " + mode + " " + app.getBean(AttemptStartService.class).start(command).attemptId());
            }
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
