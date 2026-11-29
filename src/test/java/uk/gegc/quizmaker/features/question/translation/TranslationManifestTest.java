package uk.gegc.quizmaker.features.question.translation;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import uk.gegc.quizmaker.features.media.application.RetainedImageService.ImageReference;
import uk.gegc.quizmaker.features.media.config.MediaStorageProperties;
import uk.gegc.quizmaker.features.question.application.QuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.model.translation.TranslationException;
import uk.gegc.quizmaker.features.question.domain.model.translation.TranslationManifest;
import uk.gegc.quizmaker.features.question.infra.factory.QuestionHandlerFactory;
import uk.gegc.quizmaker.features.question.infra.handler.*;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.features.quiz.infra.publication.PublicationContent;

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
                {"text":"One {1}","gaps":[{"id":1,"answer":"word"}]}
                """, List.of(), QUESTION_TEXT, GAP_TEMPLATE, GAP_ANSWER);
    }

    @ParameterizedTest
    @EnumSource(value = QuestionType.class, names = {"MCQ_SINGLE", "MCQ_MULTI", "MATCHING", "ORDERING", "COMPLIANCE"})
    void publishedImageOnlyItemsNeverRequireInventedText(QuestionType type) {
        var publisher = new PublicationContent(new QuestionHandlerFactory(List.of(new McqSingleHandler(),
                new McqMultiHandler(), new MatchingHandler(), new OrderingHandler(), new ComplianceHandler())),
                new MediaStorageProperties());
        var draft = new QuizPublication.Draft(UUID.randomUUID(), UUID.randomUUID(), "Picture quiz", null, "PRIVATE", 5);
        var asset = UUID.randomUUID();
        var retained = new ImageReference(UUID.randomUUID(), UUID.randomUUID(), asset, "fixture/sign.png", "image/png", 64, 8, 8);
        var content = (ObjectNode) QuestionContracts.example(type, QuestionContracts.View.AUTHOR).deepCopy();
        String items = switch (type) {
            case MATCHING -> "left";
            case ORDERING -> "items";
            case COMPLIANCE -> "statements";
            default -> "options";
        };
        var image = (ObjectNode) content.path(items).get(0);
        image.putObject("media").put("assetId", asset.toString());
        image.remove("text");
        for (boolean blank : List.of(false, true)) {
            if (blank) image.put("text", "");
            var question = new QuizPublication.Question(UUID.randomUUID(), type, Difficulty.EASY,
                    "Select the road sign", content.toString(), null, null, null, null);
            var materialized = publisher.materialize(draft, List.of(question),
                    Map.of(question.id(), Map.of(asset, retained)), Instant.EPOCH);
            var source = materialized.revision().items().get(0).question();
            var imageOptionId = source.options().get(0).id();
            assertThat(source.content()).contains("fixture/sign.png");
            assertThat(materialized.images()).singleElement().satisfies(binding -> assertThat(binding.assetId()).isEqualTo(asset));

            var manifest = TranslationManifest.from(source);
            assertThat(manifest.fields().stream().map(field -> field.key().itemId()).filter(id -> id != null))
                    .containsExactlyElementsOf(source.options().stream().skip(1).map(QuestionRevision.Option::id).toList());
            var translated = manifest.fields().stream().map(field -> new Field(field.key(), field.sourceText())).toList();
            assertThat(manifest.validate(translated).status()).isEqualTo(Status.COMPLETE);
            var invented = new ArrayList<>(translated);
            invented.add(new Field(new Key(ITEM_TEXT, imageOptionId, null), "Invented label"));
            assertThatThrownBy(() -> manifest.validate(invented))
                    .isInstanceOf(TranslationException.class).hasMessage("INVALID_CONTENT");
        }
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
        assertThatThrownBy(() -> manifest.validate(List.of(new Field(template, "Uno {01} {1}; dos {2}"))))
                .isInstanceOf(TranslationException.class).hasMessage("INVALID_CONTENT");
        assertThatThrownBy(() -> manifest.validate(List.of(new Field(template, "Uno {2147483648}; dos {2}"))))
                .isInstanceOf(TranslationException.class).hasMessage("INVALID_CONTENT");
        assertThatThrownBy(() -> manifest.validate(List.of(edited, edited)))
                .isInstanceOf(TranslationException.class).hasMessage("INVALID_CONTENT");
        assertThatThrownBy(() -> manifest.validate(List.of(new Field(new Key(GAP_ANSWER, null, 3), "value"))))
                .isInstanceOf(TranslationException.class).hasMessage("INVALID_CONTENT");
        assertThatThrownBy(() -> manifest.validate(List.of(new Field(new Key(HINT, null, null), "a".repeat(501)))))
                .isInstanceOf(TranslationException.class).hasMessage("INVALID_CONTENT");
    }

    @Test
    void sourceOptionAmbiguityBlocksCompletionAndAllowsPartialDrafts() {
        var options = new ArrayList<QuestionRevision.Option>();
        for (int i = 0; i < 7; i++) options.add(new QuestionRevision.Option(UUID.randomUUID(), "options/" + i, i));
        // Legacy authoring in tr-TR can admit "I" and "i" as distinct bank labels.
        var source = new QuestionRevision(UUID.randomUUID(), UUID.randomUUID(), 1, QuestionType.FILL_GAP, Difficulty.EASY,
                "Complete the prompt", """
                {"text":"Select {1}","gaps":[{"id":1,"answer":"I"}],"options":["I","i","two","three","four","five","six"]}
                """, null, null, null, null, Instant.EPOCH, options);
        var manifest = TranslationManifest.from(source);
        var translated = manifest.fields().stream().map(field -> new Field(field.key(), switch (field.sourceText()) {
            case "I" -> "uno";
            case "i" -> "otro";
            default -> field.sourceText();
        })).toList();
        assertThat(manifest.validate(translated.subList(0, translated.size() - 1)).status()).isEqualTo(Status.INCOMPLETE);
        assertThatThrownBy(() -> manifest.validate(translated))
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
