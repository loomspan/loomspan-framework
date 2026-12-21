package ai.loomspan.internal.vfs;

import org.springframework.core.io.AbstractResource;
import java.io.IOException;
import java.io.InputStream;

/** Shared metadata and repeatable read-only access to a published resource. */
public final class StoredResource extends AbstractResource implements ai.loomspan.api.SkillResource
{
    @FunctionalInterface
    interface Opener { InputStream open() throws IOException; }
    private final String reference, filename, contentType;
    private volatile String sha256;
    private StoredResource shared = this;
    private final long length;
    private final Opener opener;
    private ResourceOwner invocation;
    StoredResource view(ResourceOwner owner)
    {
        return view(owner, filename, contentType);
    }
    StoredResource view(ResourceOwner owner, String effectiveFilename, String effectiveContentType)
    {
        StoredResource view = new StoredResource(reference, effectiveFilename, effectiveContentType, length, sha256, opener);
        view.invocation = owner;
        view.shared = shared;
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
    public String sha256() throws IOException {
        try {
            invocation.requireActive();
            String cached = shared.sha256;
            if (cached != null) return cached;
            java.security.MessageDigest digest;
            try { digest = java.security.MessageDigest.getInstance("SHA-256"); }
            catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
            try (InputStream input = getInputStream()) {
                byte[] buffer = new byte[8192]; int count;
                while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
            }
            String result = java.util.HexFormat.of().formatHex(digest.digest());
            shared.sha256 = result; return result;
        } catch (IOException ex) { throw failure(ex); }
    }
    boolean host() { return length < 0; }
    boolean sameContent(StoredResource other) { return shared == other.shared; }
    private IOException failure(IOException cause) { return new IOException("Unavailable resource " + reference, cause); }
    @Override public String getFilename() { requireActive(); return filename; }
    @Override public long contentLength() throws IOException {
        try {
            invocation.requireActive();
            if (!host()) return length;
            long size = 0;
            try (InputStream input = getInputStream()) {
                byte[] buffer = new byte[8192]; int count;
                while ((count = input.read(buffer)) != -1) size = Math.addExact(size, count);
            }
            long result = size;
            return result;
        } catch (IOException ex) { throw failure(ex); }
    }
    @Override public boolean exists() { requireActive(); return true; }
    @Override public boolean isReadable() { requireActive(); return true; }
    @Override public boolean isFile() { return false; }
    @Override public java.io.File getFile() throws IOException { throw new java.io.FileNotFoundException(reference); }
    @Override public java.nio.file.Path getFilePath() throws IOException { throw new java.io.FileNotFoundException(reference); }
    @Override public java.net.URI getURI() throws IOException { throw new java.io.FileNotFoundException(reference); }
    @Override public java.net.URL getURL() throws IOException { throw new java.io.FileNotFoundException(reference); }
    @Override public org.springframework.core.io.Resource createRelative(String path) throws IOException { throw new java.io.FileNotFoundException(reference); }
    @Override public String getDescription() { return reference; }
    @Override public InputStream getInputStream() throws IOException
    {
        if (invocation == null) throw new IOException("Unbound resource descriptor");
        invocation.requireActive();
        try {
            InputStream tracked = invocation.track(opener.open());
            return new java.io.FilterInputStream(tracked) {
                @Override public int read() throws IOException { try { return in.read(); } catch (IOException ex) { throw failure(ex); } }
                @Override public int read(byte[] bytes, int offset, int length) throws IOException { try { return in.read(bytes, offset, length); } catch (IOException ex) { throw failure(ex); } }
                @Override public long skip(long count) throws IOException { try { return in.skip(count); } catch (IOException ex) { throw failure(ex); } }
                @Override public int available() throws IOException { try { return in.available(); } catch (IOException ex) { throw failure(ex); } }
                @Override public void reset() throws IOException { try { in.reset(); } catch (IOException ex) { throw failure(ex); } }
                @Override public void close() throws IOException { try { super.close(); } catch (IOException ex) { throw failure(ex); } }
            };
        } catch (IOException ex) { throw failure(ex); }
    }
}
