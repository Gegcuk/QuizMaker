package uk.gegc.quizmaker.features.question.api;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpOutputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.AbstractHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import uk.gegc.quizmaker.features.question.api.QuestionCopyController.QuestionCopyCommand;
import uk.gegc.quizmaker.features.question.application.QuestionCopyException;

import java.io.IOException;
import java.util.List;

@Configuration(proxyBeanMethods = false)
public class QuestionCopyJsonConfig implements WebMvcConfigurer {
    private static final int MAX_COMMAND_BYTES = 512;
    private final ObjectReader reader;

    public QuestionCopyJsonConfig(ObjectMapper mapper) {
        reader = mapper.readerFor(QuestionCopyCommand.class)
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        converters.add(0, new AbstractHttpMessageConverter<QuestionCopyCommand>(MediaType.APPLICATION_JSON) {
            @Override protected boolean supports(Class<?> type) { return type == QuestionCopyCommand.class; }
            @Override public boolean canWrite(Class<?> type, MediaType mediaType) { return false; }

            @Override
            protected QuestionCopyCommand readInternal(Class<? extends QuestionCopyCommand> type, HttpInputMessage input) {
                try {
                    byte[] bytes = input.getBody().readNBytes(MAX_COMMAND_BYTES + 1);
                    if (bytes.length > MAX_COMMAND_BYTES) throw invalidCommand();
                    QuestionCopyCommand value = reader.readValue(bytes);
                    if (value == null || value.quizId() == null || value.commandId() == null) throw invalidCommand();
                    return value;
                } catch (IOException failure) {
                    throw invalidCommand();
                }
            }

            @Override protected void writeInternal(QuestionCopyCommand command, HttpOutputMessage output) {
                throw new UnsupportedOperationException();
            }
        });
    }

    private static QuestionCopyException invalidCommand() {
        return new QuestionCopyException(QuestionCopyException.Reason.INVALID);
    }
}
