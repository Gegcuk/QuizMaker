package uk.gegc.quizmaker.features.attempt.infra.selection;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.json.JsonMapper;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.StratifiedQuotas;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.Configuration;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.Evidence;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StratifiedQuestionSelection.Allocation;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedFormException;
import java.util.List;
import static uk.gegc.quizmaker.features.attempt.domain.model.form.FixedFormException.Reason.*;

/** Metadata only. Contains no document bytes, question content, raw seed or secret. */
public final class SelectionEvidenceJson {
    private static final JsonMapper JSON = JsonMapper.builder()
            .addMixIn(Configuration.class, OptionalQuotas.class)
            .addMixIn(Evidence.class, OptionalAllocation.class)
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES, DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT).build();
    private SelectionEvidenceJson() { }
    public static String encode(Evidence evidence) {
        try { return JSON.writeValueAsString(evidence); }
        catch (Exception invalid) { throw new FixedFormException(INVALID_FORM); }
    }
    public static Evidence decode(String json) {
        try {
            // The original evidence has no allocation or quotas properties. Canonical comparison
            // still rejects missing legacy properties, explicit extra nulls and non-canonical data.
            Evidence value = JSON.readerFor(Evidence.class)
                    .without(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES).readValue(json);
            if (value == null || !json.equals(encode(value))) throw new FixedFormException(INVALID_STORED_FORM);
            return value;
        } catch (Exception invalid) { throw new FixedFormException(INVALID_STORED_FORM); }
    }

    public static byte[] quotaBytes(StratifiedQuotas quotas) {
        try { return JSON.writeValueAsBytes(quotas); }
        catch (Exception invalid) { throw new FixedFormException(INVALID_FORM); }
    }

    public static JsonNode quotaTree(StratifiedQuotas quotas) { return JSON.valueToTree(quotas); }

    public static StratifiedQuotas readQuotas(JsonNode node) {
        try { return JSON.treeToValue(node, StratifiedQuotas.class); }
        catch (Exception invalid) { throw new FixedFormException(INVALID_FORM); }
    }

    private interface OptionalQuotas {
        @JsonInclude(JsonInclude.Include.NON_NULL)
        StratifiedQuotas quotas();
    }

    private interface OptionalAllocation {
        @JsonInclude(JsonInclude.Include.NON_NULL)
        List<Allocation> allocation();
    }
}
