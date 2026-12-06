package uk.gegc.quizmaker.features.live.api;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.lang.reflect.Type;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import uk.gegc.quizmaker.features.live.api.LiveAdmissionController.LiveJoinRequest;
import uk.gegc.quizmaker.features.live.config.LiveJoinProperties;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;

import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.INVALID;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = LiveJoinProperties.ENABLED, havingValue = "true")
class LiveJoinJsonConfig implements WebMvcConfigurer {
    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        var mapper = converters.stream().filter(MappingJackson2HttpMessageConverter.class::isInstance)
                .map(MappingJackson2HttpMessageConverter.class::cast)
                .map(MappingJackson2HttpMessageConverter::getObjectMapper)
                .findFirst().orElseThrow();
        converters.add(0, new JoinCommandConverter(mapper.copy()
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)));
    }

    private static final class JoinCommandConverter extends MappingJackson2HttpMessageConverter {
        JoinCommandConverter(ObjectMapper mapper) {
            super(mapper);
        }

        @Override
        public boolean canRead(Class<?> type, MediaType media) {
            return type == LiveJoinRequest.class && super.canRead(type, media);
        }

        @Override
        public boolean canRead(Type type, Class<?> context, MediaType media) {
            return type == LiveJoinRequest.class && super.canRead(type, context, media);
        }

        @Override
        public boolean canWrite(Class<?> type, MediaType media) {
            return false;
        }

        @Override
        public Object read(Type type, Class<?> context, HttpInputMessage input) throws IOException {
            try {
                return super.read(type, context, input);
            } catch (HttpMessageNotReadableException failure) {
                // MVC may log argument-resolution errors before the controller advice handles them.
                throw new LiveAdmissionException(INVALID);
            }
        }
    }
}
