package uk.gegc.quizmaker.features.flashcard.api;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import uk.gegc.quizmaker.features.flashcard.domain.Flashcards.Failure;

import java.io.IOException;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Set;

import static uk.gegc.quizmaker.features.flashcard.api.FlashcardRequests.*;
import static uk.gegc.quizmaker.features.flashcard.domain.Flashcards.Failure.Reason.INVALID;

@Configuration(proxyBeanMethods = false)
public class FlashcardJsonConfig implements WebMvcConfigurer {
    // Allows the largest supported text even when every supplementary code point is JSON escaped.
    private static final int MAX_JSON_BYTES = 270_000;
    private static final Set<Class<?>> REQUESTS = Set.of(
            CreateDeck.class, RenameDeck.class, ChangeVersion.class, SaveCard.class, MoveCard.class);

    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        var original = converters.stream().filter(MappingJackson2HttpMessageConverter.class::isInstance)
                .map(MappingJackson2HttpMessageConverter.class::cast).findFirst().orElseThrow();
        var mapper = original.getObjectMapper().copy().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
        mapper.configure(MapperFeature.ALLOW_COERCION_OF_SCALARS, false);
        mapper.coercionConfigFor(com.fasterxml.jackson.databind.type.LogicalType.Textual)
                .setCoercion(com.fasterxml.jackson.databind.cfg.CoercionInputShape.Integer,
                        com.fasterxml.jackson.databind.cfg.CoercionAction.Fail)
                .setCoercion(com.fasterxml.jackson.databind.cfg.CoercionInputShape.Float,
                        com.fasterxml.jackson.databind.cfg.CoercionAction.Fail)
                .setCoercion(com.fasterxml.jackson.databind.cfg.CoercionInputShape.Boolean,
                        com.fasterxml.jackson.databind.cfg.CoercionAction.Fail);
        converters.add(0, new MappingJackson2HttpMessageConverter(mapper) {
            @Override public boolean canRead(Class<?> type, MediaType media) {
                return REQUESTS.contains(type) && super.canRead(type, media);
            }

            @Override public boolean canRead(Type type, Class<?> context, MediaType media) {
                return REQUESTS.contains(type) && super.canRead(type, context, media);
            }

            @Override public boolean canWrite(Class<?> type, MediaType media) { return false; }

            @Override public Object read(Type type, Class<?> context, HttpInputMessage input) throws IOException {
                return readInternal((Class<?>) type, input);
            }

            @Override protected Object readInternal(Class<?> type, HttpInputMessage input) throws IOException {
                byte[] bytes = input.getBody().readNBytes(MAX_JSON_BYTES + 1);
                if (bytes.length > MAX_JSON_BYTES) throw new Failure(INVALID);
                try {
                    return mapper.readValue(bytes, type);
                } catch (JsonProcessingException failure) {
                    throw new Failure(INVALID);
                }
            }
        });
    }
}
