package uk.gegc.quizmaker.features.question.api;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.module.SimpleModule;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpOutputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.AbstractHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import uk.gegc.quizmaker.features.question.api.QuestionBulkUpdateController.BulkQuestionUpdateRequest;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.shared.exception.ValidationException;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@Configuration(proxyBeanMethods = false)
public class QuestionBulkUpdateJsonConfig implements WebMvcConfigurer {
    private static final int MAX_REQUEST_BYTES = 8192;
    private final ObjectReader reader;

    public QuestionBulkUpdateJsonConfig(ObjectMapper mapper) {
        reader = mapper.copy().registerModule(new SimpleModule()
                        .addDeserializer(UUID.class, new QuestionIdJson())
                        .addDeserializer(Difficulty.class, new DifficultyJson()))
                .readerFor(BulkQuestionUpdateRequest.class)
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        // Match the literal route for every content type so unsupported media does not fall
        // through to the legacy /{id} patch. Only this DTO uses the converter.
        converters.add(0, new AbstractHttpMessageConverter<BulkQuestionUpdateRequest>(MediaType.ALL) {
            @Override
            protected boolean supports(Class<?> type) {
                return type == BulkQuestionUpdateRequest.class;
            }

            @Override
            public boolean canWrite(Class<?> type, MediaType contentType) {
                return false;
            }

            @Override
            protected BulkQuestionUpdateRequest readInternal(Class<? extends BulkQuestionUpdateRequest> type,
                                                             HttpInputMessage input) {
                MediaType contentType = input.getHeaders().getContentType();
                if (contentType == null || !MediaType.APPLICATION_JSON.includes(contentType)) {
                    throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Content-Type must be application/json");
                }
                try {
                    byte[] bytes = input.getBody().readNBytes(MAX_REQUEST_BYTES + 1);
                    if (bytes.length > MAX_REQUEST_BYTES) throw invalid();
                    BulkQuestionUpdateRequest request = reader.readValue(bytes);
                    if (request == null) throw invalid();
                    return request;
                } catch (IOException failure) {
                    throw invalid();
                }
            }

            @Override
            protected void writeInternal(BulkQuestionUpdateRequest request, HttpOutputMessage output) {
                throw new UnsupportedOperationException();
            }
        });
    }

    private static ValidationException invalid() {
        return new ValidationException("Invalid bulk question update request");
    }

    private static final class DifficultyJson extends JsonDeserializer<Difficulty> {
        @Override
        public Difficulty deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(JsonToken.VALUE_STRING)) {
                try {
                    return Difficulty.valueOf(parser.getText());
                } catch (IllegalArgumentException ignored) {
                    // Preserve the exact enum spellings published in OpenAPI.
                }
            }
            throw JsonMappingException.from(parser, "Expected a difficulty enum value");
        }
    }

    private static final class QuestionIdJson extends JsonDeserializer<UUID> {
        @Override
        public UUID deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            String value = parser.getValueAsString();
            if (parser.hasToken(JsonToken.VALUE_STRING) && value != null && value.length() == 36) {
                try {
                    UUID id = UUID.fromString(value);
                    if (id.toString().equalsIgnoreCase(value)) return id;
                } catch (IllegalArgumentException ignored) {
                    // The same bounded error is used for any invalid UUID representation.
                }
            }
            throw JsonMappingException.from(parser, "Expected a UUID");
        }
    }
}
