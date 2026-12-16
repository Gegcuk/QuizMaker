package uk.gegc.quizmaker.features.ai.application.impl;

import com.fasterxml.jackson.databind.JsonNode;
import uk.gegc.quizmaker.features.ai.application.OutputLanguageDetector;
import uk.gegc.quizmaker.features.ai.application.OutputLanguageDetector.Observation;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

/** One provider response. Inspect human-readable fields independently of the source and metadata. */
final class GeneratedQuestionLanguage {
    private static final Set<String> PROSE = Set.of("questionText", "explanation", "hint", "text",
            "answer", "options", "imageDescription", "description", "label");

    private final OutputLanguageDetector detector;
    private final String language;
    private final Map<Observation, Integer> counts = new EnumMap<>(Observation.class);

    GeneratedQuestionLanguage(OutputLanguageDetector detector, String language) {
        this.detector = detector;
        this.language = language;
    }

    boolean mismatch(JsonNode node) {
        for (var field : node.properties()) {
            JsonNode value = field.getValue();
            if (value.isObject() && mismatch(value)) return true;
            if (value.isArray()) {
                for (JsonNode item : value) {
                    if (item.isObject() && mismatch(item)) return true;
                    if (item.isTextual() && PROSE.contains(field.getKey()) && rejects(item.textValue())) return true;
                }
            } else if (value.isTextual() && PROSE.contains(field.getKey()) && rejects(value.textValue())) {
                return true;
            }
        }
        return false;
    }

    private boolean rejects(String text) {
        Observation result;
        try {
            result = detector.check(text, language);
        } catch (RuntimeException failure) {
            // Never propagate a detector exception, including its message, to provider retry or logging.
            result = Observation.ERROR;
        }
        counts.merge(result, 1, Integer::sum);
        return result == Observation.MISMATCH;
    }

    Map<Observation, Integer> counts() {
        return counts;
    }
}
