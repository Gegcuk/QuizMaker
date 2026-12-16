import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import uk.gegc.quizmaker.QuizMakerApplication;
import uk.gegc.quizmaker.features.recording.application.RecordingRestoreContext;
import uk.gegc.quizmaker.features.recording.application.RecordingScopeAuthority;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Scope;
import uk.gegc.quizmaker.features.recording.application.RecordingStorage;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Disposable single-process ports for a local HTTP run. No worker or provider is started. */
@Configuration(proxyBeanMethods = false)
public class RecordingUploadLocal {
    public static void main(String[] args) {
        String url = System.getenv("SPRING_DATASOURCE_URL");
        if (url == null || !url.matches("jdbc:mysql://mysql:3306/quizmaker_317_[a-f0-9]{12}\\?.+")
                || !"local".equals(System.getenv("SPRING_PROFILES_ACTIVE"))) {
            throw new IllegalStateException("A disposable localhost recording catalog is required.");
        }
        new SpringApplicationBuilder(QuizMakerApplication.class, RecordingUploadLocal.class).run(args);
    }

    @Bean
    RecordingRestoreContext freshCatalog() {
        // This fixture creates its own empty catalog and never imports backups.
        return owner -> java.util.List.of();
    }

    @Bean
    RecordingScopeAuthority personalScope() {
        var scope = new Scope(UUID.randomUUID(), null);
        return owner -> Optional.of(scope);
    }

    @Bean
    RecordingStorage privateStorage() throws IOException {
        var root = Files.createTempDirectory("private-recordings-");
        var busy = ConcurrentHashMap.<UUID>newKeySet();
        return revision -> {
            if (!busy.add(revision)) return Optional.empty();
            var path = root.resolve(revision.toString());
            return Optional.of(new RecordingStorage.Guard() {
                @Override public OutputStream create() throws IOException {
                    return Files.newOutputStream(path, StandardOpenOption.CREATE_NEW);
                }
                @Override public InputStream open() throws IOException { return Files.newInputStream(path); }
                @Override public void delete() throws IOException { Files.deleteIfExists(path); }
                @Override public void close() { busy.remove(revision); }
            });
        };
    }
}
