package uk.gegc.quizmaker.features.quiz.api;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.NumberSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.media.UUIDSchema;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioPredicate;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;

/** A recursive reference keeps Springdoc from expanding nested groups during schema discovery. */
@Component
public final class ScenarioRulesOpenApi implements GlobalOpenApiCustomizer {
    private static final String COMPONENTS = "#/components/schemas/";
    private static final String PREDICATE = "QuizScenarioPredicate";
    static final String PREDICATE_REF = COMPONENTS + PREDICATE;

    @Override
    public void customise(OpenAPI api) {
        var components = api.getComponents();
        if (components == null || components.getSchemas() == null
                || !components.getSchemas().containsKey("QuizScenarioScoreCondition")) return;
        String selection = "QuizScenarioSelectionPredicate";
        String points = "QuizScenarioPointsPredicate";
        String group = "QuizScenarioGroupPredicate";
        components.addSchemas(PREDICATE, new ComposedSchema()
                .addOneOfItem(reference(selection)).addOneOfItem(reference(points)).addOneOfItem(reference(group))
                .discriminator(new Discriminator().propertyName("type").mapping("SELECTION", COMPONENTS + selection)
                        .mapping("POINTS", COMPONENTS + points).mapping("GROUP", COMPONENTS + group)));
        components.addSchemas(selection, predicate("SELECTION")
                .addProperty("nodeId", new UUIDSchema()).addRequiredItem("nodeId")
                .addProperty("operator", enumeration(ScenarioPredicate.SelectionOperator.values())).addRequiredItem("operator")
                .addProperty("optionIds", new ArraySchema().items(new UUIDSchema()).maxItems(100)).addRequiredItem("optionIds"));
        components.addSchemas(points, predicate("POINTS")
                .addProperty("operator", enumeration(ScenarioPredicate.Comparison.values())).addRequiredItem("operator")
                .addProperty("points", new NumberSchema().minimum(BigDecimal.ZERO)
                        .description("Exact earned points. Up to 18 digits and 12 fractional digits.")).addRequiredItem("points"));
        components.addSchemas(group, predicate("GROUP")
                .addProperty("operator", enumeration(ScenarioPredicate.Junction.values())).addRequiredItem("operator")
                .addProperty("predicates", new ArraySchema().items(reference(PREDICATE)).minItems(2).maxItems(64))
                .addRequiredItem("predicates"));
    }

    private static Schema<?> predicate(String type) {
        return new ObjectSchema().additionalProperties(false)
                .addProperty("type", new StringSchema()._enum(List.of(type))).addRequiredItem("type");
    }

    private static StringSchema enumeration(Enum<?>[] values) {
        return new StringSchema()._enum(Arrays.stream(values).map(Enum::name).toList());
    }

    private static Schema<?> reference(String component) {
        return new Schema<>().$ref(COMPONENTS + component);
    }
}
