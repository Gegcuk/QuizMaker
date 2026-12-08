package uk.gegc.quizmaker.features.live.api;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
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
import uk.gegc.quizmaker.features.live.api.LiveMembershipController.LiveLeaveRequest;
import uk.gegc.quizmaker.features.live.api.LiveMembershipController.LiveRemoveRequest;
import uk.gegc.quizmaker.features.live.api.LiveResponseController.LiveResponseRequest;
import uk.gegc.quizmaker.features.live.api.LiveStandingsController.PublishStandings;
import uk.gegc.quizmaker.features.live.application.LiveResponseService;
import uk.gegc.quizmaker.features.live.config.LiveJoinProperties;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveResponseException;

import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.INVALID;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = LiveJoinProperties.ENABLED, havingValue = "true")
class LiveJoinJsonConfig implements WebMvcConfigurer {
    private final ObjectMapper mapper;

    LiveJoinJsonConfig(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        var liveMapper = mapper.copy()
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
        liveMapper.coercionConfigFor(LogicalType.Integer).setCoercion(CoercionInputShape.String, CoercionAction.Fail);
        converters.add(0, new JoinCommandConverter(liveMapper));
    }

    private static final class JoinCommandConverter extends MappingJackson2HttpMessageConverter {
        JoinCommandConverter(ObjectMapper mapper) {
            super(mapper);
        }

        @Override
        public boolean canRead(Class<?> type, MediaType media) {
            return isLiveCommand(type) && super.canRead(type, media);
        }

        @Override
        public boolean canRead(Type type, Class<?> context, MediaType media) {
            return isLiveCommand(type) && super.canRead(type, context, media);
        }

        private static boolean isLiveCommand(Type type) {
            return type == LiveJoinRequest.class || type == LiveLeaveRequest.class || type == LiveRemoveRequest.class
                    || type == LiveResponseRequest.class || type == PublishStandings.class;
        }

        @Override
        public boolean canWrite(Class<?> type, MediaType media) {
            return false;
        }

        @Override
        public Object read(Type type, Class<?> context, HttpInputMessage input) throws IOException {
            if (type == LiveResponseRequest.class) return readResponse(input);
            try {
                return super.read(type, context, input);
            } catch (HttpMessageNotReadableException failure) {
                // MVC may log argument-resolution errors before the controller advice handles them.
                throw new LiveAdmissionException(INVALID);
            }
        }

        @Override
        protected Object readInternal(Class<?> type, HttpInputMessage input) throws IOException {
            return type == LiveResponseRequest.class ? readResponse(input) : super.readInternal(type, input);
        }

        private LiveResponseRequest readResponse(HttpInputMessage input) throws IOException {
            int limit = LiveResponseService.MAX_REQUEST_BYTES;
            if (input.getHeaders().getContentLength() > limit) {
                throw new LiveResponseException(LiveResponseException.Reason.INVALID);
            }
            byte[] bytes = input.getBody().readNBytes(limit + 1);
            if (bytes.length > limit) throw new LiveResponseException(LiveResponseException.Reason.INVALID);
            try {
                return getObjectMapper().readValue(bytes, LiveResponseRequest.class);
            } catch (IOException invalid) {
                throw new LiveResponseException(LiveResponseException.Reason.INVALID);
            }
        }
    }
}
