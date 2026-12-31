package uk.gegc.quizmaker.features.quiz.api;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import jakarta.validation.Validator;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import uk.gegc.quizmaker.features.quiz.api.dto.PublishQuizRevisionRequest;
import uk.gegc.quizmaker.features.quiz.api.dto.PublishSectionedQuizRequest;
import uk.gegc.quizmaker.features.quiz.api.QuizRubricAuthoringController.PublishRubricRequest;
import uk.gegc.quizmaker.features.quiz.api.QuizRubricAuthoringController.SaveRubricDraftRequest;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;

import java.io.IOException;
import java.lang.reflect.Type;
import java.util.List;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.INVALID_INPUT;

@Configuration(proxyBeanMethods = false)
public class QuizRevisionPublicationJsonConfig implements WebMvcConfigurer {
    private final Validator validator;

    public QuizRevisionPublicationJsonConfig(Validator validator) {
        this.validator = validator;
    }

    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        var mapper = converters.stream().filter(MappingJackson2HttpMessageConverter.class::isInstance)
                .map(MappingJackson2HttpMessageConverter.class::cast)
                .filter(json -> json.canRead(PublishQuizRevisionRequest.class, MediaType.APPLICATION_JSON))
                .map(MappingJackson2HttpMessageConverter::getObjectMapper)
                .findFirst().orElseThrow();
        var strict = mapper.copy().disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
        strict.coercionConfigFor(LogicalType.Textual)
                .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
        converters.add(0, new PublicationRequestConverter(mapper, validator, PublishQuizRevisionRequest.class));
        converters.add(0, new PublicationRequestConverter(strict, validator, PublishSectionedQuizRequest.class));
        var rubricMapper = strict.copy().enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS);
        converters.add(0, new PublicationRequestConverter(rubricMapper, validator, SaveRubricDraftRequest.class));
        converters.add(0, new PublicationRequestConverter(rubricMapper, validator, PublishRubricRequest.class));
        var scenarioMapper = rubricMapper.copy();
        var scenarioFactory = scenarioMapper.getFactory();
        scenarioFactory.setStreamReadConstraints(scenarioFactory.streamReadConstraints().rebuild().maxNestingDepth(32).build());
        converters.add(0, new PublicationRequestConverter(scenarioMapper, validator, QuizScenarioAuthoringController.PublishRequest.class));
        converters.add(0, new PublicationRequestConverter(rubricMapper, validator, QuizScenarioAuthoringController.PreviewRequest.class));
        converters.add(0, new PublicationRequestConverter(strict, validator, CompletionActivityPublicationController.PublishRequest.class));
        converters.add(0, new PublicationRequestConverter(rubricMapper, validator, AdaptivePublicationController.PreviewRequest.class));
        converters.add(0, new PublicationRequestConverter(rubricMapper, validator, AdaptivePublicationController.PublishRequest.class));
    }

    private static final class PublicationRequestConverter extends MappingJackson2HttpMessageConverter {
        private final Validator validator;
        private final Class<?> requestType;

        PublicationRequestConverter(ObjectMapper mapper, Validator validator, Class<?> requestType) {
            super(mapper);
            this.validator = validator;
            this.requestType = requestType;
        }

        @Override
        public boolean canRead(Class<?> type, MediaType media) {
            return type == requestType && super.canRead(type, media);
        }

        @Override
        public boolean canRead(Type type, Class<?> context, MediaType media) {
            return type == requestType && super.canRead(type, context, media);
        }

        @Override
        public boolean canWrite(Class<?> type, MediaType media) {
            return false;
        }

        @Override
        protected ObjectReader customizeReader(ObjectReader reader, JavaType type) {
            return reader.with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        }

        @Override
        public Object read(Type type, Class<?> context, HttpInputMessage input) throws IOException {
            try {
                return validate(super.read(type, context, input));
            } catch (HttpMessageNotReadableException failure) {
                throw invalid();
            }
        }

        @Override
        protected Object readInternal(Class<?> type, HttpInputMessage input) throws IOException {
            try {
                return validate(super.readInternal(type, input));
            } catch (HttpMessageNotReadableException failure) {
                throw invalid();
            }
        }

        private Object validate(Object body) {
            // Spring logs argument-resolution failures before controller advice can sanitize them.
            if (!requestType.isInstance(body) || !validator.validate(body).isEmpty()) {
                throw invalid();
            }
            return body;
        }

        private RuntimeException invalid() {
            return requestType == PublishSectionedQuizRequest.class
                    ? new CaseContentException(CaseContentException.Reason.INVALID_INPUT)
                    : new PublicationException(INVALID_INPUT);
        }
    }
}
