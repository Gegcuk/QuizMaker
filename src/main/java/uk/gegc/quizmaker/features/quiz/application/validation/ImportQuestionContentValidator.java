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
import uk.gegc.quizmaker.features.question.application.QuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.infra.mapping.QuestionImportMapper;
import uk.gegc.quizmaker.features.quiz.api.dto.imports.QuestionImportDto;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcImportQuestionContent;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

@Component
public class ImportQuestionContentValidator {
    private final Map<QuestionType, Schema> authorSchemas;
    private final QuestionImportMapper mapper;
    private final JdbcImportQuestionContent storage;

    public ImportQuestionContentValidator(QuestionSchemaRegistry questionSchemas, QuestionImportMapper mapper,
                                          JdbcImportQuestionContent storage) {
        this.mapper = mapper;
        this.storage = storage;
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
        if (content == null || content.isNull()) {
            throw new QuestionContractException("INVALID_SHAPE", "content");
        }
        var errors = authorSchemas.get(type).validate(content);
        if (!errors.isEmpty()) {
            // The editable schemas allow extensions and validate only declared fields.
            // Publish the location alone, since validator messages may include input values.
            var error = errors.get(0);
            var location = error.getInstanceLocation();
            if ("required".equals(error.getKeyword()) && error.getProperty() != null) {
                location = location.append(error.getProperty());
            }
            throw new QuestionContractException("INVALID_SHAPE", "content" + location.toString().substring(1));
        }
    }

    void validateStoredContent(List<QuestionImportDto> questions) {
        if (questions.isEmpty()) {
            return;
        }
        var stored = storage.projectStoredJson(questions.stream().map(mapper::toStoredContent).toList());
        if (stored.size() != questions.size()) {
            throw new IllegalStateException("Incomplete import content projection");
        }
        for (int i = 0; i < stored.size(); i++) {
            QuestionContracts.read(questions.get(i).type(), QuestionContracts.View.AUTHOR, stored.get(i));
        }
    }
}
