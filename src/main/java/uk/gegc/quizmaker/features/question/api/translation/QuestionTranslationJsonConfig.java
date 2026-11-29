package uk.gegc.quizmaker.features.question.api.translation;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import jakarta.validation.Validator;
import java.io.IOException;
import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpOutputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.AbstractHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import uk.gegc.quizmaker.features.question.api.translation.QuestionTranslationController.SaveQuestionTranslationRequest;
import uk.gegc.quizmaker.features.question.domain.model.translation.TranslationException;

import static uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.MAX_PAYLOAD_BYTES;
import static uk.gegc.quizmaker.features.question.domain.model.translation.TranslationException.Reason.INVALID_INPUT;

@Configuration(proxyBeanMethods = false)
public class QuestionTranslationJsonConfig implements WebMvcConfigurer {
    private final ObjectReader reader;
    private final Validator validator;

    public QuestionTranslationJsonConfig(ObjectMapper mapper, Validator validator) {
        var strict = mapper.copy().disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                        DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
        strict.coercionConfigFor(LogicalType.Textual)
                .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
        reader = strict.readerFor(SaveQuestionTranslationRequest.class);
        this.validator = validator;
    }

    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        converters.add(0, new AbstractHttpMessageConverter<SaveQuestionTranslationRequest>(MediaType.APPLICATION_JSON) {
            @Override protected boolean supports(Class<?> type) { return type == SaveQuestionTranslationRequest.class; }
            @Override public boolean canWrite(Class<?> type, MediaType mediaType) { return false; }

            @Override
            protected SaveQuestionTranslationRequest readInternal(Class<? extends SaveQuestionTranslationRequest> type,
                    HttpInputMessage input) {
                try {
                    var body = input.getBody().readNBytes(MAX_PAYLOAD_BYTES + 1);
                    if (body.length > MAX_PAYLOAD_BYTES) throw new TranslationException(INVALID_INPUT);
                    SaveQuestionTranslationRequest request = reader.readValue(body);
                    if (request == null || !validator.validate(request).isEmpty()) throw new TranslationException(INVALID_INPUT);
                    return request;
                } catch (IOException invalid) {
                    throw new TranslationException(INVALID_INPUT);
                }
            }

            @Override protected void writeInternal(SaveQuestionTranslationRequest request, HttpOutputMessage output) {
                throw new UnsupportedOperationException();
            }
        });
    }
}
