package uk.gegc.quizmaker.features.quiz.application.validation;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.path.PathType;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.ai.infra.schema.QuestionSchemaRegistry;
import uk.gegc.quizmaker.features.question.application.QuestionContractException;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

import java.util.EnumMap;
import java.util.Map;

@Component
public class ImportQuestionContentValidator {
    private final Map<QuestionType, Schema> authorSchemas;

    public ImportQuestionContentValidator(QuestionSchemaRegistry questionSchemas) {
        var registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7,
                builder -> builder.schemaRegistryConfig(SchemaRegistryConfig.builder()
                        .failFast(true)
                        .pathType(PathType.JSON_PATH)
                        .build()));
        var schemas = new EnumMap<QuestionType, Schema>(QuestionType.class);
        for (var type : QuestionType.values()) {
            schemas.put(type, registry.getSchema(questionSchemas.getAuthorContentSchema(type)));
        }
        authorSchemas = Map.copyOf(schemas);
    }

    void validate(QuestionType type, JsonNode content) {
        var errors = authorSchemas.get(type).validate(content);
        if (!errors.isEmpty()) {
            // The editable schemas allow extensions and validate only declared fields.
            // Publish the location alone, since validator messages may include input values.
            var location = errors.get(0).getInstanceLocation().toString();
            throw new QuestionContractException("INVALID_SHAPE", "content" + location.substring(1));
        }
    }
}
