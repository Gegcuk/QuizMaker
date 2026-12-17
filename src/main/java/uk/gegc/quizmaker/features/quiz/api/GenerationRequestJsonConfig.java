package uk.gegc.quizmaker.features.quiz.api;

import com.fasterxml.jackson.databind.DeserializationFeature;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import uk.gegc.quizmaker.features.quiz.api.dto.GenerateQuizFromDocumentRequest;
import uk.gegc.quizmaker.features.quiz.api.dto.GenerateQuizFromTextRequest;

import java.lang.reflect.Type;
import java.util.List;

/** Require a single JSON value and reject lossy numeric conversions before validation and billing. */
@Configuration(proxyBeanMethods = false)
public class GenerationRequestJsonConfig implements WebMvcConfigurer {
    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        var mapper = converters.stream().filter(MappingJackson2HttpMessageConverter.class::isInstance)
                .map(MappingJackson2HttpMessageConverter.class::cast)
                .filter(json -> json.canRead(GenerateQuizFromDocumentRequest.class, MediaType.APPLICATION_JSON))
                .map(MappingJackson2HttpMessageConverter::getObjectMapper)
                .findFirst().orElseThrow();
        var strict = mapper.copy()
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

        // The worker still reads persisted requests with the original mapper.
        converters.add(0, new MappingJackson2HttpMessageConverter(strict) {
            private boolean isGenerationRequest(Type type) {
                return type == GenerateQuizFromTextRequest.class || type == GenerateQuizFromDocumentRequest.class;
            }

            @Override public boolean canRead(Class<?> type, MediaType media) {
                return isGenerationRequest(type) && super.canRead(type, media);
            }

            @Override public boolean canRead(Type type, Class<?> context, MediaType media) {
                return isGenerationRequest(type) && super.canRead(type, context, media);
            }

            @Override public boolean canWrite(Class<?> type, MediaType media) { return false; }
        });
    }
}
