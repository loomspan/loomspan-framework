package ai.loomspan.internal.vfs;

import ai.loomspan.internal.core.LoomspanSession;
import org.springframework.core.io.Resource;
import org.springframework.util.MimeTypeUtils;
import java.io.*;
import java.net.URLConnection;
import java.nio.channels.Channels;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.*;
import java.util.*;

/** Session registry over a host-controlled local root. Disk existence grants no authority. */
public class SessionLocalVirtualFileSystem implements VirtualFileSystem
{
    private final Path rootDirectory;
    private final CapacityLedger ledger;
    private final Map<LoomspanSession, Store> stores = Collections.synchronizedMap(new IdentityHashMap<>());
    private static final class Store
    {
        Path directory;
        Object directoryKey;
        final Map<String, StoredResource> published = new HashMap<>();
        final Set<String> claimed = new HashSet<>();
        final Map<String, Owned> owned = new HashMap<>();
        final CapacityLedger.Balance balance = new CapacityLedger.Balance();
    }

    public SessionLocalVirtualFileSystem(Path rootDirectory) { this(rootDirectory, 0, 0, 0, 0); }
    public SessionLocalVirtualFileSystem(Path rootDirectory, long resource, long session, long engine, long slots) {
        this.rootDirectory = Objects.requireNonNull(rootDirectory).toAbsolutePath().normalize();
        this.ledger = new CapacityLedger(resource, session, engine, slots);
    }
    private record Owned(Path path, Object key, CapacityLedger.Receipt receipt) {}

    @Override public Resource resolve(LoomspanSession session, VfsRef ref)
    {
        Objects.requireNonNull(session); Objects.requireNonNull(ref);
        VfsRef.validate(ref.relativePath());
        Store store = stores.get(session);
        if (store != null) synchronized (store)
        {
            StoredResource resource = store.published.get(ref.relativePath());
            if (resource != null)
            {
                try { verify(store, store.directory.resolve(ref.relativePath())); }
                catch (IOException ex) { throw new UncheckedIOException("Unavailable ref '" + ref.raw() + "'", ex); }
                return resource;
            }
        }
        throw new IllegalArgumentException("Unknown ref '" + ref.raw() + "' for session '" + session.getSessionId() + "'");
    }

    @Override public StoredResource create(LoomspanSession session, String path, String contentType, ResourceWriter writer) throws IOException
    {
        Objects.requireNonNull(session); Objects.requireNonNull(writer);
        boolean unnamed = path == null;
        VfsRef ref = VfsRef.named(unnamed ? UUID.randomUUID().toString() : path);
        String filename = unnamed ? null : path.substring(path.lastIndexOf('/') + 1);
        String mime = mime(contentType, filename);
        Store store = stores.computeIfAbsent(session, ignored -> new Store());
        synchronized (store)
        {
            initialize(store, session);
            while (!store.claimed.add(ref.relativePath()))
            {
                if (!unnamed) throw new IOException("Resource path already claimed: " + path);
                ref = VfsRef.named(UUID.randomUUID().toString());
            }
        }
        final VfsRef identity = ref;
        final CapacityLedger.Receipt receipt;
        try { receipt = ledger.claim(store.balance); }
        catch (IOException ex) { synchronized (store) { store.claimed.remove(identity.relativePath()); } throw ex; }
        Path destination = store.directory.resolve(ref.relativePath());
        boolean created = false;
        Object createdKey = null;
        try
        {
            parents(store, destination.getParent());
            verify(store, destination.getParent());
            OutputStream raw = openDestination(destination);
            created = true;
            createdKey = ownershipKey(attributes(destination));
            CountingDestination output = new CountingDestination(raw, receipt);
            try (output) { writer.write(output); }
            if (output.failure != null) throw output.failure;
            verify(store, destination);
            Object fileKey = publishedKey(attributes(destination));
            if (!Objects.equals(createdKey, ownershipKey(attributes(destination)))) throw new IOException("Destination was replaced during writing");
            StoredResource resource = new StoredResource(identity.raw(), filename, mime, output.count,
                    HexFormat.of().formatHex(output.digest.digest()), () -> openReader(store, destination, fileKey));
            synchronized (store) {
                store.published.put(identity.relativePath(), resource);
                store.owned.put(identity.relativePath(), new Owned(destination, createdKey, receipt));
            }
            return resource;
        }
        catch (IOException | RuntimeException | Error ex)
        {
            try
            {
                if (created) {
                    verify(store, destination);
                    if (!Objects.equals(createdKey, ownershipKey(attributes(destination)))) throw new IOException("Failed destination was replaced; discard refused");
                    deleteDestination(destination);
                }
                ledger.release(receipt);
                synchronized (store) { store.claimed.remove(identity.relativePath()); }
            }
            catch (IOException cleanup) {
                ex.addSuppressed(cleanup);
                synchronized (store) { store.owned.put(identity.relativePath(), new Owned(destination, createdKey, receipt)); }
                try {
                    verify(store, destination);
                    var attrs = attributes(destination);
                    if (!Objects.equals(createdKey, ownershipKey(attrs))) throw new IOException("Failed destination was replaced; reconciliation refused");
                    ledger.reconcile(receipt, attrs.size());
                } catch (IOException measurement) { ex.addSuppressed(measurement); }
            }
            if (unnamed && !created && ex instanceof FileAlreadyExistsException && ex.getSuppressed().length == 0)
                return create(session, null, contentType, writer);
            throw ex;
        }
    }

