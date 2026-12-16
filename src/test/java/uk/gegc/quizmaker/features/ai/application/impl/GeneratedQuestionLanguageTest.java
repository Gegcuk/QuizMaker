package uk.gegc.quizmaker.features.ai.application.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gegc.quizmaker.features.ai.application.OutputLanguageDetector;
import uk.gegc.quizmaker.features.ai.infra.language.OptimaizeOutputLanguageDetector;

import static org.assertj.core.api.Assertions.assertThat;
import static uk.gegc.quizmaker.features.ai.application.OutputLanguageDetector.Observation.*;

class GeneratedQuestionLanguageTest {
    private final OutputLanguageDetector detector = new OptimaizeOutputLanguageDetector();

    @Test
    void comparesToTheRequestedLanguageWithConservativeEvidence() {
        String english = "What is the main reason that the Earth revolves around the Sun?";
        String russian = "Почему Земля движется вокруг Солнца по эллиптической орбите?";
        assertThat(detector.check(english, "en")).isEqualTo(MATCH);
        assertThat(detector.check(english, "ru")).isEqualTo(MISMATCH);
        assertThat(detector.check(russian, "ru")).isEqualTo(MATCH);
        assertThat(detector.check(russian, "en")).isEqualTo(MISMATCH);
        assertThat(detector.check(english, "zu")).isEqualTo(UNSUPPORTED);
        assertThat(detector.check("La Terre tourne autour du Soleil en une année.", "en")).isEqualTo(MISMATCH);
        assertThat(detector.check("¿Cuál es la principal razón por la que la Tierra gira alrededor del Sol?", "es"))
                .isEqualTo(INCONCLUSIVE);
        assertThat(detector.check("Los estudiantes deben leer cuidadosamente todas las preguntas antes de responder al examen.", "es"))
                .isEqualTo(MATCH);
        assertThat(detector.check("What is gravity?", "ru")).isEqualTo(MISMATCH);
    }

    @ParameterizedTest
    @ValueSource(strings = {"New York", "HTTP", "1995", "University of California", "New York University",
            "Эта статья посвящена протоколу Hypertext Transfer Protocol и его истории."})
    void retainsShortNamesAndMixedScriptText(String field) {
        assertThat(detector.check(field, "ru")).isNotEqualTo(MISMATCH);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/questionText", "/hint", "/explanation", "/content/answer", "/content/options/0",
            "/content/options/0/text", "/content/items/0/text", "/content/statements/0/text",
            "/content/gaps/0/answer", "/content/left/0/text", "/content/right/0/text",
            "/content/imageDescription", "/content/regions/0/description", "/content/regions/0/label"})
    void checksProseIndependentlyOfMetadata(String path) {
        var item = new ObjectMapper().createObjectNode();
        int split = path.lastIndexOf('/');
        String value = "This answer explains why the Earth revolves around the Sun every year.";
        if (split == 0) item.put(path.substring(1), value);
        else if (path.endsWith("/0")) item.withArray(path.substring(0, split)).add(value);
        else item.withObject(path.substring(0, split)).put(path.substring(split + 1), value);
        var language = new GeneratedQuestionLanguage(detector, "ru");
        assertThat(language.mismatch(item)).isTrue();
        assertThat(language.counts()).containsEntry(MISMATCH, 1);
    }

    @Test
    void ignoresMetadataAndCountsOnlySafeOutcomesOnFailure() {
        var item = new ObjectMapper().createObjectNode().put("imageUrl", "PRIVATE_URL").put("id", "PRIVATE_ID")
                .put("hint", "PRIVATE_HINT");
        var language = new GeneratedQuestionLanguage((text, target) -> {
            throw new IllegalStateException(text);
        }, "ru");
        assertThat(language.mismatch(item)).isFalse();
        assertThat(language.counts()).containsOnlyKeys(ERROR).containsEntry(ERROR, 1);
    }
}
