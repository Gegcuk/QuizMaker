package uk.gegc.quizmaker.features.attempt.api;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;

/** Checks the schema keywords used by attempt examples, with a guard against recursive references. */
final class AttemptOpenApiSchema {
    private AttemptOpenApiSchema() { }

    static boolean matches(JsonNode spec, JsonNode schema, JsonNode value) {
        return matches(spec, schema, value, 0);
    }

    private static boolean matches(JsonNode spec, JsonNode schema, JsonNode value, int depth) {
        if (depth > 20 || schema.isMissingNode() || value.isNull()) return false;
        if (schema.has("$ref")) return matches(spec, spec.at(schema.path("$ref").asText().substring(1)), value, depth + 1);
        for (var part : schema.path("allOf")) if (!matches(spec, part, value, depth + 1)) return false;
        if (schema.has("oneOf")) {
            int matches = 0;
            for (var part : schema.path("oneOf")) if (matches(spec, part, value, depth + 1)) matches++;
            if (matches != 1) return false;
        }
        if (schema.has("type") && !switch (schema.path("type").asText()) {
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            case "string" -> value.isTextual();
            case "integer" -> value.isIntegralNumber();
            case "boolean" -> value.isBoolean();
            default -> throw new AssertionError("Add validation for the new response schema type");
        }) return false;
        if (schema.has("enum")) {
            boolean found = false;
            for (var allowed : schema.path("enum")) if (allowed.equals(value)) found = true;
            if (!found) return false;
        }
        if (schema.has("maxLength") && value.textValue().codePointCount(0, value.textValue().length()) > schema.path("maxLength").intValue()) return false;
        if (schema.has("minItems") && value.size() < schema.path("minItems").intValue()) return false;
        if (schema.has("maxItems") && value.size() > schema.path("maxItems").intValue()) return false;
        if (schema.has("minimum") && value.decimalValue().compareTo(schema.path("minimum").decimalValue()) < 0) return false;
        if (schema.has("maximum") && value.decimalValue().compareTo(schema.path("maximum").decimalValue()) > 0) return false;
        if ("uuid".equals(schema.path("format").asText())) {
            try { if (!UUID.fromString(value.asText()).toString().equals(value.asText())) return false; }
            catch (IllegalArgumentException invalid) { return false; }
        }
        for (var required : schema.path("required")) if (!value.has(required.asText())) return false;
        var properties = schema.path("properties");
        if (schema.path("additionalProperties").isBoolean() && !schema.path("additionalProperties").booleanValue()) {
            var names = value.fieldNames();
            while (names.hasNext()) if (!properties.has(names.next())) return false;
        }
        if (schema.path("unevaluatedProperties").isBoolean() && !schema.path("unevaluatedProperties").booleanValue()) {
            var names = value.fieldNames();
            while (names.hasNext()) if (!declaresProperty(spec, schema, names.next(), depth)) return false;
        }
        var fields = properties.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            if (value.has(field.getKey()) && !matches(spec, field.getValue(), value.path(field.getKey()), depth + 1)) return false;
        }
        if (schema.has("items")) for (var item : value)
            if (!matches(spec, schema.path("items"), item, depth + 1)) return false;
        return true;
    }

    /** Follows the conjunctive schemas used to close a response or array entry around a shared model. */
    private static boolean declaresProperty(JsonNode spec, JsonNode schema, String name, int depth) {
        if (depth > 20 || schema.isMissingNode()) return false;
        if (schema.path("properties").has(name)) return true;
        if (schema.has("$ref") && declaresProperty(spec, spec.at(schema.path("$ref").asText().substring(1)), name, depth + 1))
            return true;
        for (var part : schema.path("allOf")) if (declaresProperty(spec, part, name, depth + 1)) return true;
        return false;
    }
}
