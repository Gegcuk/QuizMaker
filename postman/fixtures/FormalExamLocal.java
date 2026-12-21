import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import uk.gegc.quizmaker.QuizMakerApplication;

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
}
