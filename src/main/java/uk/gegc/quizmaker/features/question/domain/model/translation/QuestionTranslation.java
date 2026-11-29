package uk.gegc.quizmaker.features.question.domain.model.translation;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class QuestionTranslation {
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_FIELDS = 512;
    public static final int MAX_FIELD_LENGTH = 8_192;
    public static final int MAX_PAYLOAD_BYTES = 512 * 1024;
    private QuestionTranslation() { }

    public enum Kind {
        QUESTION_TEXT, HINT, EXPLANATION, ITEM_TEXT, GAP_TEMPLATE, GAP_ANSWER,
        MODEL_ANSWER, IMAGE_DESCRIPTION, REGION_LABEL, REGION_DESCRIPTION
    }

    @Schema(name = "TranslationFieldKey")
    public record Key(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) Kind kind,
                      @Schema(types = {"string", "null"}, format = "uuid",
                              description = "Immutable option/region ID for item or region text only.") UUID itemId,
                      @Schema(types = {"integer", "null"}, format = "int32",
                              description = "Authored gap ID for GAP_ANSWER only.") Integer gapId) { }

    @Schema(name = "RequiredTranslationField")
    public record RequiredField(Key key, String sourceText, int maxLength) {
        @Override public String toString() { return "RequiredTranslationField[redacted]"; }
    }

    @Schema(name = "TranslatedField")
    public record Field(Key key, String text) {
        @Override public String toString() { return "TranslatedField[redacted]"; }
    }

    public record Save(UUID commandId, Integer expectedVersion, List<Field> fields) { }

    public record Material(List<Field> fields, List<Key> missingFields) {
        public Material {
            fields = List.copyOf(fields);
            missingFields = List.copyOf(missingFields);
        }
        public Status status() { return missingFields.isEmpty() ? Status.COMPLETE : Status.INCOMPLETE; }
    }

    public enum Status { INCOMPLETE, COMPLETE }

    public record Version(UUID id, String language, int version, Instant createdAt, Material material) { }

    @Schema(name = "TranslationLanguageSummary")
    public record Language(String language, UUID translationVersionId, int version, Status status) { }
}
