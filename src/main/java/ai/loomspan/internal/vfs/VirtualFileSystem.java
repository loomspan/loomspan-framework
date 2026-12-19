package ai.loomspan.internal.vfs;

import ai.loomspan.internal.core.LoomspanSession;
import org.springframework.core.io.Resource;

public interface VirtualFileSystem
{
    default Resource resolve(LoomspanSession session, String ref)
    {
        return resolve(session, VfsRef.parse(ref));
    }

    Resource resolve(LoomspanSession session, VfsRef ref);

    default StoredResource create(LoomspanSession session, String path, String contentType, java.io.InputStream source) throws java.io.IOException
    {
        java.util.Objects.requireNonNull(source, "source");
        return create(session, path, contentType, destination -> source.transferTo(destination));
    }

    StoredResource create(LoomspanSession session, String path, String contentType, ResourceWriter writer) throws java.io.IOException;
}
