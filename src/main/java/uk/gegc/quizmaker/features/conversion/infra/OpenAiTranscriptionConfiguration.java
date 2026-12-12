package uk.gegc.quizmaker.features.conversion.infra;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.ConfigurationRef;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource;
import uk.gegc.quizmaker.features.conversion.application.TranscriptionDispatchAuthority;
import uk.gegc.quizmaker.features.conversion.application.impl.DefaultMediaTranscriptionService;

import java.net.URI;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

@Configuration(proxyBeanMethods = false)
public class OpenAiTranscriptionConfiguration {
    /** Immutable binding of endpoint, model and encoded file limit for prepared audio. */
    public static final ConfigurationRef CONFIGURATION =
            new ConfigurationRef(UUID.fromString("c071f9dc-293d-40f8-bd69-a2f11824e002"), 1);
    public static final int MAX_FILE_BYTES = 25_000_000;
    private static final URI ENDPOINT = URI.create("https://api.openai.com/v1/audio/transcriptions");

    @Bean
    MediaTranscriptionService mediaTranscriptionService(
            Optional<PreparedAudioSource> source, Optional<TranscriptionDispatchAuthority> authority,
            @Value("${spring.ai.openai.api-key:}") String apiKey, Clock clock, ObjectMapper mapper, MeterRegistry metrics) {
        // Expose only the gated service to consumers. The raw transport has no independent Spring entry point.
        var transport = new OpenAiTranscriptionTransport(apiKey, clock, mapper, ENDPOINT);
        return new DefaultMediaTranscriptionService(source, authority, transport, clock, metrics);
    }
}
