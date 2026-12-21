package ai.loomspan.internal.vfs;

import tools.jackson.databind.JsonNode;
import java.lang.reflect.Array;
import java.util.*;
import java.util.function.UnaryOperator;

/** Schema-guided reference selection; resource authorization remains in the supplied resolver. */
final class InputReferenceTraversal
{
    private InputReferenceTraversal() {}

    static Object resolve(Object value, JsonNode schema, boolean generic, UnaryOperator<Object> resolver)
    {
        return prepare(value, schema, generic, (leaf, path) -> resolver.apply(leaf), "");
    }

    static Object prepare(Object value, JsonNode schema, boolean generic,
            java.util.function.BiFunction<Object, String, Object> resolver, String path)
    {
        if (value != null && schema != null && (schema.path("x-loomspan-resource").asBoolean(false)
                || schema.path("x-loomspan-attachment").asBoolean(false))) return resolver.apply(value, path);
        if (value instanceof Map<?, ?> map)
        {
            if (generic && map.containsKey("$resource")) return map;
            var result = new LinkedHashMap<String, Object>();
            for (var entry : map.entrySet())
            {
                if (!(entry.getKey() instanceof String name)) throw new IllegalArgumentException("Expected string object keys");
                JsonNode child = null;
                if (schema != null)
                {
                    child = schema.path("properties").get(name);
                    if (child == null && schema.path("additionalProperties").isObject()) child = schema.get("additionalProperties");
                }
                result.put(name, prepare(entry.getValue(), child, generic, resolver, path + "/" + name.replace("~", "~0").replace("/", "~1")));
            }
            return Collections.unmodifiableMap(result);
        }
        if (value instanceof List<?> list)
        {
            var result = new ArrayList<Object>(list.size());
            JsonNode items = schema == null ? null : schema.get("items");
            for (int i = 0; i < list.size(); i++) result.add(prepare(list.get(i), items, generic, resolver, path + "/" + i));
            return Collections.unmodifiableList(result);
        }
        if (generic && value != null && value.getClass().isArray())
        {
            var result = new ArrayList<Object>(Array.getLength(value));
            for (int i = 0; i < Array.getLength(value); i++) result.add(prepare(Array.get(value, i), null, true, resolver, path + "/" + i));
            return Collections.unmodifiableList(result);
        }
        return generic || schema != null && (schema.path("x-loomspan-resource").asBoolean(false)
                || schema.path("x-loomspan-attachment").asBoolean(false)) ? resolver.apply(value, path) : value;
    }
}
