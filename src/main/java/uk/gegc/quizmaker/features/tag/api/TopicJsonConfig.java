package uk.gegc.quizmaker.features.tag.api;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import jakarta.validation.Validator;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpOutputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.AbstractHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.util.StreamUtils;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import uk.gegc.quizmaker.features.tag.api.dto.TopicDtos.*;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag;

import java.io.IOException;
import java.util.List;

@Configuration(proxyBeanMethods = false)
public class TopicJsonConfig implements WebMvcConfigurer {
    private final ObjectReader strict;
    private final Validator validator;

    public TopicJsonConfig(ObjectMapper mapper, Validator validator) {
        this.validator = validator;
        strict = mapper.reader()
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @Override public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        converters.add(0, new AbstractHttpMessageConverter<Object>(MediaType.APPLICATION_JSON,
                MediaType.valueOf("application/*+json")) {
            @Override protected boolean supports(Class<?> type) {
                return type == CreateTopicRequest.class || type == RenameTopicRequest.class
                        || type == RetireTopicRequest.class || type == ReplaceQuestionTopicsRequest.class;
            }

            @Override public boolean canWrite(Class<?> type, MediaType media) { return false; }

            @Override protected Object readInternal(Class<?> type, HttpInputMessage input) {
                try {
                    var value = strict.forType(type).readValue(StreamUtils.nonClosing(input.getBody()));
                    if (value != null && validator.validate(value).isEmpty()) return value;
                } catch (IOException invalid) {
                    // Do not expose parser diagnostics or fragments of the private command.
                }
                throw new TopicTag.Failure(TopicTag.Error.INVALID);
            }

            @Override protected void writeInternal(Object value, HttpOutputMessage output) {
                throw new UnsupportedOperationException();
            }
        });
    }
}
