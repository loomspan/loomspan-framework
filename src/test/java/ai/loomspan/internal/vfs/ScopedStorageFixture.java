package ai.loomspan.internal.vfs;
import static ai.loomspan.internal.vfs.TestResourceOwners.*;
import ai.loomspan.api.ResourceWriter;

import ai.loomspan.internal.core.LoomspanSession;
import ai.loomspan.internal.core.TestExecutionBindings;
import ai.loomspan.internal.core.ExecutionBindingScope;
import org.springframework.core.io.Resource;
import java.io.*;
import java.nio.file.Path;
import java.util.concurrent.*;

/** Storage-only fixture: explicit producer scopes and separate session-long consumer views.
 * Lifecycle tests use the production backend directly and never wait for reclamation. */
class ScopedStorageFixture extends SessionLocalVirtualFileSystem
{
    private final ConcurrentMap<Path, CountDownLatch> discards = new ConcurrentHashMap<>();
    private final BlockingQueue<Boolean> completions = new LinkedBlockingQueue<>();
    void awaitCompletion(LoomspanSession session) throws Exception {
        session.completeResources();
        if (completions.poll(10, TimeUnit.SECONDS) == null) throw new AssertionError("Terminal cleanup did not settle");
    }
    @Override void cleanupCompleted() { completions.add(true); }
    private final ThreadLocal<CountDownLatch> created = new ThreadLocal<>();
    ScopedStorageFixture(Path root) { super(root); }
    ScopedStorageFixture(Path root, long resource, long session, long engine, long slots)
    { super(root, resource, session, engine, slots); }

    private StoredResource consumer(LoomspanSession session, StoredResource resource)
    {
        var owner = owner(session);

        return resource.view(owner);
    }

    @Override public StoredResource create(LoomspanSession session, String path, String mime, ResourceWriter writer) throws IOException
    {
        CountDownLatch previous = created.get();
        created.remove();
        try {
            return consumer(session, ExecutionBindingScope.callWith(TestExecutionBindings.missionBinding(session),
                    () -> super.create(session, path, mime, writer)));
        } catch (IOException failure) {
            CountDownLatch cleanup = created.get();
            if (cleanup != null) try {
                if (!cleanup.await(10, TimeUnit.SECONDS)) throw new AssertionError("Discard did not settle", failure);
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new AssertionError(interrupted); }
            throw failure;
        } catch (RuntimeException | Error failure) { throw failure; }
        catch (Exception failure) { throw new IOException(failure); }
        finally { if (previous == null) created.remove(); else created.set(previous); }
    }

    @Override public Resource resolve(LoomspanSession session, VfsRef ref)
    {
        try {
            return consumer(session, (StoredResource) ExecutionBindingScope.callWith(TestExecutionBindings.missionBinding(session),
                    () -> super.resolve(session, ref)));
        } catch (RuntimeException | Error failure) { throw failure; }
        catch (Exception failure) { throw new IllegalStateException(failure); }
    }

    @Override OutputStream openDestination(Path destination) throws IOException
    {
        OutputStream raw = super.openDestination(destination);
        var done = new CountDownLatch(1);
        discards.put(destination, done); created.set(done);
        return raw;
    }
    @Override void discardCompleted(Path destination)
    {
        CountDownLatch done = discards.remove(destination);
        if (done != null) done.countDown();
    }
}
