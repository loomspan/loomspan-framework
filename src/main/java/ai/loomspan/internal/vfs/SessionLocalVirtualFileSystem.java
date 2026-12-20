package ai.loomspan.internal.vfs;
import ai.loomspan.api.ResourceWriter;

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
import java.util.function.Consumer;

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
        final Object initialization = new Object();
        final Map<Path, Object> directories = new HashMap<>();
        int pending;
        boolean terminal, cleanupScheduled;
        Runnable completion;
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
        return resolve(session, ref, ai.loomspan.internal.vfs.ResourceOwner.current(session));
    }
    StoredResource resolve(LoomspanSession session, VfsRef ref, ResourceOwner invocation) {
        Objects.requireNonNull(session); Objects.requireNonNull(ref);
        try { invocation.requireActive(); } catch (IOException ex) { throw new UncheckedIOException(ex); }
        VfsRef.validate(ref.relativePath());
        Store store = stores.get(session);
        if (store != null)
        {
            StoredResource resource;
            synchronized (store) { resource = store.published.get(ref.relativePath()); }
            if (resource != null)
            {
                boolean admitted = false;
                try {
                    session.withResources(() -> { synchronized (store) { store.pending++; } return null; });
                    admitted = true;
                    if (!resource.host()) verify(store, store.directory.resolve(ref.relativePath()));
                    invocation.requireActive();
                }
                catch (IOException ex) { throw new UncheckedIOException("Unavailable ref '" + ref.raw() + "'", ex); }
                finally { if (admitted) settled(session, store); }
                return resource.view(invocation);
            }
        }
        throw new IllegalArgumentException("Unknown ref '" + ref.raw() + "' for session '" + session.getSessionId() + "'");
    }

    public ai.loomspan.api.SkillResources resources(LoomspanSession session, ResourceOwner invocation) {
        return new InvocationSkillResources(this, session, invocation);
    }
    StoredResource resolveHandle(LoomspanSession session, StoredResource handle, ResourceOwner invocation) {
        String reference = handle.reference();
        Store store = stores.get(session);
        StoredResource registered = null;
        if (store != null) synchronized (store) { registered = store.published.get(VfsRef.parse(reference).relativePath()); }
        if (registered == null || !registered.sameContent(handle)) throw new IllegalArgumentException("Foreign framework resource " + reference);
        try { return session.withResources(() -> invocation.commit(() -> { handle.reference(); return handle.view(invocation); })); }
        catch (IOException ex) { throw new UncheckedIOException(ex); }
    }
    UUID nextIdentity() { return UUID.randomUUID(); }
    @Override public StoredResource register(LoomspanSession session, Resource source, String fieldPath) throws IOException {
        Objects.requireNonNull(session); Objects.requireNonNull(source);
        ResourceOwner invocation = ai.loomspan.internal.vfs.ResourceOwner.current(session);
        invocation.requireActive(); session.requireResourcesActive();
        if (source instanceof StoredResource framework) {
            String reference = framework.reference();
            Store store = stores.get(session);
            StoredResource registered;
            if (store != null) {
                synchronized (store) { registered = store.published.get(VfsRef.parse(reference).relativePath()); }
                if (registered != null && registered.sameContent(framework))
                    return session.withResources(() -> invocation.commit(() -> registered.view(invocation)));
            }
            throw new IOException("Foreign framework resource " + reference);
        }
        VirtualFileSystem.validateWrapping(source, fieldPath);
        String filename = source.getFilename(), type = mime(null, filename);
        return session.withResources(() -> invocation.commit(() -> {
            Store store = stores.computeIfAbsent(session, ignored -> new Store());
            synchronized (store) {
                invocation.requireActive();
                String identity;
                do { identity = nextIdentity().toString(); } while (!store.claimed.add(identity));
                StoredResource registered = new StoredResource("ref://" + identity, filename, type, -1, null, source::getInputStream);
                store.published.put(identity, registered);
                observeCompletion(session, store);
                return registered.view(invocation);
            }
        }));
    }

    @Override public StoredResource create(LoomspanSession session, String path, String contentType, ResourceWriter writer) throws IOException
    {
        return create(session, path, contentType, writer, ai.loomspan.internal.vfs.ResourceOwner.current(session));
    }
    StoredResource create(LoomspanSession session, String path, String contentType, ResourceWriter writer, ResourceOwner invocation) throws IOException {
        Objects.requireNonNull(session); Objects.requireNonNull(writer);
        invocation.requireActive();
        session.requireResourcesActive();
        boolean unnamed = path == null;
        VfsRef ref = VfsRef.named(unnamed ? nextIdentity().toString() : path);
        String filename = unnamed ? null : path.substring(path.lastIndexOf('/') + 1);
        String mime = mime(contentType, filename);
        Store store = session.withResources(() -> {
            Store value = stores.computeIfAbsent(session, ignored -> new Store());
            synchronized (value) {
                session.requireResourcesActive();
                value.pending++;
                observeCompletion(session, value);
            }
            return value;
        });
        boolean transferred = false;
        try {
        synchronized (store.initialization) { initialize(store, session); }
        synchronized (store)
        {
            while (!store.claimed.add(ref.relativePath()))
            {
                if (!unnamed) throw new IOException("Resource path already claimed: " + path);
                ref = VfsRef.named(nextIdentity().toString());
            }
        }
        final VfsRef identity = ref;
        final CapacityLedger.Receipt receipt;
        try { receipt = ledger.claim(store.balance); }
        catch (IOException ex) { synchronized (store) { store.claimed.remove(identity.relativePath()); } throw ex; }
        Path destination = store.directory.resolve(ref.relativePath());
        boolean created = false;
        Object createdKey = null;
        CountingDestination output = null;
        OutputStream opened = null;
        try
        {
            synchronized (store.initialization) { parents(store, destination.getParent()); }
            verify(store, destination.getParent());
            invocation.requireActive();
            session.requireResourcesActive();
            OutputStream raw = openDestination(destination);
            opened = raw;
            created = true;
            createdKey = ownershipKey(attributes(destination));
            final Object destinationKey = createdKey;
            output = new CountingDestination(raw, receipt, invocation,
                    failure -> { try { discardIncomplete(store, identity, destination, destinationKey, receipt, failure); }
                            finally { settled(session, store); discardCompleted(destination); } });
            transferred = true;
            final CountingDestination destinationOutput = output;
            try (destinationOutput) { invocation.requireActive(); writer.write(destinationOutput); }
            if (output.failure != null) throw output.failure;
            destinationOutput.beginFinalization();
            try {
            beforePublication(destination);
            verify(store, destination);
            Object fileKey = publishedKey(attributes(destination));
            if (!Objects.equals(createdKey, ownershipKey(attributes(destination)))) throw new IOException("Destination was replaced during writing");
            StoredResource resource = new StoredResource(identity.raw(), filename, mime, output.count,
                    HexFormat.of().formatHex(output.digest.digest()), () -> openTrackedReader(session, store, destination, fileKey));
            final Object ownership = createdKey;
            session.withResources(() -> invocation.commit(() -> {
                synchronized (store) {
                    invocation.requireActive();
                    destinationOutput.published();
                    store.published.put(identity.relativePath(), resource);
                    store.owned.put(identity.relativePath(), new Owned(destination, ownership, receipt));
                }
                return null;
            }));
            settled(session, store);
            return resource.view(invocation);
            } finally { destinationOutput.endFinalization(); }
        }
        catch (IOException | RuntimeException | Error ex)
        {
            if (output != null) { output.abandon(ex); throw ex; }
            if (created) {
                OutputStream raw = opened;
                Object key = createdKey;
                transferred = true;
                Thread.startVirtualThread(() -> {
                    try {
                        try { raw.close(); } catch (IOException | RuntimeException close) { ex.addSuppressed(close); }
                        discardIncomplete(store, identity, destination, key, receipt, ex);
                    } finally { settled(session, store); discardCompleted(destination); }
                });
            } else {
                ledger.release(receipt);
                synchronized (store) { store.claimed.remove(identity.relativePath()); }
            }
            if (unnamed && !created && ex instanceof FileAlreadyExistsException && ex.getSuppressed().length == 0)
                return create(session, null, contentType, writer, invocation);
            throw ex;
        }
        } finally { if (!transferred) settled(session, store); }
    }

    private void terminate(LoomspanSession session, Store store)
    {
        synchronized (store) { store.terminal = true; }
        scheduleCleanup(session, store);
    }

    /** Register terminal cleanup only after the first operation joins pending accounting. */
    private void observeCompletion(LoomspanSession session, Store store)
    {
        if (store.completion != null) return;
        store.completion = () -> terminate(session, store);
        session.onResourcesCompleted(store.completion);
    }

    private void settled(LoomspanSession session, Store store)
    {
        synchronized (store) { store.pending--; }
        scheduleCleanup(session, store);
    }

    private void scheduleCleanup(LoomspanSession session, Store store)
    {
        synchronized (store) {
            if (!store.terminal || store.pending != 0 || store.cleanupScheduled) return;
            store.cleanupScheduled = true;
        }
        Thread.startVirtualThread(() -> cleanup(session, store));
    }

    private void cleanup(LoomspanSession session, Store store)
    {
        List<Owned> entries;
        synchronized (store) { entries = List.copyOf(store.owned.values()); }
        for (Owned owned : entries) {
            try {
                synchronized (owned) {
                synchronized (store) { if (!store.owned.values().remove(owned)) continue; }
                reclaim(store, owned.path(), owned.key(), owned.receipt());
                }
            } catch (IOException | RuntimeException failure) { warn(owned.path(), failure); }
        }
        var directories = new ArrayList<>(store.directories.keySet());
        directories.sort(Comparator.comparingInt(Path::getNameCount).reversed());
        for (Path directory : directories) {
            try {
                verify(store, directory);
                if (!Objects.equals(store.directories.get(directory), ownershipKey(attributes(directory))))
                    throw new IOException("Owned directory was replaced; cleanup refused");
                Files.delete(directory);
            } catch (IOException | RuntimeException failure) { warn(directory, failure); }
        }
        synchronized (store) {
            store.owned.clear(); store.published.clear(); store.claimed.clear(); store.directories.clear();
        }
        stores.remove(session, store);
        session.removeResourceCleanup(store.completion);
        cleanupCompleted();
    }

    private static void warn(Path path, Throwable failure)
    {
        System.getLogger(SessionLocalVirtualFileSystem.class.getName()).log(
                System.Logger.Level.WARNING, "Resource cleanup failed: " + path, failure);
    }

    private void reclaim(Store store, Path path, Object key, CapacityLedger.Receipt receipt) throws IOException
    {
        verify(store, path.getParent());
        try {
            verify(store, path);
            if (!Objects.equals(key, ownershipKey(attributes(path))))
                throw new IOException("Owned file was replaced; discard refused");
            deleteDestination(path);
        } catch (NoSuchFileException absent) {
            // Verify the containing directory again before accepting absence as reclamation.
            verify(store, path.getParent());
            if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) throw absent;
        }
        ledger.release(receipt);
    }

    private void discardIncomplete(Store store, VfsRef ref, Path destination, Object key, CapacityLedger.Receipt receipt, Throwable primary)
    {
        try
        {
            reclaim(store, destination, key, receipt);
            synchronized (store) { store.claimed.remove(ref.relativePath()); }
        }
        catch (IOException | RuntimeException failure)
        {
            if (primary != null && primary != failure) primary.addSuppressed(failure);
            try {
                verify(store, destination);
                var attrs = attributes(destination);
                if (Objects.equals(key, ownershipKey(attrs))) ledger.reconcile(receipt, attrs.size());
            } catch (IOException | RuntimeException measurement) { if (primary != null) primary.addSuppressed(measurement); }
            System.getLogger(SessionLocalVirtualFileSystem.class.getName()).log(
                    System.Logger.Level.WARNING, "Resource discard failed: " + destination, failure);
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
            reclaim(store, owned.path(), owned.key(), owned.receipt());
            synchronized (store) {
                store.owned.remove(ref.relativePath()); store.published.remove(ref.relativePath()); store.claimed.remove(ref.relativePath());
            }
        }
    }

    // Package-local I/O seams permit deterministic failure-transition verification.
    void cleanupCompleted() { }
    void discardCompleted(Path destination) { }
    void beforePublication(Path destination) throws IOException { }
    OutputStream openDestination(Path destination) throws IOException
    { return Channels.newOutputStream(Files.newByteChannel(destination, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS))); }
    void deleteDestination(Path destination) throws IOException { Files.delete(destination); }

    public static String mime(String explicit, String filename)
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
        store.directories.put(owned, store.directoryKey);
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
            try {
                Files.createDirectory(current);
                store.directories.put(current, ownershipKey(attributes(current)));
            } catch (FileAlreadyExistsException ignored) { }
            verify(store, current);
            if (!attributes(current).isDirectory()) throw new IOException("Not a directory: " + current);
        }
    }

    private InputStream openTrackedReader(LoomspanSession session, Store store, Path path, Object fileKey) throws IOException
    {
        session.withResources(() -> { synchronized (store) { store.pending++; } return null; });
        try {
            InputStream raw = openReader(store, path, fileKey);
            return new FilterInputStream(raw) {
                private boolean closed;
                @Override public synchronized void close() throws IOException {
                    if (closed) return;
                    closed = true;
                    try { super.close(); } finally { settled(session, store); }
                }
            };
        } catch (IOException | RuntimeException | Error failure) { settled(session, store); throw failure; }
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
        final ResourceOwner invocation;
        final ResourceOwner.Access access;
        final CapacityLedger.Receipt receipt;
        final MessageDigest digest;
        long count;
        IOException failure;
        boolean closed;
        private boolean physicallyClosed, abandoned, published, discardScheduled;
        private int finalizing;
        private Consumer<Throwable> discard;
        private Throwable primary;
        private final Runnable revoke = this::abandon;
        CountingDestination(OutputStream delegate, CapacityLedger.Receipt receipt, ResourceOwner invocation, Consumer<Throwable> discard)
        {
            this.delegate = delegate;
            this.invocation = invocation;
            this.discard = discard;
            this.access = invocation.new Access(delegate, this::closedPhysically, this::closeFailed);
            invocation.register(revoke);
            this.receipt = receipt;
            try { digest = MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
        }
        private void closeFailed(IOException cause)
        {
            synchronized (this) {
            if (failure == null) failure = cause;
            else if (failure != cause) failure.addSuppressed(cause);
            }
            System.getLogger(SessionLocalVirtualFileSystem.class.getName()).log(
                    System.Logger.Level.WARNING, "Resource destination close failed", cause);
        }
        void beginFinalization() throws IOException
        {
            invocation.commit(() -> {
                synchronized (this) {
                    if (abandoned) throw new IOException("Destination is unavailable for publication");
                    finalizing++;
                }
                return null;
            });
        }
        void endFinalization()
        {
            synchronized (this) { finalizing--; }
            scheduleDiscard();
        }
        synchronized void published() throws IOException
        {
            if (!physicallyClosed || abandoned) throw new IOException("Destination is unavailable for publication");
            published = true;
            discard = null;
            invocation.remove(revoke);
        }
        void abandon()
        { abandon(failure); }
        void abandon(Throwable cause)
        {
            synchronized (this) { if (published) return; abandoned = true; if (primary == null) primary = cause; }
            access.requestClose();
            scheduleDiscard();
        }
        private void closedPhysically()
        {
            synchronized (this) { physicallyClosed = true; }
            scheduleDiscard();
        }
        private void scheduleDiscard()
        {
            Consumer<Throwable> action;
            synchronized (this)
            {
                if (!physicallyClosed || finalizing != 0 || !abandoned || published || discardScheduled) return;
                discardScheduled = true;
                action = discard;
                discard = null;
            }
            invocation.remove(revoke);
            Thread.startVirtualThread(() -> action.accept(primary));
        }
        private void available() throws IOException
        {
            invocation.requireActive();
            if (failure != null) throw failure;
            if (closed) { failure = new IOException("Destination is closed"); throw failure; }
        }
        @Override public void write(int value) throws IOException { write(new byte[]{(byte) value}, 0, 1); }
        @Override public void write(byte[] bytes, int offset, int length) throws IOException
        {
            Objects.checkFromIndexSize(offset, length, bytes.length);
            available();
            access.enter();
            try { ledger.reserve(receipt, length); delegate.write(bytes, offset, length); invocation.requireActive(); digest.update(bytes, offset, length); count += length; }
            catch (IOException ex) { failure = ex; throw ex; }
            finally { access.leave(); if (failure != null) abandon(); }
        }
        @Override public void flush() throws IOException
        { available(); access.enter(); try { delegate.flush(); invocation.requireActive(); } catch (IOException ex) { failure = ex; throw ex; } finally { access.leave(); if (failure != null) abandon(); } }
        @Override public void close() throws IOException
        {
            if (closed) return;
            closed = true;
            try { access.closeNormally(); }
            catch (IOException ex)
            {
                if (failure == null) { failure = ex; throw ex; }
                if (failure != ex) failure.addSuppressed(ex);
            }
        }
    }
}
