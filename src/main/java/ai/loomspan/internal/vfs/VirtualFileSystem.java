package ai.loomspan.internal.vfs;
import ai.loomspan.api.ResourceWriter;

import ai.loomspan.internal.core.LoomspanSession;
import org.springframework.core.io.Resource;

public interface VirtualFileSystem
{
    default Resource resolve(LoomspanSession session, String ref)
    {
        return resolve(session, VfsRef.parse(ref));
    }

    Resource resolve(LoomspanSession session, VfsRef ref);
    StoredResource register(LoomspanSession session, Resource source, String fieldPath) throws java.io.IOException;
    static void validateWrapping(Resource source, String fieldPath) {
        java.util.Objects.requireNonNull(source, "source");
        if (source instanceof org.springframework.core.io.InputStreamResource || source.isOpen()) {
            String reason = "Single-use or open Resource cannot be wrapped; use FileSystemResource or ByteArrayResource with independent streams";
            throw new ai.loomspan.api.SkillInputValidationException(fieldPath + ": " + reason,
                java.util.List.of(new ai.loomspan.api.SkillInputValidationIssue(fieldPath, "resource.repeatability", reason)));
        }
    }

    default StoredResource create(LoomspanSession session, String path, String contentType, java.io.InputStream source) throws java.io.IOException
    {
        java.util.Objects.requireNonNull(source, "source");
        return create(session, path, contentType, destination -> source.transferTo(destination));
    }

    StoredResource create(LoomspanSession session, String path, String contentType, ResourceWriter writer) throws java.io.IOException;
}
