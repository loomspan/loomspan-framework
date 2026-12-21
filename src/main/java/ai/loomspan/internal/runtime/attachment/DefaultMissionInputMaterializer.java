package ai.loomspan.internal.runtime.attachment;

import ai.loomspan.internal.core.LoomspanSession;
import ai.loomspan.internal.core.MissionInputMessageFormatter;
import ai.loomspan.internal.runtime.input.SkillInputContractResolver;
import ai.loomspan.internal.runtime.input.SkillInputValidator;
import ai.loomspan.internal.schema.StandardSchemaCompiler;
import ai.loomspan.internal.serialization.LoomspanJacksonCodecs;
import tools.jackson.databind.JsonNode;
import ai.loomspan.internal.skill.YamlSkillDefinition;
import ai.loomspan.internal.vfs.RefResolver;
import org.springframework.core.io.Resource;
import org.springframework.lang.Nullable;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class DefaultMissionInputMaterializer implements MissionInputMaterializer
{
    public static final DataSize DEFAULT_MAX_SIZE = DataSize.ofMegabytes(20);

    private final RefResolver refResolver;
    private final SkillInputContractResolver inputContractResolver;
    private final long maxSizeBytes;

    private long maxSizeBytes()
    {
        return ai.loomspan.internal.core.ExecutionBindingScope.current()
                .map(binding -> binding.generation().runtime())
                .map(runtime -> runtime.properties().getSession().getAttachments().getMaxSize().toBytes())
                .orElse(maxSizeBytes);
    }

    public DefaultMissionInputMaterializer(RefResolver refResolver)
    {
        this(refResolver, new SkillInputContractResolver(), DEFAULT_MAX_SIZE);
    }

    public DefaultMissionInputMaterializer(RefResolver refResolver,
            SkillInputContractResolver inputContractResolver,
            DataSize maxSize)
    {
        this.refResolver = Objects.requireNonNull(refResolver, "refResolver must not be null");
        this.inputContractResolver = Objects.requireNonNull(inputContractResolver, "inputContractResolver must not be null");
        this.maxSizeBytes = Objects.requireNonNull(maxSize, "maxSize must not be null").toBytes();
    }

    @Override
    public RenderedMissionInput materialize(LoomspanSession session,
            YamlSkillDefinition definition,
            String objective,
            @Nullable Map<String, Object> missionInput)
    {
        Objects.requireNonNull(session, "session must not be null");
        Objects.requireNonNull(definition, "definition must not be null");
        Map<String, Object> safeInput = missionInput == null ? Map.of() : missionInput;
        if (!definition.hasDeclaredInputSchema())
        {
            String userText = MissionInputMessageFormatter.buildUserMessage(objective, safeInput);
            return new RenderedMissionInput(userText, List.of(), safeInput, safeInput);
        }

        var admission = new SkillInputValidator().validate(safeInput, inputContractResolver.resolveYamlCapability(definition));
        if (!admission.valid()) throw new IllegalArgumentException("Invalid attachment mission input: " + admission.issues());
        JsonNode schema = definition.inputSchema().tree();
        List<LoomspanAttachment> attachments = new ArrayList<>();
        Map<String, Object> prepared = castMap((Map<?, ?>) prepareNode(session, schema, safeInput, ""));
        Object traceSafe = materializeNode(session, schema, prepared, "", attachments);
        Map<String, Object> traceSafeInput = traceSafe instanceof Map<?, ?> map
                ? castMap(map)
                : Map.of();
        AttachmentSchemaNodes.replaceAttachmentLeaves(schema);
        var descriptorContract = new StandardSchemaCompiler().compile(schema,
                StandardSchemaCompiler.Role.INPUT, StandardSchemaCompiler.Origin.GENERATED);
        var issues = descriptorContract.validate(LoomspanJacksonCodecs.defaults().schemaTree().valueToTree(traceSafeInput));
        if (!issues.isEmpty()) throw new IllegalArgumentException("Invalid materialized attachment input: " + issues);
        return new RenderedMissionInput(
                MissionInputMessageFormatter.buildUserMessage(objective, traceSafeInput),
                attachments,
                traceSafeInput, prepared);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> castMap(Map<?, ?> map)
    {
        return (Map<String, Object>) map;
    }

    private Object materializeNode(LoomspanSession session,
            JsonNode schema,
            Object value,
            String path,
            List<LoomspanAttachment> attachments)
    {
        if (value == null || schema == null) return value;
        if (AttachmentSchemaNodes.isAttachment(schema))
        {
            LoomspanAttachment attachment = materializeAttachment(session, value, path);
            attachments.add(attachment);
            return attachment.descriptor();
        }
        if (value instanceof Map<?, ?> map)
        {
            LinkedHashMap<String, Object> traceSafe = new LinkedHashMap<>();
            map.forEach((key, childValue) ->
            {
                String childName = String.valueOf(key);
                JsonNode childSchema = AttachmentSchemaNodes.property(schema, childName);
                if (childSchema == null)
                {
                    traceSafe.put(childName, childValue);
                }
                else
                {
                    traceSafe.put(childName, materializeNode(session, childSchema, childValue, AttachmentSchemaNodes.child(path, childName), attachments));
                }
            });
            return java.util.Collections.unmodifiableMap(traceSafe);
        }
        if (value instanceof List<?> list && schema.has("items"))
        {
            List<Object> traceSafe = new ArrayList<>(list.size());
            for (int index = 0; index < list.size(); index++)
            {
                traceSafe.add(materializeNode(session, schema.get("items"), list.get(index), AttachmentSchemaNodes.child(path, Integer.toString(index)), attachments));
            }
            return java.util.Collections.unmodifiableList(traceSafe);
        }
        return value;
    }

    private LoomspanAttachment materializeAttachment(LoomspanSession session,
            Object value,
            String path)
    {
        String source;
        Resource resource;
        if (value instanceof Map<?, ?> || value instanceof String || value instanceof ai.loomspan.api.SkillResource)
        {
            source = value instanceof Map<?, ?> descriptor ? String.valueOf(descriptor.get("$resource")) : value instanceof String ref ? ref : ((ai.loomspan.api.SkillResource) value).reference();
            try
            {
                if (value instanceof String ref) ai.loomspan.internal.vfs.VfsRef.parse(ref);
                Object resolved = value instanceof Map<?, ?> ? refResolver.resources(session).resolve(value) : refResolver.resolveArgument(value, session);
                if (!(resolved instanceof Resource resolvedResource))
                    throw new IllegalArgumentException("resolved value was not a Resource");
                resource = resolvedResource;
            }
            catch (RuntimeException ex)
            {
                throw new IllegalArgumentException("Attachment field '" + path + "' could not resolve " + source + ": "
                        + ex.getMessage(), ex);
            }
        }
        else if (value instanceof Resource resourceValue)
        {
            source = "resource";
            resource = resourceValue;
        }
        else
        {
            throw new IllegalArgumentException("Attachment field '" + path
                    + "' must be a strict ref:// value or Spring Resource");
        }
        ai.loomspan.internal.vfs.VirtualFileSystem.validateWrapping(resource, path);
        String contentType = resource instanceof ai.loomspan.api.SkillResource managed
                ? managed.contentType() : ai.loomspan.internal.vfs.SessionLocalVirtualFileSystem.mime(null, resource.getFilename());
        ReadResult read = digest(resource, path, maxSizeBytes());
        return new LoomspanAttachment(
                path,
                resource.getFilename(),
                contentType,
                source,
                read.size(),
                read.sha256(),
                resource);
    }

    private Object prepareNode(LoomspanSession session, JsonNode schema, Object value, String path) {
        if (value == null || schema == null) return value;
        if (schema.path("x-loomspan-resource").asBoolean(false))
            return refResolver.prepareExecutorValue(value, session, path, true);
        if (value instanceof Map<?, ?> map) {
            var copy = new LinkedHashMap<String, Object>();
            map.forEach((key, child) -> { String name = (String) key;
                copy.put(name, prepareNode(session, AttachmentSchemaNodes.property(schema, name), child, AttachmentSchemaNodes.child(path, name))); });
            return java.util.Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list && schema.has("items")) {
            var copy = new ArrayList<Object>();
            for (int i=0; i<list.size(); i++) copy.add(prepareNode(session, schema.get("items"), list.get(i), AttachmentSchemaNodes.child(path, Integer.toString(i))));
            return java.util.Collections.unmodifiableList(copy);
        }
        return value;
    }

    private record ReadResult(long size, String sha256) {}

    private ReadResult digest(Resource resource, String path, long limit)
    {
        try (InputStream inputStream = resource.getInputStream())
        {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = inputStream.read(buffer, 0,
                    (int) (Math.min(buffer.length - 1L, Math.max(0, limit - total)) + 1))) != -1)
            {
                if (read > limit - total)
                {
                    throw new IllegalArgumentException("Attachment field '" + path
                            + "' is exceeding configured limit of " + limit + " bytes");
                }
                total += read;
                digest.update(buffer, 0, read);
            }
            return new ReadResult(total, HexFormat.of().formatHex(digest.digest()));
        }
        catch (NoSuchAlgorithmException ex)
        {
            throw new IllegalStateException("SHA-256 digest is unavailable", ex);
        }
        catch (IOException ex)
        {
            throw new IllegalArgumentException("Attachment field '" + path + "' could not be read: " + ex.getMessage(), ex);
        }
    }

}
