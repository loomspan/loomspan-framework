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
    StoredResource(String reference, String filename, String contentType, long length, String sha256, Opener opener)
    {
        this.reference = reference; this.filename = filename; this.contentType = contentType;
        this.length = length; this.sha256 = sha256; this.opener = opener;
    }
    public String reference() { return reference; }
    public String contentType() { return contentType; }
    public String sha256() { return sha256; }
    @Override public String getFilename() { return filename; }
    @Override public long contentLength() { return length; }
    @Override public boolean exists() { return true; }
    @Override public boolean isReadable() { return true; }
    @Override public String getDescription() { return reference; }
    @Override public InputStream getInputStream() throws IOException { return opener.open(); }
}
