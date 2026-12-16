package uk.gegc.quizmaker.features.ai.infra.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;

/** Split the exact server-generated schema so an invalid sibling cannot discard valid questions. */
public final class GeneratedResponseSchema {
    private static final SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7);
    private final Schema envelope;
    private final Schema item;

    public GeneratedResponseSchema(JsonNode schema) {
        ObjectNode outer = schema.deepCopy();
        ObjectNode array = (ObjectNode) outer.at("/properties/questions");
        item = REGISTRY.getSchema(array.remove("items"));
        envelope = REGISTRY.getSchema(outer);
    }

    // Validator errors can contain private instance values. Expose only the decision.
    public boolean acceptsEnvelope(JsonNode response) {
        return envelope.validate(response).isEmpty();
    }

    public boolean acceptsItem(JsonNode question) {
        return item.validate(question).isEmpty();
    }
}
