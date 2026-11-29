package uk.gegc.quizmaker.features.question.translation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.model.translation.TranslationException;
import uk.gegc.quizmaker.features.question.domain.model.translation.TranslationManifest;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;

import static org.assertj.core.api.Assertions.*;
import static uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.*;
import static uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.Kind.*;

class TranslationManifestTest {
    @Test
    void manifestsKeepStableKeysForEverySupportedType() {
        assertKinds(QuestionType.TRUE_FALSE, "{\"answer\":true}", List.of(), QUESTION_TEXT);
        assertKinds(QuestionType.OPEN, "{\"answer\":\"Model answer\"}", List.of(), QUESTION_TEXT, MODEL_ANSWER);
        var choice = "{\"options\":[{\"id\":\"x\",\"text\":\"First\"},{\"id\":\"y\",\"text\":\"Second\"}]}";
        for (var type : List.of(QuestionType.MCQ_SINGLE, QuestionType.MCQ_MULTI)) {
            assertKinds(type, choice, List.of("x", "y"), QUESTION_TEXT, ITEM_TEXT, ITEM_TEXT);
        }
        assertKinds(QuestionType.MATCHING, """
                {"left":[{"id":1,"text":"Left"}],"right":[{"id":1,"text":"Right"}]}
                """, List.of("left/1", "right/1"), QUESTION_TEXT, ITEM_TEXT, ITEM_TEXT);
        assertKinds(QuestionType.ORDERING, """
                {"items":[{"id":2,"text":"Second"},{"id":1,"text":"First"}]}
                """, List.of("2", "1"), QUESTION_TEXT, ITEM_TEXT, ITEM_TEXT);
        assertKinds(QuestionType.COMPLIANCE, """
                {"statements":[{"id":1,"text":"Statement","compliant":false}]}
                """, List.of("1"), QUESTION_TEXT, ITEM_TEXT);
        assertKinds(QuestionType.HOTSPOT, """
                {"imageDescription":"A map","regions":[{"id":1,"label":"First"},{"id":2,"description":"Other region"}]}
                """, List.of("1", "2"), QUESTION_TEXT, IMAGE_DESCRIPTION, REGION_LABEL, REGION_DESCRIPTION);
        assertKinds(QuestionType.FILL_GAP, """
                {"text":"One {1}","gaps":[{"id":1,"answer":"word"}],"options":["word","other"]}
                """, List.of("options/0", "options/1"), QUESTION_TEXT, GAP_TEMPLATE, GAP_ANSWER, ITEM_TEXT, ITEM_TEXT);
    }

    @Test
    void distinguishesMissingTranslationsFromInvalidFieldsAndProtectsGapIdentity() {
        var source = new QuestionRevision(UUID.randomUUID(), UUID.randomUUID(), 1, QuestionType.FILL_GAP, Difficulty.EASY,
                "Complete this prompt", """
                {"text":"One {1}; two {2}","gaps":[{"id":1,"answer":"first"},{"id":2,"answer":"second"}]}
                """, "Try this", "Why it works", null, null, Instant.EPOCH, List.of());
        var manifest = TranslationManifest.from(source);
        assertThat(manifest.fields()).extracting(field -> field.key().kind())
                .containsExactly(QUESTION_TEXT, HINT, EXPLANATION, GAP_TEMPLATE, GAP_ANSWER, GAP_ANSWER);
        var template = new Key(GAP_TEMPLATE, null, null);
        var edited = new Field(template, "Dos {2}; uno {1}");
        var partial = manifest.validate(List.of(edited));
        assertThat(partial.status()).isEqualTo(Status.INCOMPLETE);
        assertThat(partial.missingFields()).doesNotContain(template).hasSize(5);
        assertThatThrownBy(() -> manifest.validate(List.of(new Field(template, "Uno {1}; tres {3}"))))
                .isInstanceOf(TranslationException.class).hasMessage("INVALID_CONTENT");
        assertThatThrownBy(() -> manifest.validate(List.of(edited, edited)))
                .isInstanceOf(TranslationException.class).hasMessage("INVALID_CONTENT");
        assertThatThrownBy(() -> manifest.validate(List.of(new Field(new Key(GAP_ANSWER, null, 3), "value"))))
                .isInstanceOf(TranslationException.class).hasMessage("INVALID_CONTENT");
        assertThatThrownBy(() -> manifest.validate(List.of(new Field(new Key(HINT, null, null), "a".repeat(501)))))
                .isInstanceOf(TranslationException.class).hasMessage("INVALID_CONTENT");
    }

    private static void assertKinds(QuestionType type, String content, List<String> keys, Kind... kinds) {
        var options = new ArrayList<QuestionRevision.Option>();
        for (String key : keys) options.add(new QuestionRevision.Option(UUID.randomUUID(), key, options.size()));
        var source = new QuestionRevision(UUID.randomUUID(), UUID.randomUUID(), 1, type, Difficulty.EASY,
                "Source question", content, null, null, null, null, Instant.EPOCH, options);
        var manifest = TranslationManifest.from(source);
        assertThat(manifest.fields()).extracting(field -> field.key().kind()).containsExactly(kinds);
        assertThat(manifest.fields().stream().map(field -> field.key().itemId()).filter(id -> id != null))
                .containsExactlyElementsOf(options.stream().map(QuestionRevision.Option::id).toList());
        var complete = manifest.validate(manifest.fields().stream().map(field -> new Field(field.key(), field.sourceText())).toList());
        assertThat(complete.status()).isEqualTo(Status.COMPLETE);
    }
}
