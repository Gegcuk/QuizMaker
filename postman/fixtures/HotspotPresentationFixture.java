import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.TaskManagementConfigUtils;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.QuizMakerApplication;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService;
import uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContract;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.BuiltInPracticePreset;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.LegacyPracticeRequest;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.media.application.RetainedImageService;
import uk.gegc.quizmaker.features.media.application.SavedImageStorage;
import uk.gegc.quizmaker.features.media.domain.model.MediaAsset;
import uk.gegc.quizmaker.features.media.domain.model.MediaAssetStatus;
import uk.gegc.quizmaker.features.media.domain.model.MediaAssetType;
import uk.gegc.quizmaker.features.media.domain.model.SavedImageVersion;
import uk.gegc.quizmaker.features.media.domain.repository.MediaAssetRepository;
import uk.gegc.quizmaker.features.question.application.PublishedQuestionContractService;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.Question;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionRepository;
import uk.gegc.quizmaker.features.quiz.application.QuizRevisionPublicationService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Local-only setup for a start command that deliberately has no public HTTP entry point. */
public final class HotspotPresentationFixture {
    public static void main(String[] args) throws Exception {
        var quiz = UUID.fromString(args[0]);
        var owner = UUID.fromString(args[1]);
        var username = args[2];
        var assetId = UUID.fromString(args[3]);
        var database = System.getenv("SPRING_DATASOURCE_URL");
        String catalog = System.getenv().getOrDefault("QUIZMAKER_SUITE_CATALOG", "quizmaker_local");
        if (!catalog.matches("quizmaker_(local|suite_[a-f0-9]{12})") || database == null
                || !database.startsWith("jdbc:mysql://mysql:3306/" + catalog + "?"))
            throw new IllegalStateException("The dedicated local database is required.");
        try (var application = new SpringApplicationBuilder(QuizMakerApplication.class, SyntheticImage.class)
                .properties("spring.main.banner-mode=off").run(
                        "--spring.config.additional-location=file:/app/config/application-local.properties",
                        "--spring.flyway.enabled=false", "--server.port=0", "--management.server.port=0")) {
            var sql = application.getBean(JdbcTemplate.class);
            if (!catalog.equals(sql.queryForObject("SELECT DATABASE()", String.class)))
                throw new IllegalStateException("Invalid fixture database.");
            var principal = org.springframework.security.core.userdetails.User.withUsername(username)
                    .password("unused-local-fixture-value").authorities(List.of()).build();
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(principal, null, List.of()));
            var transaction = new TransactionTemplate(application.getBean(PlatformTransactionManager.class));
            var retained = application.getBean(RetainedImageService.class);
            var assets = application.getBean(MediaAssetRepository.class);
            var questions = application.getBean(QuestionRepository.class);
            var quizzes = application.getBean(QuizRepository.class);
            var json = application.getBean(ObjectMapper.class);
            var content = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree("""
                    {"imageUrl":"https://source.example.invalid/local-diagram","imageDescription":"A diagram with two marked areas.",
                     "regions":[{"id":1,"x":2,"y":4,"width":20,"height":25,"label":"Upper area","description":"The upper mark.","correct":true},
                     {"id":2,"x":30,"y":60,"width":32,"height":15,"correct":false}]}
                    """);
            var asset = transaction.execute(status -> {
                var row = new MediaAsset();
                row.setId(assetId);
                row.setKey("q818-local/" + assetId);
                row.setType(MediaAssetType.IMAGE);
                row.setStatus(MediaAssetStatus.READY);
                row.setMimeType("image/png");
                row.setSizeBytes(4L);
                row.setWidth(640);
                row.setHeight(480);
                row.setCreatedBy(username);
                return assets.saveAndFlush(row).getId();
            });
            retained.prepare(Set.of(asset), username);
            var question = transaction.execute(status -> {
                var draft = new Question();
                draft.setType(QuestionType.HOTSPOT);
                draft.setDifficulty(Difficulty.EASY);
                draft.setQuestionText("Select one marked area.");
                draft.setContent(content.toString());
                draft.setAttachmentAssetId(asset);
                draft.establishSourceOwner(owner);
                draft.setQuizId(new ArrayList<>(List.of(quizzes.findById(quiz).orElseThrow())));
                var id = questions.saveAndFlush(draft).getId();
                retained.bind(id, Set.of(asset), Set.of(), username);
                return id;
            });
            var publication = application.getBean(QuizRevisionPublicationService.class);
            var contracts = application.getBean(PublishedQuestionContractService.class);
            var starts = application.getBean(AttemptStartService.class);
            var first = publish(quiz, question, 0, publication, contracts);
            var original = starts.start(command(quiz, first));
            var survey = starts.startUngraded(command(quiz, first), new AttemptStartService.UngradedConfiguration(
                    ActivityContract.ResponseRetention.RETAIN_IMMUTABLE_RESPONSES, Set.of(), new ActivityContract.StartFacts(false)));
            transaction.executeWithoutResult(status -> {
                var draft = questions.findById(question).orElseThrow();
                content.remove("imageDescription");
                content.withArray("regions").forEach(region ->
                        ((com.fasterxml.jackson.databind.node.ObjectNode) region).remove("description"));
                draft.setContent(content.toString());
                questions.saveAndFlush(draft);
            });
            var edited = starts.start(command(quiz, publish(quiz, question, 1, publication, contracts)));
            System.out.println("Q818_FIXTURE " + json.writeValueAsString(Map.of(
                    "questionId", question, "original", original.attemptId(), "edited", edited.attemptId(),
                    "survey", survey.attemptId())));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static QuizPublication.Current publish(UUID quiz, UUID question, long expected,
            QuizRevisionPublicationService publication, PublishedQuestionContractService contracts) {
        var current = publication.publish(new QuizPublication.Command(1, quiz, UUID.randomUUID(), expected, List.of(question)))
                .publication();
        contracts.bind(quiz, current.revision().id());
        return current;
    }

    private static AttemptStartService.Command command(UUID quiz, QuizPublication.Current publication) {
        return new AttemptStartService.Command(1, quiz,
                new ContentPolicy(publication.revision().id(), 1, FormMode.PRECOMPUTED, SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED),
                publication.version(), CommandReceipt.Key.from("local-q818-" + UUID.randomUUID()), BuiltInPracticePreset.REFERENCE,
                LegacyPracticeRequest.LaunchContext.ORDINARY, "ALL_AT_ONCE", AnswerOrder.AUTHORED);
    }

    @Configuration(proxyBeanMethods = false)
    static class SyntheticImage {
        @Bean static BeanFactoryPostProcessor onlyFixtureWork() {
            return factory -> {
                var registry = (BeanDefinitionRegistry) factory;
                for (String name : List.of(TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME,
                        "dataInitializer", "billingDataInitializer")) {
                    if (registry.containsBeanDefinition(name)) registry.removeBeanDefinition(name);
                }
            };
        }

        @Primary
        @Bean SavedImageStorage fixtureImageStorage() {
            return new SavedImageStorage() {
                @Override public Source inspect(String key) { return new Source("local-q818", 4, "image/png"); }
                @Override public void retain(SavedImageVersion version) { }
                @Override public void verify(SavedImageVersion version) { }
            };
        }
    }
}
