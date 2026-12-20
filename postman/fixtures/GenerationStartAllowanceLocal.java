import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import uk.gegc.quizmaker.QuizMakerApplication;
import uk.gegc.quizmaker.features.quiz.application.generation.GenerationWorkDispatcher;

@Configuration(proxyBeanMethods = false)
public class GenerationStartAllowanceLocal {
    public static void main(String[] args) {
        String url = System.getenv("SPRING_DATASOURCE_URL");
        if (url == null || !url.matches("jdbc:mysql://mysql:3306/quizmaker_269_[a-f0-9]{12}\\?.+")) {
            throw new IllegalStateException("A disposable QuizMaker #269 catalog is required.");
        }
        new SpringApplicationBuilder(QuizMakerApplication.class, GenerationStartAllowanceLocal.class).run(args);
    }

    @Bean
    @Primary
    GenerationWorkDispatcher keepAcceptedJobsQueued() {
        // Leave the real acceptance, durable work and cancellation paths connected.
        return () -> GenerationWorkDispatcher.Admission.DEFERRED;
    }
}
