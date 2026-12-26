package uk.gegc.quizmaker.features.assignment.api;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.type.LogicalType;
import jakarta.validation.Validator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import uk.gegc.quizmaker.features.assignment.api.AssignmentDraftDto.CreateRequest;
import uk.gegc.quizmaker.features.assignment.api.AssignmentDraftDto.ReplaceRequest;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;

import java.io.IOException;
import java.lang.reflect.Type;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.INVALID_INPUT;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = AssignmentDraftController.ENABLED_PROPERTY, havingValue = "true")
public class AssignmentDraftJsonConfig implements WebMvcConfigurer {
    private final Validator validator;

    public AssignmentDraftJsonConfig(Validator validator) {
        this.validator = validator;
    }

    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        var mapper = converters.stream().filter(MappingJackson2HttpMessageConverter.class::isInstance)
                .map(MappingJackson2HttpMessageConverter.class::cast)
                .map(MappingJackson2HttpMessageConverter::getObjectMapper)
                .findFirst().orElseThrow();
        var dates = new SimpleModule().addDeserializer(Instant.class, new DraftInstantDeserializer());
        var strict = mapper.copy().registerModule(dates)
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                        DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS);
        var text = strict.coercionConfigFor(LogicalType.Textual);
        text.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail);
        text.setCoercion(CoercionInputShape.Float, CoercionAction.Fail);
        text.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
        converters.add(0, new AssignmentCommandConverter(strict, validator));
    }

    private static final class AssignmentCommandConverter extends MappingJackson2HttpMessageConverter {
        private final Validator validator;

        private AssignmentCommandConverter(ObjectMapper mapper, Validator validator) {
            super(mapper);
            this.validator = validator;
        }

        private boolean isAssignmentCommand(Type type) {
            return type == CreateRequest.class || type == ReplaceRequest.class || type == AssignmentPublishDto.Request.class
                    || type == AssignmentStopController.RevokeRequest.class || type == AssignmentStopController.CancellationRequest.class
                    || type == AssignmentDeadlineController.ExamExtensionRequest.class
                    || type == AssignmentDeadlineController.AttemptExtensionRequest.class
                    || type == AssignmentAttemptAdjustmentController.GrantRequest.class
                    || type == AssignmentAttemptAdjustmentController.RestorationRequest.class
                    || type == AssignmentAccommodationController.GrantRequest.class
                    || type == AssignmentAccommodationController.SupersedeRequest.class
                    || type == AssignmentAccommodationController.RevokeRequest.class;
        }

        @Override public boolean canRead(Class<?> type, MediaType media) {
            return isAssignmentCommand(type) && super.canRead(type, media);
        }

        @Override public boolean canRead(Type type, Class<?> context, MediaType media) {
            return isAssignmentCommand(type) && super.canRead(type, context, media);
        }

        @Override public boolean canWrite(Class<?> type, MediaType media) { return false; }

        @Override
        public Object read(Type type, Class<?> context, HttpInputMessage input) throws IOException {
            try {
                return validate(super.read(type, context, input));
            } catch (HttpMessageNotReadableException failure) {
                throw new AssignmentPublicationException(INVALID_INPUT);
            }
        }

        @Override
        protected Object readInternal(Class<?> type, HttpInputMessage input) throws IOException {
            try {
                return validate(super.readInternal(type, input));
            } catch (HttpMessageNotReadableException failure) {
                throw new AssignmentPublicationException(INVALID_INPUT);
            }
        }

        private Object validate(Object command) {
            // MVC can log conversion or validation errors before advice handles the response.
            if (command == null) {
                throw new AssignmentPublicationException(INVALID_INPUT);
            }
            if (!validator.validate(command).isEmpty()) {
                throw new InvalidAssignmentFields();
            }
            return command;
        }
    }

    static final class InvalidAssignmentFields extends RuntimeException {
        InvalidAssignmentFields() {
            super("Invalid assignment command fields");
        }
    }

    private static final class DraftInstantDeserializer extends StdDeserializer<Instant> {
        private DraftInstantDeserializer() { super(Instant.class); }

        @Override
        public Instant deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(JsonToken.VALUE_STRING)) {
                try {
                    return Instant.parse(parser.getText());
                } catch (DateTimeParseException invalid) {
                    throw new AssignmentPublicationException(INVALID_INPUT);
                }
            }
            throw new AssignmentPublicationException(INVALID_INPUT);
        }
    }
}
