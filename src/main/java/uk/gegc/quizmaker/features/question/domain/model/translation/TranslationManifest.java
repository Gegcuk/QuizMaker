package uk.gegc.quizmaker.features.question.domain.model.translation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import uk.gegc.quizmaker.features.question.application.FillGapContentValidator;
import uk.gegc.quizmaker.features.question.application.HotspotSemantics;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;

import static uk.gegc.quizmaker.features.question.application.FillGapContentValidator.normalizeTranslationAnswer;
import static uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.*;
import static uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.Kind.*;
import static uk.gegc.quizmaker.features.question.domain.model.translation.TranslationException.Reason.*;

public final class TranslationManifest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern GAP = Pattern.compile("\\{([0-9]+)}");
    private final List<RequiredField> fields;
    private final Map<Integer, Integer> sourceGapCounts;

    private TranslationManifest(List<RequiredField> fields, Map<Integer, Integer> sourceGapCounts) {
        if (fields.size() > MAX_FIELDS) throw new TranslationException(CORRUPT);
        this.fields = List.copyOf(fields);
        this.sourceGapCounts = Map.copyOf(sourceGapCounts);
    }

    public List<RequiredField> fields() { return fields; }

    public static TranslationManifest from(QuestionRevision source) {
        JsonNode content;
        try { content = JSON.readTree(source.content()); }
        catch (JsonProcessingException failure) { throw new TranslationException(CORRUPT); }

        var fields = new ArrayList<RequiredField>();
        var options = new HashMap<String, UUID>();
        Map<Integer, Integer> sourceGapCounts = Map.of();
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
                var template = text(content.path("text"));
                add(fields, GAP_TEMPLATE, null, null, template, MAX_FIELD_LENGTH);
                sourceGapCounts = gapCounts(template, CORRUPT);
                if (sourceGapCounts.isEmpty()) throw new TranslationException(CORRUPT);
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
        return new TranslationManifest(fields, sourceGapCounts);
    }

    public Material validate(List<Field> submitted) {
        var required = new HashMap<Key, RequiredField>();
        fields.forEach(field -> required.put(field.key(), field));
        var translated = new HashMap<Key, String>();
        for (var field : submitted) {
            var source = field == null ? null : required.get(field.key());
            if (source == null || !validText(field.text(), source.maxLength())
                    || translated.putIfAbsent(field.key(), field.text()) != null)
                throw new TranslationException(INVALID_CONTENT);
            if (source.key().kind() == GAP_TEMPLATE && !sourceGapCounts.equals(gapCounts(field.text(), INVALID_CONTENT)))
                throw new TranslationException(INVALID_CONTENT);
        }
        var missing = fields.stream().map(RequiredField::key).filter(key -> !translated.containsKey(key)).toList();
        if (missing.isEmpty() && !sourceGapCounts.isEmpty()) validateCompleteFillGap(translated);
        return new Material(submitted, missing);
    }

    private void validateCompleteFillGap(Map<Key, String> translated) {
        ObjectNode content = JSON.createObjectNode();
        var gaps = content.putArray("gaps");
        var sourceBank = new HashMap<String, List<Key>>();
        for (RequiredField field : fields) {
            var key = field.key();
            var value = translated.get(key);
            switch (key.kind()) {
                case GAP_TEMPLATE -> content.put("text", value);
                case GAP_ANSWER -> gaps.addObject().put("id", key.gapId()).put("answer", value);
                case ITEM_TEXT -> {
                    content.withArray("options").add(value);
                    sourceBank.computeIfAbsent(normalizeTranslationAnswer(field.sourceText()), ignored -> new ArrayList<>()).add(key);
                }
                default -> { /* Other translated text does not participate in FILL_GAP validation. */ }
            }
        }
        if (!FillGapContentValidator.validateTranslation(content).valid())
            throw new TranslationException(INVALID_CONTENT);
        if (sourceBank.isEmpty()) return;
        for (RequiredField field : fields) {
            if (field.key().kind() != GAP_ANSWER) continue;
            var candidates = sourceBank.getOrDefault(normalizeTranslationAnswer(field.sourceText()), List.of());
            if (candidates.size() != 1 || !normalizeTranslationAnswer(translated.get(field.key()))
                    .equals(normalizeTranslationAnswer(translated.get(candidates.get(0)))))
                throw new TranslationException(INVALID_CONTENT);
        }
    }

    private static boolean validText(String text, int limit) {
        return text != null && !text.isBlank() && text.codePointCount(0, text.length()) <= limit
                && text.codePoints().noneMatch(cp -> cp >= 0xd800 && cp <= 0xdfff
                        || Character.isISOControl(cp) && cp != '\n' && cp != '\r' && cp != '\t');
    }

    private static Map<Integer, Integer> gapCounts(String text, TranslationException.Reason invalid) {
        var counts = new HashMap<Integer, Integer>();
        var matcher = GAP.matcher(text);
        while (matcher.find()) {
            try { counts.merge(Integer.parseInt(matcher.group(1)), 1, Integer::sum); }
            catch (NumberFormatException failure) { throw new TranslationException(invalid); }
        }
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
            var id = option(options, prefix + item.path("id").asText());
            var label = text(item.path("text"));
            if (label != null && !label.isBlank()) {
                add(fields, ITEM_TEXT, id, null, label, MAX_FIELD_LENGTH);
                continue;
            }
            var asset = item.path("media").path("assetId");
            if (!asset.isTextual()) throw new TranslationException(CORRUPT);
            try { UUID.fromString(asset.textValue()); }
            catch (IllegalArgumentException failure) { throw new TranslationException(CORRUPT); }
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
