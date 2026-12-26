package uk.gegc.quizmaker.features.ai.infra.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.question.application.HotspotSemantics;
import uk.gegc.quizmaker.features.question.application.QuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

import static uk.gegc.quizmaker.features.question.application.FillGapContentValidator.MAX_OPTION_COUNT;
import static uk.gegc.quizmaker.features.question.application.FillGapContentValidator.MIN_DISTRACTOR_COUNT;

/**
 * Registry for JSON schemas used in structured output generation.
 * Provides type-specific schemas for LLM question generation with validation.
 * 
 * Phase 1 of structured output migration - centralizes schema definitions.
 * 
 * Design decision: Using dynamic schema generation rather than static files
 * for easier maintenance and type safety.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class QuestionSchemaRegistry {
    
    private final ObjectMapper objectMapper;

    /** The editable question body shared by authoring clients and imports. */
    public ObjectNode getAuthorContentSchema(QuestionType questionType) {
        return QuestionContracts.schema(questionType, QuestionContracts.View.AUTHOR);
    }
    
    /**
     * Get the JSON schema for a specific question type.
     * 
     * @param questionType The type of question to generate schema for
     * @return JSON schema as JsonNode
     */
    public JsonNode getSchemaForQuestionType(QuestionType questionType) {
        ObjectNode schema = objectMapper.createObjectNode();
        schema.put("$schema", "http://json-schema.org/draft-07/schema#");
        schema.put("type", "object");
        schema.put("additionalProperties", false);
        
        // Add required properties
        ArrayNode required = objectMapper.createArrayNode();
        required.add("questions");
        schema.set("required", required);
        
        // Define properties
        ObjectNode properties = objectMapper.createObjectNode();
        properties.set("questions", createQuestionsArraySchema(questionType));
        schema.set("properties", properties);
        
        log.debug("Generated schema for question type: {}", questionType);
        return schema;
    }

    /**
     * Get the JSON schema for AI generation (media stripped, text required).
     *
     * @param questionType The type of question to generate schema for
     * @return AI-safe JSON schema as JsonNode
     */
    public JsonNode getSchemaForQuestionTypeAi(QuestionType questionType) {
        return getSchemaForQuestionTypeAi(questionType, null);
    }

    /**
     * Get the AI generation schema constrained to the concrete request contract.
     *
     * @param questionType requested question type
     * @param difficulty requested difficulty, or {@code null} when only the type is known
     * @return AI-safe JSON schema as JsonNode
     */
    public JsonNode getSchemaForQuestionTypeAi(QuestionType questionType, Difficulty difficulty) {
        JsonNode requestSchema = getSchemaForQuestionType(questionType);
        ObjectNode aiSchema = toAiSchema(requestSchema);
        constrainQuestionEnum(aiSchema, "type", questionType.name());
        if (difficulty != null) {
            constrainQuestionEnum(aiSchema, "difficulty", difficulty.name());
        }
        if (questionType == QuestionType.FILL_GAP) {
            requireFillGapOptions(aiSchema);
        }
        log.debug("Generated AI schema for question type: {}", questionType);
        return aiSchema;
    }

    private void constrainQuestionEnum(ObjectNode schema, String propertyName, String expectedValue) {
        JsonNode propertyNode = schema
                .path("properties")
                .path("questions")
                .path("items")
                .path("properties")
                .path(propertyName);

        if (!(propertyNode instanceof ObjectNode property)) {
            throw new IllegalStateException("AI question schema is missing property: " + propertyName);
        }

        ArrayNode allowedValues = objectMapper.createArrayNode();
        allowedValues.add(expectedValue);
        property.set("enum", allowedValues);
    }
    
    /**
     * Get a composite schema that supports multiple question types.
     * Uses oneOf to allow different content structures per type.
     * 
     * @return Composite JSON schema
     */
    public JsonNode getCompositeSchema() {
        ObjectNode schema = objectMapper.createObjectNode();
        schema.put("$schema", "http://json-schema.org/draft-07/schema#");
        schema.put("type", "object");
        schema.put("additionalProperties", false);
        
        ArrayNode required = objectMapper.createArrayNode();
        required.add("questions");
        schema.set("required", required);
        
        ObjectNode properties = objectMapper.createObjectNode();
        properties.set("questions", createQuestionsArraySchemaComposite());
        schema.set("properties", properties);
        
        log.debug("Generated composite schema for all question types");
        return schema;
    }

    /**
     * Get a composite schema for AI generation (media stripped, text required).
     *
     * @return AI-safe composite JSON schema
     */
    public JsonNode getCompositeSchemaAi() {
        JsonNode requestSchema = getCompositeSchema();
        ObjectNode aiSchema = toAiSchema(requestSchema);
        log.debug("Generated AI composite schema for all question types");
        return aiSchema;
    }
    
    /**
     * Create the questions array schema for a specific type
     */
    private ObjectNode createQuestionsArraySchema(QuestionType questionType) {
        ObjectNode arraySchema = objectMapper.createObjectNode();
        arraySchema.put("type", "array");
        arraySchema.set("items", createQuestionItemSchema(questionType));
        return arraySchema;
    }
    
    /**
     * Create the questions array schema supporting multiple types (composite)
     */
    private ObjectNode createQuestionsArraySchemaComposite() {
        ObjectNode arraySchema = objectMapper.createObjectNode();
        arraySchema.put("type", "array");
        
        // For composite, we allow any question type with oneOf
        ObjectNode itemSchema = objectMapper.createObjectNode();
        itemSchema.put("type", "object");
        itemSchema.put("additionalProperties", false);
        
        // Base required fields (all fields are required for strict mode)
        ArrayNode required = objectMapper.createArrayNode();
        required.add("questionText");
        required.add("type");
        required.add("difficulty");
        required.add("content");
        required.add("hint");
        required.add("explanation");
        required.add("confidence");
        itemSchema.set("required", required);
        
        // Base properties (common to all types)
        ObjectNode properties = createBaseQuestionProperties();
        itemSchema.set("properties", properties);
        
        arraySchema.set("items", itemSchema);
        return arraySchema;
    }
    
    /**
     * Create schema for a single question item of a specific type
     */
    private ObjectNode createQuestionItemSchema(QuestionType questionType) {
        ObjectNode itemSchema = objectMapper.createObjectNode();
        itemSchema.put("type", "object");
        itemSchema.put("additionalProperties", false);
        
        // Required fields (all fields are required for strict mode)
        ArrayNode required = objectMapper.createArrayNode();
        required.add("questionText");
        required.add("type");
        required.add("difficulty");
        required.add("content");
        required.add("hint");
        required.add("explanation");
        required.add("confidence");
        itemSchema.set("required", required);
        
        // Properties
        ObjectNode properties = createBaseQuestionProperties();
        
        // Add type-specific content schema
        properties.set("content", createContentSchemaForType(questionType));
        
        itemSchema.set("properties", properties);
        return itemSchema;
    }
    
    /**
     * Create base properties common to all question types
     */
    private ObjectNode createBaseQuestionProperties() {
        ObjectNode properties = objectMapper.createObjectNode();
        
        // questionText
        ObjectNode questionText = objectMapper.createObjectNode();
        questionText.put("type", "string");
        questionText.put("description", "The question text/stem");
        questionText.put("minLength", 10);
        questionText.put("maxLength", 1000);
        properties.set("questionText", questionText);
        
        // type
        ObjectNode type = objectMapper.createObjectNode();
        type.put("type", "string");
        type.put("description", "Question type");
        ArrayNode typeEnum = objectMapper.createArrayNode();
        for (QuestionType qt : QuestionType.values()) {
            typeEnum.add(qt.name());
        }
        type.set("enum", typeEnum);
        properties.set("type", type);
        
        // difficulty
        ObjectNode difficulty = objectMapper.createObjectNode();
        difficulty.put("type", "string");
        difficulty.put("description", "Difficulty level");
        ArrayNode difficultyEnum = objectMapper.createArrayNode();
        difficultyEnum.add("EASY");
        difficultyEnum.add("MEDIUM");
        difficultyEnum.add("HARD");
        difficulty.set("enum", difficultyEnum);
        properties.set("difficulty", difficulty);
        
        // hint (required for strict mode)
        ObjectNode hint = objectMapper.createObjectNode();
        hint.put("type", "string");
        hint.put("description", "Hint text to guide the user");
        hint.put("maxLength", 500);
        properties.set("hint", hint);
        
        // explanation (required for strict mode)
        ObjectNode explanation = objectMapper.createObjectNode();
        explanation.put("type", "string");
        explanation.put("description", "Explanation of the answer");
        explanation.put("maxLength", 2000);
        properties.set("explanation", explanation);
        
        // content (type-specific structure - generic for composite)
        ObjectNode content = objectMapper.createObjectNode();
        content.put("type", "object");
        content.put("additionalProperties", false);
        content.put("description", "Type-specific content structure");
        properties.set("content", content);
        
        // confidence (required for strict mode)
        ObjectNode confidence = objectMapper.createObjectNode();
        confidence.put("type", "number");
        confidence.put("description", "Confidence score 0.0-1.0");
        confidence.put("minimum", 0.0);
        confidence.put("maximum", 1.0);
        properties.set("confidence", confidence);
        
        return properties;
    }
    
    /**
     * Create type-specific content schema.
     * The content field structure varies by question type.
     */
    private ObjectNode createContentSchemaForType(QuestionType questionType) {
        return switch (questionType) {
            case MCQ_SINGLE, MCQ_MULTI -> createMcqContentSchema(questionType == QuestionType.MCQ_MULTI);
            case TRUE_FALSE -> createTrueFalseContentSchema();
            case OPEN -> createOpenContentSchema();
            case FILL_GAP -> createFillGapContentSchema();
            case ORDERING -> createOrderingContentSchema();
            case MATCHING -> createMatchingContentSchema();
            case HOTSPOT -> createHotspotContentSchema();
            case COMPLIANCE -> createComplianceContentSchema();
        };
    }
    
    /**
     * Schema for MCQ content (options with correctness)
     * Prompt template shows: {"id": "a", "text": "...", "correct": false}
     * Parser validates: text and correct (id is optional but recommended)
     * <p>
     * MCQ_SINGLE: Exactly 4 options (aligned with prompt template requirement)
     * MCQ_MULTI: 4-6 options (flexible for multiple correct answers)
     */
    private ObjectNode createMcqContentSchema(boolean multipleCorrect) {
        ObjectNode content = objectMapper.createObjectNode();
        content.put("type", "object");
        content.put("additionalProperties", false);
        
        ArrayNode required = objectMapper.createArrayNode();
        required.add("options");
        content.set("required", required);
        
        ObjectNode properties = objectMapper.createObjectNode();
        
        // options array
        ObjectNode options = objectMapper.createObjectNode();
        options.put("type", "array");
        
        // MCQ_SINGLE: exactly 4 options to match prompt
        // MCQ_MULTI: 4-6 options for flexibility
        if (multipleCorrect) {
            options.put("minItems", 4);
            options.put("maxItems", 6);
            options.put("description", "Options for MCQ_MULTI (4-6 options, at least 1 correct)");
        } else {
            options.put("minItems", 4);
            options.put("maxItems", 4);
            options.put("description", "Options for MCQ_SINGLE (exactly 4 options, exactly 1 correct)");
        }
        
        ObjectNode optionItem = objectMapper.createObjectNode();
        optionItem.put("type", "object");
        optionItem.put("additionalProperties", false);
        
        ArrayNode optionRequired = objectMapper.createArrayNode();
        optionRequired.add("id");
        optionRequired.add("correct");
        optionItem.set("required", optionRequired);
        
        ObjectNode optionProps = objectMapper.createObjectNode();
        
        // id field (required for strict mode)
        ObjectNode optionId = objectMapper.createObjectNode();
        optionId.put("type", "string");
        optionId.put("description", "Identifier (a, b, c, d, etc.)");
        optionProps.set("id", optionId);
        
        ObjectNode optionText = objectMapper.createObjectNode();
        optionText.put("type", "string");
        optionText.put("description", "Option text");
        optionProps.set("text", optionText);

        optionProps.set("media", createMediaSchema());
        
        ObjectNode optionCorrect = objectMapper.createObjectNode();
        optionCorrect.put("type", "boolean");
        optionCorrect.put("description", "Whether this option is correct");
        optionProps.set("correct", optionCorrect);
        
        optionItem.set("properties", optionProps);
        optionItem.set("anyOf", createTextOrMediaAnyOf());
        options.set("items", optionItem);
        
        properties.set("options", options);
        content.set("properties", properties);
        
        return content;
    }
    
    /**
     * Schema for TRUE/FALSE content
     * Parser expects: content.answer (boolean)
     */
    private ObjectNode createTrueFalseContentSchema() {
        ObjectNode content = objectMapper.createObjectNode();
        content.put("type", "object");
        content.put("additionalProperties", false);
        
        ArrayNode required = objectMapper.createArrayNode();
        required.add("answer");
        content.set("required", required);
        
        ObjectNode properties = objectMapper.createObjectNode();
        
        ObjectNode answer = objectMapper.createObjectNode();
        answer.put("type", "boolean");
        answer.put("description", "The correct answer (true or false)");
        properties.set("answer", answer);
        
        content.set("properties", properties);
        return content;
    }
    
    /**
     * Schema for OPEN question content
     */
    private ObjectNode createOpenContentSchema() {
        ObjectNode content = objectMapper.createObjectNode();
        content.put("type", "object");
        content.put("additionalProperties", false);
        
        ArrayNode required = objectMapper.createArrayNode();
        required.add("answer");
        content.set("required", required);
        
        ObjectNode properties = objectMapper.createObjectNode();
        
        ObjectNode answer = objectMapper.createObjectNode();
        answer.put("type", "string");
        answer.put("description", "Model answer for the open question");
        properties.set("answer", answer);
        
        content.set("properties", properties);
        return content;
    }
    
    /**
     * Schema for FILL_GAP content
     * Parser expects: content.text (string with {N} markers),
     * content.gaps [{id: int, answer: string}],
     * and optional content.options (array of strings: correct answers + bounded distractors)
     * Example: {"text": "Java is a {1} language", "gaps": [{"id": 1, "answer": "programming"}], "options": ["programming", "..."]}
     */
    private ObjectNode createFillGapContentSchema() {
        ObjectNode content = objectMapper.createObjectNode();
        content.put("type", "object");
        content.put("description",
                "Fill-gap content supports both legacy/manual typed-answer questions and drag-and-drop questions. " +
                        "'options' is optional for manually created and legacy fill-gap questions. " +
                        "If omitted, render blanks for typed answers. If present, render the values as drag-and-drop options.");
        content.put("additionalProperties", false);
        
        ArrayNode required = objectMapper.createArrayNode();
        required.add("text");
        required.add("gaps");
        content.set("required", required);
        
        ObjectNode properties = objectMapper.createObjectNode();
        
        ObjectNode text = objectMapper.createObjectNode();
        text.put("type", "string");
        text.put("description", "Text with gaps marked as {N} where N is the gap ID (e.g., {1}, {2}, {3}). Example: 'The capital of France is {1}'");
        properties.set("text", text);
        
        ObjectNode gaps = objectMapper.createObjectNode();
        gaps.put("type", "array");
        gaps.put("description", "Array of gaps with sequential IDs (1, 2, 3...) and correct answers. Each {N} in text must have a matching gap with id=N");
        gaps.put("minItems", 1);
        gaps.put("maxItems", 3);
        
        ObjectNode gapItem = objectMapper.createObjectNode();
        gapItem.put("type", "object");
        gapItem.put("additionalProperties", false);
        
        ArrayNode gapRequired = objectMapper.createArrayNode();
        gapRequired.add("id");
        gapRequired.add("answer");
        gapItem.set("required", gapRequired);
        
        ObjectNode gapProps = objectMapper.createObjectNode();
        
        ObjectNode gapId = objectMapper.createObjectNode();
        gapId.put("type", "integer");
        gapId.put("description", "Sequential gap ID starting from 1, matching {N} placeholder in text");
        gapId.put("minimum", 1);
        gapProps.set("id", gapId);
        
        ObjectNode gapAnswer = objectMapper.createObjectNode();
        gapAnswer.put("type", "string");
        gapAnswer.put("description", "Correct answer for this gap");
        gapAnswer.put("minLength", 1);
        gapProps.set("answer", gapAnswer);
        
        gapItem.set("properties", gapProps);
        gaps.set("items", gapItem);
        properties.set("gaps", gaps);

        ObjectNode options = objectMapper.createObjectNode();
        options.put("type", "array");
        options.put("description",
                "Optional drag-and-drop answer pool. If provided, it must include every gaps[].answer value " +
                        "plus at least 6 plausible but incorrect distractors from the same domain/category as the correct answers. " +
                        "Prefer 6-7 distractors, but bounded additional distractors are valid when the complete pool " +
                        "contains no more than 10 total options. " +
                        "Distractors should be grammatically compatible with the sentence, clearly wrong for the source content, " +
                        "and must not be synonyms or alternate correct answers. " +
                        "Total size must be at least gaps.length + 6 and at most 10. " +
                        "Options must be unique after trimming and case-insensitive comparison.");
        options.put("minItems", MIN_DISTRACTOR_COUNT + 1);
        options.put("maxItems", MAX_OPTION_COUNT);

        ObjectNode optionItem = objectMapper.createObjectNode();
        optionItem.put("type", "string");
        optionItem.put("description", "A possible answer (correct or distractor)");
        options.set("items", optionItem);

        properties.set("options", options);

        content.set("properties", properties);
        return content;
    }

    private void requireFillGapOptions(ObjectNode schema) {
        JsonNode contentNode = schema
                .path("properties")
                .path("questions")
                .path("items")
                .path("properties")
                .path("content");

        if (!(contentNode instanceof ObjectNode content)) {
            return;
        }

        ArrayNode required;
        JsonNode requiredNode = content.get("required");
        if (requiredNode instanceof ArrayNode existingRequired) {
            required = existingRequired;
        } else {
            required = objectMapper.createArrayNode();
            content.set("required", required);
        }

        for (JsonNode req : required) {
            if ("options".equals(req.asText())) {
                return;
            }
        }

        required.add("options");
    }

    private ObjectNode toAiSchema(JsonNode requestSchema) {
        if (!(requestSchema instanceof ObjectNode requestObject)) {
            log.warn("Expected ObjectNode for request schema, got: {}", requestSchema == null ? "null" : requestSchema.getNodeType());
            return objectMapper.createObjectNode();
        }

        ObjectNode aiSchema = requestObject.deepCopy();
        stripMediaFromSchema(aiSchema);
        return aiSchema;
    }

    private void stripMediaFromSchema(JsonNode node) {
        if (node == null) {
            return;
        }

        if (node.isObject()) {
            ObjectNode obj = (ObjectNode) node;

            boolean removedMedia = removeMediaFromProperties(obj);
            boolean removedAnyOf = removeMediaAnyOf(obj);
            removeRequiredField(obj, "media");

            if (removedMedia || removedAnyOf) {
                ensureTextRequired(obj);
            }

            obj.fields().forEachRemaining(entry -> stripMediaFromSchema(entry.getValue()));
            return;
        }

        if (node.isArray()) {
            for (JsonNode item : node) {
                stripMediaFromSchema(item);
            }
        }
    }

    private boolean removeMediaFromProperties(ObjectNode obj) {
        JsonNode propertiesNode = obj.get("properties");
        if (propertiesNode instanceof ObjectNode properties && properties.has("media")) {
            properties.remove("media");
            return true;
        }
        return false;
    }

    private boolean removeMediaAnyOf(ObjectNode obj) {
        JsonNode anyOfNode = obj.get("anyOf");
        if (anyOfNode == null || !anyOfNode.isArray()) {
            return false;
        }

        for (JsonNode anyOfItem : anyOfNode) {
            JsonNode required = anyOfItem.get("required");
            if (required != null && required.isArray()) {
                for (JsonNode req : required) {
                    if ("media".equals(req.asText())) {
                        obj.remove("anyOf");
                        return true;
                    }
                }
            }
        }

        return false;
    }

    private void removeRequiredField(ObjectNode obj, String fieldName) {
        JsonNode requiredNode = obj.get("required");
        if (requiredNode == null || !requiredNode.isArray()) {
            return;
        }

        ArrayNode required = (ArrayNode) requiredNode;
        for (int i = required.size() - 1; i >= 0; i--) {
            if (fieldName.equals(required.get(i).asText())) {
                required.remove(i);
            }
        }
    }

    private void ensureTextRequired(ObjectNode obj) {
        JsonNode propertiesNode = obj.get("properties");
        if (!(propertiesNode instanceof ObjectNode properties) || !properties.has("text")) {
            return;
        }

        ArrayNode required;
        JsonNode requiredNode = obj.get("required");
        if (requiredNode instanceof ArrayNode arrayNode) {
            required = arrayNode;
        } else {
            required = objectMapper.createArrayNode();
            obj.set("required", required);
        }

        for (JsonNode req : required) {
            if ("text".equals(req.asText())) {
                return;
            }
        }

        required.add("text");
    }

    private ObjectNode createMediaSchema() {
        ObjectNode media = objectMapper.createObjectNode();
        media.put("type", "object");
        media.put("description", "Optional media reference (human-provided only, not AI-generated). Responses may include additional resolved fields.");
        media.put("additionalProperties", false);

        ArrayNode required = objectMapper.createArrayNode();
        required.add("assetId");
        media.set("required", required);

        ObjectNode properties = objectMapper.createObjectNode();
        ObjectNode assetId = objectMapper.createObjectNode();
        assetId.put("type", "string");
        assetId.put("format", "uuid");
        assetId.put("description", "Media asset identifier (must reference an existing, ready image asset uploaded via media library)");
        properties.set("assetId", assetId);
        media.set("properties", properties);

        return media;
    }

    private ArrayNode createTextOrMediaAnyOf() {
        ArrayNode anyOf = objectMapper.createArrayNode();

        ObjectNode textRequired = objectMapper.createObjectNode();
        ArrayNode textRequiredFields = objectMapper.createArrayNode();
        textRequiredFields.add("text");
        textRequired.set("required", textRequiredFields);
        anyOf.add(textRequired);

        ObjectNode mediaRequired = objectMapper.createObjectNode();
        ArrayNode mediaRequiredFields = objectMapper.createArrayNode();
        mediaRequiredFields.add("media");
        mediaRequired.set("required", mediaRequiredFields);
        anyOf.add(mediaRequired);

        return anyOf;
    }
    
    /**
     * Schema for ORDERING content
     * Parser expects: content.items [{id: int, text: string}] with unique sequential IDs
     * CRITICAL: Items MUST be listed in the CORRECT order (1, 2, 3, 4, 5)
     */
    private ObjectNode createOrderingContentSchema() {
        ObjectNode content = objectMapper.createObjectNode();
        content.put("type", "object");
        content.put("additionalProperties", false);
        content.put("description", "CRITICAL: List items in the CORRECT sequential order. Use IDs 1,2,3,4,5 to indicate the proper sequence. The system will shuffle for display.");
        
        ArrayNode required = objectMapper.createArrayNode();
        required.add("items");
        content.set("required", required);
        
        ObjectNode properties = objectMapper.createObjectNode();
        
        ObjectNode items = objectMapper.createObjectNode();
        items.put("type", "array");
        items.put("description", "Items listed in CORRECT order with sequential IDs (1=first, 2=second, 3=third, etc.). System shuffles for display.");
        items.put("minItems", 3);
        items.put("maxItems", 10);
        
        ObjectNode itemSchema = objectMapper.createObjectNode();
        itemSchema.put("type", "object");
        itemSchema.put("additionalProperties", false);
        
        ArrayNode itemRequired = objectMapper.createArrayNode();
        itemRequired.add("id");
        itemSchema.set("required", itemRequired);
        
        ObjectNode itemProps = objectMapper.createObjectNode();
        
        ObjectNode itemId = objectMapper.createObjectNode();
        itemId.put("type", "integer");
        itemId.put("description", "Sequential ID matching position in correct order (1=first, 2=second, 3=third, etc.)");
        itemId.put("minimum", 1);
        itemProps.set("id", itemId);
        
        ObjectNode itemText = objectMapper.createObjectNode();
        itemText.put("type", "string");
        itemText.put("description", "Clear, self-contained text describing this step/stage in the sequence");
        itemText.put("minLength", 5);
        itemText.put("maxLength", 200);
        itemProps.set("text", itemText);

        itemProps.set("media", createMediaSchema());
        
        itemSchema.set("properties", itemProps);
        itemSchema.set("anyOf", createTextOrMediaAnyOf());
        items.set("items", itemSchema);
        
        properties.set("items", items);
        content.set("properties", properties);
        return content;
    }
    
    /**
     * Schema for MATCHING content
     * Prompt template shows: left: [{id, text, matchId}], right: [{id, text}]
     * Parser: Generic (accepts any content structure)
     */
    private ObjectNode createMatchingContentSchema() {
        ObjectNode content = objectMapper.createObjectNode();
        content.put("type", "object");
        content.put("additionalProperties", false);
        
        ArrayNode required = objectMapper.createArrayNode();
        required.add("left");
        required.add("right");
        content.set("required", required);
        
        ObjectNode properties = objectMapper.createObjectNode();
        
        // Left items array (with matchId pointing to right item)
        ObjectNode left = objectMapper.createObjectNode();
        left.put("type", "array");
        left.put("description", "Left items to be matched (with matchId references)");
        left.put("minItems", 4);
        
        ObjectNode leftItem = objectMapper.createObjectNode();
        leftItem.put("type", "object");
        leftItem.put("additionalProperties", false);
        
        ArrayNode leftRequired = objectMapper.createArrayNode();
        leftRequired.add("id");
        leftRequired.add("matchId");
        leftItem.set("required", leftRequired);
        
        ObjectNode leftProps = objectMapper.createObjectNode();
        
        ObjectNode leftId = objectMapper.createObjectNode();
        leftId.put("type", "integer");
        leftId.put("description", "Unique ID for this left item");
        leftProps.set("id", leftId);
        
        ObjectNode leftText = objectMapper.createObjectNode();
        leftText.put("type", "string");
        leftText.put("description", "Text content of left item");
        leftProps.set("text", leftText);

        leftProps.set("media", createMediaSchema());
        
        ObjectNode matchId = objectMapper.createObjectNode();
        matchId.put("type", "integer");
        matchId.put("description", "ID of the matching right item");
        leftProps.set("matchId", matchId);
        
        leftItem.set("properties", leftProps);
        leftItem.set("anyOf", createTextOrMediaAnyOf());
        left.set("items", leftItem);
        properties.set("left", left);
        
        // Right items array
        ObjectNode right = objectMapper.createObjectNode();
        right.put("type", "array");
        right.put("description", "Right items to be matched against");
        right.put("minItems", 4);
        
        ObjectNode rightItem = objectMapper.createObjectNode();
        rightItem.put("type", "object");
        rightItem.put("additionalProperties", false);
        
        ArrayNode rightRequired = objectMapper.createArrayNode();
        rightRequired.add("id");
        rightItem.set("required", rightRequired);
        
        ObjectNode rightProps = objectMapper.createObjectNode();
        
        ObjectNode rightId = objectMapper.createObjectNode();
        rightId.put("type", "integer");
        rightId.put("description", "Unique ID for this right item");
        rightProps.set("id", rightId);
        
        ObjectNode rightText = objectMapper.createObjectNode();
        rightText.put("type", "string");
        rightText.put("description", "Text content of right item");
        rightProps.set("text", rightText);

        rightProps.set("media", createMediaSchema());
        
        rightItem.set("properties", rightProps);
        rightItem.set("anyOf", createTextOrMediaAnyOf());
        right.set("items", rightItem);
        properties.set("right", right);
        
        content.set("properties", properties);
        return content;
    }
    
    /**
     * Schema for HOTSPOT content
     * Parser expects: content.imageUrl and content.regions [{id: int, x: int, y: int, width: int, height: int, correct: boolean}]
     */
    private ObjectNode createHotspotContentSchema() {
        ObjectNode content = objectMapper.createObjectNode();
        content.put("type", "object");
        content.put("additionalProperties", false);
        
        ArrayNode required = objectMapper.createArrayNode();
        required.add("imageUrl");
        required.add("imageDescription");
        required.add("regions");
        content.set("required", required);
        
        ObjectNode properties = objectMapper.createObjectNode();
        
        ObjectNode imageUrl = objectMapper.createObjectNode();
        imageUrl.put("type", "string");
        imageUrl.put("description", "URL or reference to the image");
        properties.set("imageUrl", imageUrl);
        properties.set("imageDescription", hotspotDescription(HotspotSemantics.IMAGE_DESCRIPTION_LIMIT));
        
        ObjectNode regions = objectMapper.createObjectNode();
        regions.put("type", "array");
        regions.put("description", "Clickable hotspot regions with unique IDs");
        regions.put("minItems", 2);
        regions.put("maxItems", 6);
        
        ObjectNode regionItem = objectMapper.createObjectNode();
        regionItem.put("type", "object");
        regionItem.put("additionalProperties", false);
        
        ArrayNode regionRequired = objectMapper.createArrayNode();
        regionRequired.add("id");
        regionRequired.add("x");
        regionRequired.add("y");
        regionRequired.add("width");
        regionRequired.add("height");
        regionRequired.add("correct");
        regionRequired.add("label");
        regionRequired.add("description");
        regionItem.set("required", regionRequired);
        
        ObjectNode regionProps = objectMapper.createObjectNode();
        
        ObjectNode id = objectMapper.createObjectNode();
        id.put("type", "integer");
        id.put("description", "Unique ID for this region");
        regionProps.set("id", id);
        
        ObjectNode x = objectMapper.createObjectNode();
        x.put("type", "integer");
        x.put("description", "X coordinate (non-negative)");
        x.put("minimum", 0);
        regionProps.set("x", x);
        
        ObjectNode y = objectMapper.createObjectNode();
        y.put("type", "integer");
        y.put("description", "Y coordinate (non-negative)");
        y.put("minimum", 0);
        regionProps.set("y", y);
        
        ObjectNode width = objectMapper.createObjectNode();
        width.put("type", "integer");
        width.put("description", "Width of the region (non-negative)");
        width.put("minimum", 0);
        regionProps.set("width", width);
        
        ObjectNode height = objectMapper.createObjectNode();
        height.put("type", "integer");
        height.put("description", "Height of the region (non-negative)");
        height.put("minimum", 0);
        regionProps.set("height", height);
        
        ObjectNode correct = objectMapper.createObjectNode();
        correct.put("type", "boolean");
        correct.put("description", "Whether this region is a correct hotspot");
        regionProps.set("correct", correct);
        regionProps.set("label", hotspotDescription(HotspotSemantics.LABEL_LIMIT));
        regionProps.set("description", hotspotDescription(HotspotSemantics.REGION_DESCRIPTION_LIMIT));
        
        regionItem.set("properties", regionProps);
        regions.set("items", regionItem);
        
        properties.set("regions", regions);
        content.set("properties", properties);
        return content;
    }

    private ObjectNode hotspotDescription(int maximum) {
        ObjectNode text = objectMapper.createObjectNode();
        text.put("type", "string");
        text.put("minLength", 1);
        text.put("maxLength", maximum);
        return text;
    }
    
    /**
     * Schema for COMPLIANCE content
     * Parser expects: content.statements [{id: int, text: string, compliant: boolean}]
     */
    private ObjectNode createComplianceContentSchema() {
        ObjectNode content = objectMapper.createObjectNode();
        content.put("type", "object");
        content.put("additionalProperties", false);
        
        ArrayNode required = objectMapper.createArrayNode();
        required.add("statements");
        content.set("required", required);
        
        ObjectNode properties = objectMapper.createObjectNode();
        
        ObjectNode statements = objectMapper.createObjectNode();
        statements.put("type", "array");
        statements.put("description", "Compliance statements with unique IDs");
        statements.put("minItems", 2);
        statements.put("maxItems", 6);
        
        ObjectNode statementItem = objectMapper.createObjectNode();
        statementItem.put("type", "object");
        statementItem.put("additionalProperties", false);
        
        ArrayNode statementRequired = objectMapper.createArrayNode();
        statementRequired.add("id");
        statementRequired.add("compliant");
        statementItem.set("required", statementRequired);
        
        ObjectNode statementProps = objectMapper.createObjectNode();
        
        ObjectNode id = objectMapper.createObjectNode();
        id.put("type", "integer");
        id.put("description", "Unique ID for this statement");
        statementProps.set("id", id);
        
        ObjectNode text = objectMapper.createObjectNode();
        text.put("type", "string");
        text.put("description", "The compliance statement or action");
        statementProps.set("text", text);

        statementProps.set("media", createMediaSchema());
        
        ObjectNode compliant = objectMapper.createObjectNode();
        compliant.put("type", "boolean");
        compliant.put("description", "Whether this statement/action is compliant");
        statementProps.set("compliant", compliant);
        
        statementItem.set("properties", statementProps);
        statementItem.set("anyOf", createTextOrMediaAnyOf());
        statements.set("items", statementItem);
        
        properties.set("statements", statements);
        content.set("properties", properties);
        return content;
    }
}
