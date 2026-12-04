package uk.gegc.quizmaker.features.question.infra.contract;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import uk.gegc.quizmaker.features.question.domain.model.contract.RubricContract;
import uk.gegc.quizmaker.features.question.domain.model.contract.RubricValidationException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import static uk.gegc.quizmaker.features.question.domain.model.contract.RubricValidationException.Reason.INVALID_ENCODING;

/** Canonical UTF-8 format. Its bytes are part of the versioned rubric contract. */
public final class RubricContractJson {
    private static final int MAX_CANONICAL_LENGTH = 256 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .build();

    private RubricContractJson() {
    }

    public static String encode(RubricContract rubric) {
        if (rubric == null) {
            throw new RubricValidationException(INVALID_ENCODING);
        }
        try {
            return JSON.writeValueAsString(rubric);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Could not encode canonical rubric contract");
        }
    }

    public static RubricContract decode(String canonicalJson) {
        if (canonicalJson == null || canonicalJson.length() > MAX_CANONICAL_LENGTH) {
            throw new RubricValidationException(INVALID_ENCODING);
        }
        try {
            RubricContract rubric = JSON.readValue(canonicalJson, RubricContract.class);
            if (rubric == null || !canonicalJson.equals(encode(rubric))) {
                throw new RubricValidationException(INVALID_ENCODING);
            }
            return rubric;
        } catch (JsonProcessingException failure) {
            throw new RubricValidationException(INVALID_ENCODING);
        }
    }

    public static String fingerprint(RubricContract rubric) {
        byte[] canonicalBytes = encode(rubric).getBytes(StandardCharsets.UTF_8);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonicalBytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
