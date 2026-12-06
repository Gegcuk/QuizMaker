package uk.gegc.quizmaker.features.attempt.api;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.Schema;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;

/** Mirrors the offline parser's unknown-property handling at the response use site. */
public final class OfflineFinalReplayOpenApi implements GlobalOpenApiCustomizer {
    private static final String REF_PREFIX = "#/components/schemas/";

    @Override public void customise(OpenAPI api) {
        var components = api.getComponents();
        if (components == null || components.getSchemas() == null) return;
        Schema<?> answer = components.getSchemas().get("OfflineAcceptResponse");
        if (answer == null || answer.getProperties() == null) return;
        Schema<?> response = answer.getProperties().get("response");
        if (response != null && response.getOneOf() != null) {
            response.setOneOf(response.getOneOf().stream().map(OfflineFinalReplayOpenApi::closeResponse).toList());
        }
    }

    private static Schema closeResponse(Schema response) {
        String reference = response.get$ref();
        if (reference == null) return response;
        var closed = closedObject(response);
        switch (reference) {
            case REF_PREFIX + "ConfirmedGapAnswers" -> closed.addProperty("answers", closedEntries("ConfirmedGapAnswer"));
            case REF_PREFIX + "ConfirmedMatching" -> closed.addProperty("matches", closedEntries("ConfirmedMatch"));
            default -> { }
        }
        return closed;
    }

    private static ArraySchema closedEntries(String entrySchema) {
        return new ArraySchema().items(closedObject(new Schema<>().$ref(REF_PREFIX + entrySchema)));
    }

    private static ComposedSchema closedObject(Schema<?> schema) {
        // OpenAPI 3.1 evaluates properties contributed by the referenced model before closing the object.
        var closed = new ComposedSchema();
        closed.addAllOfItem(schema);
        closed.setUnevaluatedProperties(new Schema<>().booleanSchemaValue(false));
        return closed;
    }
}
