package uk.gegc.quizmaker.features.billing.application;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;

/** Test contract for stored offers and confirmations. Keep the application's HTTP mapper independent. */
public final class TranscriptionQuoteJson {
    private TranscriptionQuoteJson() {
    }

    public static ObjectMapper newMapper() {
        return JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                .build();
    }

    public static <T> T restore(byte[] saved, Class<T> type) throws IOException {
        return newMapper().readValue(saved, type);
    }
}
