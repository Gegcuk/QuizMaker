package uk.gegc.quizmaker.features.assignment.api;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.CapacityEnforcement;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

@Component
@ConditionalOnProperty(name = AssignmentDraftController.ENABLED_PROPERTY, havingValue = "true")
public class AssignmentDraftOpenApi implements GlobalOpenApiCustomizer {
    @Override
    public void customise(OpenAPI api) {
        if (api.getComponents() == null || api.getComponents().getSchemas() == null) return;
        var schemas = api.getComponents().getSchemas();
        for (String name : List.of("ProblemDetail", "AssignmentPublicationValidationProblem")) {
            Schema<?> problem = schemas.get(name);
            if (problem == null || problem.getProperties() == null) continue;
            for (String field : List.of("type", "instance")) {
                var property = problem.getProperties().get(field);
                if (property != null) property.setFormat("uri-reference");
            }
        }
        var capacity = schemas.get("AssignmentDraftCapacity");
        if (capacity == null) return;

        // A nullable enum needs a union: null is not an enum value of the non-null branch.
        var enforcement = new StringSchema();
        enforcement.setEnum(Arrays.stream(CapacityEnforcement.values()).map(Enum::name).toList());
        capacity.addProperty("enforcement", new ComposedSchema()
                .anyOf(List.of(enforcement, new Schema<>().types(Set.of("null")))));
    }
}
