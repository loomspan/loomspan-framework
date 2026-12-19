package ai.loomspan.internal.vfs;

import org.springframework.core.io.AbstractResource;
import java.io.IOException;
import java.io.InputStream;

/** Immutable metadata and repeatable read-only access to a published resource. */
public final class StoredResource extends AbstractResource
{
    @FunctionalInterface
    interface Opener { InputStream open() throws IOException; }
    private final String reference, filename, contentType, sha256;
    private final long length;
    private final Opener opener;
    private ResourceInvocation invocation;
    StoredResource view(ResourceInvocation owner)
    {
        StoredResource view = new StoredResource(reference, filename, contentType, length, sha256, opener);
        view.invocation = owner;
        return view;
    }
    private void requireActive()
    {
        if (invocation != null) try { invocation.requireActive(); }
        catch (IOException failure) { throw new IllegalStateException(failure.getMessage(), failure); }
    }
    StoredResource(String reference, String filename, String contentType, long length, String sha256, Opener opener)
    {
        this.reference = reference; this.filename = filename; this.contentType = contentType;
        this.length = length; this.sha256 = sha256; this.opener = opener;
    }
    public String reference() { requireActive(); return reference; }
    public String contentType() { requireActive(); return contentType; }
    public String sha256() { requireActive(); return sha256; }
    @Override public String getFilename() { requireActive(); return filename; }
    @Override public long contentLength() { requireActive(); return length; }
    @Override public boolean exists() { requireActive(); return true; }
    @Override public boolean isReadable() { requireActive(); return true; }
    @Override public String getDescription() { return reference; }
    @Override public InputStream getInputStream() throws IOException
    {
        if (invocation == null) throw new IOException("Unbound resource descriptor");
        invocation.requireActive();
        return invocation.track(opener.open());
    }
}
