package ai.loomspan.internal.vfs;

import ai.loomspan.internal.core.LoomspanSession;
import java.util.Objects;
import java.util.regex.Pattern;

public class DefaultRefResolver implements RefResolver
{
    public static void validateDescriptor(java.util.Map<?, ?> descriptor) { InvocationSkillResources.validateDescriptor(descriptor); }
    private static final Pattern STRICT_REF_PATTERN = Pattern.compile("^ref://\\S+$");

    private final VirtualFileSystem virtualFileSystem;

    public DefaultRefResolver(VirtualFileSystem virtualFileSystem)
    {
        this.virtualFileSystem = Objects.requireNonNull(virtualFileSystem, "virtualFileSystem must not be null");
    }

    @Override public ai.loomspan.api.SkillResources resources(LoomspanSession session) {
        return ((SessionLocalVirtualFileSystem) virtualFileSystem).resources(session, ai.loomspan.internal.vfs.ResourceOwner.current(session));
    }
    @Override
    public Object resolveArgument(Object value, LoomspanSession session)
    {
        Objects.requireNonNull(session, "session must not be null");
        if (value instanceof ai.loomspan.api.SkillResource) return resources(session).resolve(value);
        if (!(value instanceof String text) || !STRICT_REF_PATTERN.matcher(text).matches()
                || text.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c)))
        {
            return value;
        }
        return virtualFileSystem.resolve(session, text);
    }
    @Override public Object prepareExecutorValue(Object value, LoomspanSession session, String path, boolean transformed) {
        try {
            Object prepared;
            if (value instanceof java.util.Map<?, ?>) prepared = resources(session).resolve(value);
            else if (value instanceof ai.loomspan.api.SkillResource) prepared = resources(session).resolve(value);
            else if (value instanceof org.springframework.core.io.Resource source) prepared = virtualFileSystem.register(session, source, path);
            else prepared = resolveArgument(value, session);
            if (transformed && (value instanceof String || value instanceof java.util.Map<?, ?>)) return value;
            return transformed && prepared instanceof ai.loomspan.api.SkillResource resource ? resource.reference() : prepared;
        } catch (java.io.IOException | RuntimeException ex) {
            throw new IllegalArgumentException("Resource input at " + path + ": " + ex.getMessage(), ex);
        }
    }
}
