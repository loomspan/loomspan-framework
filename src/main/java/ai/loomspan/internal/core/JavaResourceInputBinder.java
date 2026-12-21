package ai.loomspan.internal.core;

import ai.loomspan.api.SkillResource;
import ai.loomspan.internal.vfs.*;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.core.io.Resource;
import tools.jackson.databind.*;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.util.TokenBuffer;
import tools.jackson.core.JsonParser;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Binding-only token conversion; live authority is never passed to a serializer. */
final class JavaResourceInputBinder {
    private final ObjectMapper mapper;
    private final BeanFactory beans;
    private final List<InputStream> streams;
    JavaResourceInputBinder(ObjectMapper mapper, BeanFactory beans, List<InputStream> streams) {
        this.mapper = mapper; this.beans = beans; this.streams = streams;
    }
    Object bind(Object value, JavaType type, String path) {
        if (value == null) return null;
        if (leaf(type)) return bindLeaf(value, type.getRawClass(), path);
        if (type.getRawClass() == String.class && value instanceof Resource resource)
            try (var stream = open(resource)) { return new String(stream.readAllBytes(), StandardCharsets.UTF_8); }
            catch (IOException ex) { throw new IllegalStateException(path + ": cannot read resource", ex); }
        Set<Class<?>> leaves = new HashSet<>();
        findLeaves(type, leaves, new HashSet<>());
        if (leaves.isEmpty() && !needsTextMaterialization(value, type)) return mapper.convertValue(value, type);
        SimpleModule module = new SimpleModule();
        for (Class<?> raw : leaves) addLeaf(module, raw);
        ObjectMapper bindingMapper = mapper.rebuild().addModule(module).build();
        try (TokenBuffer buffer = new TokenBuffer(false)) {
            emit(buffer, value, type, path);
            try (var parser = buffer.asParser()) { return bindingMapper.readerFor(type).readValue(parser); }
        }
    }
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void addLeaf(SimpleModule module, Class<?> raw) {
        module.addDeserializer((Class) raw, new ValueDeserializer<Object>() {
            @Override public Object deserialize(JsonParser parser, DeserializationContext context) {
                Object embedded = parser.getEmbeddedObject();
                if (embedded == null || !raw.isInstance(embedded))
                    throw new IllegalArgumentException("Incompatible embedded resource for " + raw.getName());
                return embedded;
            }
        });
    }
    private boolean leaf(JavaType type) {
        return ai.loomspan.internal.serialization.LoomspanMethodInputSchemaGenerator.isRuntimeLeaf(type.getRawClass());
    }
    private Map<String, JavaType> properties(JavaType type) {
        Map<String, JavaType> result = new LinkedHashMap<>();
        for (var property : mapper._deserializationContext().introspectBeanDescriptionForCreation(type).findProperties())
            if (property.getPrimaryMember() != null) result.put(property.getName(), property.getPrimaryMember().getType());
        return result;
    }
    private void findLeaves(JavaType type, Set<Class<?>> leaves, Set<JavaType> seen) {
        if (type == null || !seen.add(type)) return;
        if (leaf(type)) { leaves.add(type.getRawClass()); return; }
        if (type.isContainerType()) { findLeaves(type.getContentType(), leaves, seen); return; }
        Class<?> raw = type.getRawClass();
        if (raw.getName().startsWith("java.") || raw.isPrimitive() || raw.isEnum()) return;
        properties(type).values().forEach(child -> findLeaves(child, leaves, seen));
    }
    private boolean needsTextMaterialization(Object value, JavaType type) {
        if (value == null || type == null) return false;
        if (type.getRawClass() == String.class && value instanceof Resource) return true;
        if (value instanceof Map<?, ?> values) {
            var fields = type.isMapLikeType() ? Map.<String, JavaType>of() : properties(type);
            for (var entry : values.entrySet()) {
                JavaType child = type.isMapLikeType() ? type.getContentType() : fields.get(String.valueOf(entry.getKey()));
                if (needsTextMaterialization(entry.getValue(), child)) return true;
            }
        } else if (value instanceof Iterable<?> values && type.isContainerType()) {
            for (Object item : values) if (needsTextMaterialization(item,type.getContentType())) return true;
        }
        return false;
    }
    private void emit(TokenBuffer buffer, Object value, JavaType type, String path) {
        if (value == null) { buffer.writeNull(); return; }
        if (type.getRawClass() == String.class && value instanceof Resource) {
            buffer.writeString((String)bind(value,type,path)); return;
        }
        if (leaf(type)) { buffer.writeEmbeddedObject(bindLeaf(value, type.getRawClass(), path)); return; }
        if (type.isContainerType() && !type.isMapLikeType()) {
            buffer.writeStartArray();
            int index = 0;
            if (value instanceof Iterable<?> items) {
                for (Object item : items) emit(buffer, item, type.getContentType(), path + "[" + index++ + "]");
            } else if (value.getClass().isArray()) {
                for (; index < java.lang.reflect.Array.getLength(value); index++)
                    emit(buffer, java.lang.reflect.Array.get(value,index), type.getContentType(), path + "[" + index + "]");
            } else throw new IllegalArgumentException(path + ": expected collection or array");
            buffer.writeEndArray(); return;
        }
        if (value instanceof Map<?, ?> values) {
            Map<String, JavaType> properties = type.isMapLikeType() ? Map.of() : properties(type);
            buffer.writeStartObject();
            for (var entry : values.entrySet()) {
                String key = String.valueOf(entry.getKey());
                buffer.writeName(key);
                JavaType child = type.isMapLikeType() ? type.getContentType() : properties.get(key);
                if (child == null) child = mapper.constructType(Object.class);
                emit(buffer, entry.getValue(), child, path + "." + key);
            }
            buffer.writeEndObject(); return;
        }
        mapper.writeValue(buffer, value);
    }
    private Object bindLeaf(Object value, Class<?> target, String path) {
        try {
            if (value instanceof java.util.Map<?, ?> || value instanceof SkillResource || value instanceof String text && text.startsWith("ref://")) {
                var session = ExecutionBindingScope.requireCurrent().session();
                value = beans.getBean(RefResolver.class).resources(session).resolve(value);
            }
            if (target == SkillResource.class && value instanceof Resource resource && !(value instanceof SkillResource)) {
                VirtualFileSystem.validateWrapping(resource, path);
                var session = ExecutionBindingScope.requireCurrent().session();
                value = beans.getBean(VirtualFileSystem.class).register(session, resource, path);
            }
            if (Resource.class.isAssignableFrom(target)) {
                if (!target.isInstance(value)) throw new IllegalArgumentException(path + ": requires a Resource-backed ref payload");
                return value;
            }
            if (InputStream.class.isAssignableFrom(target)) {
                InputStream stream = value instanceof InputStream supplied ? supplied : value instanceof Resource resource ? open(resource) : null;
                if (stream != null) streams.add(stream);
                if (stream == null || !target.isInstance(stream)) throw new IllegalArgumentException(path + ": requires a Resource-backed ref payload");
                return stream;
            }
            if (value instanceof Resource resource) try (var stream = open(resource)) { return stream.readAllBytes(); }
            return target.isInstance(value) ? value : mapper.convertValue(value, target);
        } catch (IOException ex) { throw new IllegalStateException(path + ": cannot bind resource", ex); }
        catch (ai.loomspan.api.SkillInputValidationException ex) { throw ex; }
        catch (RuntimeException ex) { throw new IllegalArgumentException(path + ": " + ex.getMessage(), ex); }
    }
    private InputStream open(Resource resource) throws IOException {
        InputStream stream = resource.getInputStream();
        if (!(resource instanceof SkillResource) && ExecutionBindingScope.current().isPresent()) {
            var session = ExecutionBindingScope.requireCurrent().session();
            stream = ai.loomspan.internal.vfs.ResourceOwner.current(session).track(stream);
        }
        return stream;
    }
}