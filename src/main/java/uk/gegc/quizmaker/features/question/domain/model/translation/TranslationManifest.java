package uk.gegc.quizmaker.features.question.domain.model.translation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import uk.gegc.quizmaker.features.question.application.HotspotSemantics;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;

import static uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.*;
import static uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.Kind.*;
import static uk.gegc.quizmaker.features.question.domain.model.translation.TranslationException.Reason.*;

public final class TranslationManifest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern GAP = Pattern.compile("\\{[0-9]+}");
    private final List<RequiredField> fields;

    private TranslationManifest(List<RequiredField> fields) {
        if (fields.size() > MAX_FIELDS) throw new TranslationException(CORRUPT);
        this.fields = List.copyOf(fields);
    }

    public List<RequiredField> fields() { return fields; }

    public static TranslationManifest from(QuestionRevision source) {
        JsonNode content;
        try { content = JSON.readTree(source.content()); }
        catch (JsonProcessingException failure) { throw new TranslationException(CORRUPT); }

        var fields = new ArrayList<RequiredField>();
        var options = new HashMap<String, UUID>();
        source.options().forEach(option -> options.put(option.sourceKey(), option.id()));
        add(fields, QUESTION_TEXT, null, null, source.questionText(), 1000);
        optional(fields, HINT, null, source.hint(), 500);
        optional(fields, EXPLANATION, null, source.explanation(), 2000);
        switch (source.type()) {
            case MCQ_SINGLE, MCQ_MULTI -> items(fields, options, content.path("options"), "");
            case ORDERING -> items(fields, options, content.path("items"), "");
            case COMPLIANCE -> items(fields, options, content.path("statements"), "");
            case MATCHING -> {
                items(fields, options, content.path("left"), "left/");
                items(fields, options, content.path("right"), "right/");
            }
            case HOTSPOT -> {
                optional(fields, IMAGE_DESCRIPTION, null, text(content.path("imageDescription")),
                        HotspotSemantics.IMAGE_DESCRIPTION_LIMIT);
                for (JsonNode region : array(content.path("regions"))) {
                    var id = option(options, region.path("id").asText());
                    optional(fields, REGION_LABEL, id, text(region.path("label")), HotspotSemantics.LABEL_LIMIT);
                    optional(fields, REGION_DESCRIPTION, id, text(region.path("description")),
                            HotspotSemantics.REGION_DESCRIPTION_LIMIT);
                }
            }
            case FILL_GAP -> {
                add(fields, GAP_TEMPLATE, null, null, text(content.path("text")), MAX_FIELD_LENGTH);
                for (JsonNode gap : array(content.path("gaps"))) {
                    var gapId = gap.path("id");
                    if (!gapId.isIntegralNumber() || !gapId.canConvertToInt()) throw new TranslationException(CORRUPT);
                    add(fields, GAP_ANSWER, null, gapId.intValue(), text(gap.path("answer")), MAX_FIELD_LENGTH);
                }
                var labels = content.path("options");
                if (!labels.isMissingNode() && !labels.isNull()) {
                    int position = 0;
                    for (JsonNode label : array(labels)) {
                        add(fields, ITEM_TEXT, option(options, "options/" + position++), null, text(label), MAX_FIELD_LENGTH);
                    }
                }
            }
            case OPEN -> add(fields, MODEL_ANSWER, null, null, text(content.path("answer")), MAX_FIELD_LENGTH);
            case TRUE_FALSE -> { /* No authored answer text. */ }
        }
        if (!options.isEmpty() || new HashSet<>(fields.stream().map(RequiredField::key).toList()).size() != fields.size())
            throw new TranslationException(CORRUPT);
        return new TranslationManifest(fields);
    }

    public Material validate(List<Field> submitted) {
        var required = new HashMap<Key, RequiredField>();
        fields.forEach(field -> required.put(field.key(), field));
        var seen = new HashSet<Key>();
        for (var field : submitted) {
            var source = field == null ? null : required.get(field.key());
            if (source == null || !seen.add(field.key()) || !validText(field.text(), source.maxLength()))
                throw new TranslationException(INVALID_CONTENT);
            if (source.key().kind() == GAP_TEMPLATE && !gaps(source.sourceText()).equals(gaps(field.text())))
                throw new TranslationException(INVALID_CONTENT);
        }
        return new Material(submitted, fields.stream().map(RequiredField::key).filter(key -> !seen.contains(key)).toList());
    }

    private static boolean validText(String text, int limit) {
        return text != null && !text.isBlank() && text.codePointCount(0, text.length()) <= limit
                && text.codePoints().noneMatch(cp -> cp >= 0xd800 && cp <= 0xdfff
                        || Character.isISOControl(cp) && cp != '\n' && cp != '\r' && cp != '\t');
    }

    private static Map<String, Integer> gaps(String text) {
        var counts = new HashMap<String, Integer>();
        GAP.matcher(text).results().forEach(match -> counts.merge(match.group(), 1, Integer::sum));
        return counts;
    }

    private static JsonNode array(JsonNode node) {
        if (!node.isArray() || node.size() > MAX_FIELDS) throw new TranslationException(CORRUPT);
        return node;
    }

    private static String text(JsonNode value) {
        if (value.isMissingNode() || value.isNull()) return null;
        if (!value.isTextual()) throw new TranslationException(CORRUPT);
        return value.textValue();
    }

    private static UUID option(Map<String, UUID> options, String key) {
        var id = options.remove(key);
        if (id == null) throw new TranslationException(CORRUPT);
        return id;
    }

    private static void items(List<RequiredField> fields, Map<String, UUID> options, JsonNode items, String prefix) {
        for (JsonNode item : array(items)) {
            add(fields, ITEM_TEXT, option(options, prefix + item.path("id").asText()), null,
                    text(item.path("text")), MAX_FIELD_LENGTH);
        }
    }

    private static void optional(List<RequiredField> fields, Kind kind, UUID itemId, String text, int limit) {
        if (text != null && !text.isBlank()) add(fields, kind, itemId, null, text, limit);
    }

    private static void add(List<RequiredField> fields, Kind kind, UUID itemId, Integer gapId, String text, int limit) {
        if (text == null || text.isBlank()) throw new TranslationException(CORRUPT);
        fields.add(new RequiredField(new Key(kind, itemId, gapId), text, limit));
    }
}
