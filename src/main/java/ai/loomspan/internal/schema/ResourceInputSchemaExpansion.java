package ai.loomspan.internal.schema;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import java.util.List;

/** Effective input representation; canonical declarations remain marked strings. */
final class ResourceInputSchemaExpansion {
    private ResourceInputSchemaExpansion() {}
    static JsonNode expand(JsonNode schema) {
        JsonNode copy = schema.deepCopy();
        visit(copy);
        return copy;
    }
    private static void visit(JsonNode node) {
        if (!(node instanceof ObjectNode object)) return;
        if (node.path("x-loomspan-resource").asBoolean(false) || node.path("x-loomspan-attachment").asBoolean(false)) {
            ObjectNode reference = object.objectNode().put("type", "string");
            for (String key : List.of("minLength", "maxLength", "format"))
                if (node.has(key)) reference.set(key, node.get(key).deepCopy());
            boolean nullable = false;
            if (node.path("type").isArray()) for (var type : node.get("type")) nullable |= "null".equals(type.asText());
            if (node.has("enum")) {
                var values = reference.putArray("enum");
                boolean nullEnum = false;
                for (var value : node.get("enum")) { if (value.isNull()) nullEnum = true; else values.add(value.deepCopy()); }
                nullable &= nullEnum;
            }
            object.remove("type");
            for (String key : List.of("enum", "minLength", "maxLength", "format")) object.remove(key);
            var branches = object.putArray("anyOf");
            branches.add(reference);
            var descriptor = branches.addObject().put("type", "object").put("additionalProperties", false);
            descriptor.putArray("required").add("$resource");
            var properties = descriptor.putObject("properties");
            properties.set("$resource", reference.deepCopy());
            for (String key : List.of("filename", "contentType")) properties.putObject(key).putArray("type").add("string").add("null");
            if (nullable) branches.addObject().put("type", "null");
        }
        node.path("properties").forEach(ResourceInputSchemaExpansion::visit);
        if (node.has("items")) visit(node.get("items"));
        if (node.has("additionalProperties")) visit(node.get("additionalProperties"));
    }
}
