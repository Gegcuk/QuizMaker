package uk.gegc.quizmaker.features.live.api;

import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.Discriminator;
import java.util.List;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import uk.gegc.quizmaker.features.attempt.api.dto.AcceptResponseRequest;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

/** Supplies the stable response union and its referenced models in both Live and full discovery. */
public final class LiveResponseOpenApi implements GlobalOpenApiCustomizer {
    private static final List<Variant> VARIANTS = List.of(
            new Variant(QuestionType.MCQ_SINGLE, AcceptResponseRequest.Single.class),
            new Variant(QuestionType.MCQ_MULTI, AcceptResponseRequest.Multiple.class),
            new Variant(QuestionType.TRUE_FALSE, AcceptResponseRequest.Truth.class),
            new Variant(QuestionType.ORDERING, AcceptResponseRequest.Ordering.class),
            new Variant(QuestionType.FILL_GAP, AcceptResponseRequest.Gaps.class),
            new Variant(QuestionType.OPEN, AcceptResponseRequest.Open.class),
            new Variant(QuestionType.MATCHING, AcceptResponseRequest.Matching.class),
            new Variant(QuestionType.COMPLIANCE, AcceptResponseRequest.Compliance.class),
            new Variant(QuestionType.HOTSPOT, LiveResponseController.LiveHotspotResponse.class));

    @Override
    public void customise(OpenAPI api) {
        if (api.getComponents() == null || api.getComponents().getSchemas() == null) return;
        var schemas = api.getComponents().getSchemas();
        var request = schemas.get("LiveResponseRequest");
        if (request == null) return;
        var models = ModelConverters.getInstance(api.getOpenapi().startsWith("3.1"));
        var union = new ComposedSchema();
        var discriminator = new Discriminator().propertyName("type");
        for (var variant : VARIANTS) {
            var resolved = models.resolveAsResolvedSchema(new AnnotatedType(variant.model()).resolveAsRef(true));
            resolved.referencedSchemas.forEach(schemas::putIfAbsent);
            union.addOneOfItem(resolved.schema);
            discriminator.mapping(variant.type().name(), resolved.schema.get$ref());
        }
        request.addProperty("response", union.discriminator(discriminator));
    }

    private record Variant(QuestionType type, Class<?> model) { }
}