    /** Discard one owned entry. Lifecycle callers must prevent concurrent publication separately. */
    public void discard(LoomspanSession session, String path) throws IOException
    {
        VfsRef ref = VfsRef.named(path);
        Store store = stores.get(session);
        if (store == null) return;
        // Serialize discard attempts, without holding the engine accounting lock across I/O.
        Owned owned;
        synchronized (store) { owned = store.owned.get(ref.relativePath()); }
        if (owned == null) return;
        synchronized (owned) {
            synchronized (store) { if (store.owned.get(ref.relativePath()) != owned) return; }
            verify(store, owned.path());
            if (!Objects.equals(owned.key(), ownershipKey(attributes(owned.path())))) throw new IOException("Owned file was replaced; discard refused");
            deleteDestination(owned.path());
            ledger.release(owned.receipt());
            synchronized (store) {
                store.owned.remove(ref.relativePath()); store.published.remove(ref.relativePath()); store.claimed.remove(ref.relativePath());
            }
        }
    }

    // Package-local I/O seams permit deterministic failure-transition verification.
    OutputStream openDestination(Path destination) throws IOException
    { return Channels.newOutputStream(Files.newByteChannel(destination, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS))); }
    void deleteDestination(Path destination) throws IOException { Files.delete(destination); }

    private static String mime(String explicit, String filename)
    {
        if (explicit != null)
        {
            var parsed = MimeTypeUtils.parseMimeType(explicit);
            if (parsed.isWildcardType() || parsed.isWildcardSubtype()) throw new IllegalArgumentException("Concrete MIME type required: " + explicit);
            return parsed.toString();
        }
        String guessed = filename == null ? null : URLConnection.guessContentTypeFromName(filename);
        return guessed == null ? "application/octet-stream" : guessed;
    }

    private void initialize(Store store, LoomspanSession session) throws IOException
    {
        if (store.directory != null) { verify(store, store.directory); return; }
        String namespace = session.entryNamespace(), id = session.getSessionId();
        component(namespace); component(id);
        ensureDirectory(rootDirectory);
        Path namespaceDirectory = rootDirectory.resolve(namespace);
        ensureDirectory(namespaceDirectory);
        Path owned = namespaceDirectory.resolve(id);
        checkChain(namespaceDirectory);
        Files.createDirectory(owned); // Never adopt an existing directory.
        checkChain(owned);
        store.directoryKey = ownershipKey(attributes(owned));
        store.directory = owned;
    }

    private static void component(String name)
    { VfsRef.validate(name); if (name.indexOf('/') >= 0) throw new IllegalArgumentException("Invalid storage component: " + name); }

    private static void ensureDirectory(Path directory) throws IOException
    {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS))
        {
            Path parent = directory.getParent();
            if (parent != null) ensureDirectory(parent);
            try { Files.createDirectory(directory); } catch (FileAlreadyExistsException ignored) { }
        }
        checkChain(directory);
        if (!attributes(directory).isDirectory()) throw new IOException("Not a directory: " + directory);
    }

    private static Object ownershipKey(BasicFileAttributes attrs)
    { return attrs.fileKey() == null ? attrs.creationTime() : attrs.fileKey(); }

    private static Object publishedKey(BasicFileAttributes attrs)
    { return attrs.fileKey() == null ? List.of(attrs.creationTime(), attrs.lastModifiedTime(), attrs.size()) : attrs.fileKey(); }

    private static BasicFileAttributes attributes(Path path) throws IOException
    { return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); }

    private static void checkChain(Path path) throws IOException
    {
        Path cursor = path.getRoot();
        for (Path part : path)
        {
            cursor = cursor.resolve(part);
            BasicFileAttributes attrs = attributes(cursor);
            if (attrs.isSymbolicLink() || attrs.isOther() || !cursor.toRealPath().equals(cursor.toAbsolutePath().normalize()))
                throw new IOException("Filesystem redirection is forbidden: " + cursor);
        }
    }

    private static void verify(Store store, Path path) throws IOException
    {
        if (!path.normalize().startsWith(store.directory)) throw new IOException("Path escapes owned directory");
        checkChain(path);
        if (!Objects.equals(store.directoryKey, ownershipKey(attributes(store.directory)))) throw new IOException("Owned directory was replaced");
        if (!path.toRealPath().startsWith(store.directory.toRealPath())) throw new IOException("Path escapes real directory");
    }

    private static void parents(Store store, Path parent) throws IOException
    {
        Path current = store.directory;
        verify(store, current);
        for (Path part : store.directory.relativize(parent))
        {
            current = current.resolve(part);
            try { Files.createDirectory(current); } catch (FileAlreadyExistsException ignored) { }
            verify(store, current);
            if (!attributes(current).isDirectory()) throw new IOException("Not a directory: " + current);
        }
    }

    private static InputStream openReader(Store store, Path path, Object fileKey) throws IOException
    {
        verify(store, path);
        if (!Objects.equals(fileKey, publishedKey(attributes(path)))) throw new IOException("Published file was replaced");
        InputStream input = Channels.newInputStream(Files.newByteChannel(path, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)));
        try
        {
            verify(store, path);
            if (!Objects.equals(fileKey, publishedKey(attributes(path)))) throw new IOException("Published file was replaced");
            return input;
        }
        catch (IOException | RuntimeException ex) { try { input.close(); } catch (IOException close) { ex.addSuppressed(close); } throw ex; }
    }

    private final class CountingDestination extends OutputStream
    {
        final OutputStream delegate;
        final CapacityLedger.Receipt receipt;
        final MessageDigest digest;
        long count;
        IOException failure;
        boolean closed;
        CountingDestination(OutputStream delegate, CapacityLedger.Receipt receipt)
        {
            this.delegate = delegate;
            this.receipt = receipt;
            try { digest = MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
        }
        private void available() throws IOException
        {
            if (failure != null) throw failure;
            if (closed) { failure = new IOException("Destination is closed"); throw failure; }
        }
        @Override public void write(int value) throws IOException { write(new byte[]{(byte) value}, 0, 1); }
        @Override public void write(byte[] bytes, int offset, int length) throws IOException
        {
            Objects.checkFromIndexSize(offset, length, bytes.length);
            available();
            try { ledger.reserve(receipt, length); delegate.write(bytes, offset, length); digest.update(bytes, offset, length); count += length; }
            catch (IOException ex) { failure = ex; throw ex; }
        }
        @Override public void flush() throws IOException
        { available(); try { delegate.flush(); } catch (IOException ex) { failure = ex; throw ex; } }
        @Override public void close() throws IOException
        {
            if (closed) return;
            closed = true;
            try { delegate.close(); }
            catch (IOException ex)
            {
                if (failure == null) { failure = ex; throw ex; }
                if (failure != ex) failure.addSuppressed(ex);
            }
        }
    }
}
