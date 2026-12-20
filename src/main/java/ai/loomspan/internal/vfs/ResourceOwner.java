package ai.loomspan.internal.vfs;
import ai.loomspan.internal.core.*;
import java.io.*;
import java.util.*;
import java.util.function.Consumer;
/** Immutable captured mission identity with local managed I/O bookkeeping. */
public final class ResourceOwner {
    private final MissionContext mission;
    public ResourceOwner(MissionContext mission) { this.mission = Objects.requireNonNull(mission); }
    public static ResourceOwner current(LoomspanSession session) {
        var binding = ExecutionBindingScope.requireCurrent();
        if (binding.session() != session) throw new IllegalArgumentException("Resource session does not match execution");
        return new ResourceOwner(binding.requireMission());
    }
    public void requireActive() throws IOException {
        if (!mission.lifecycle().resourcesEligible()) throw new IOException("Resource owner has expired");
    }
    @FunctionalInterface public interface Commit<T> { T run() throws IOException; }
    public <T> T commit(Commit<T> action) throws IOException { requireActive(); return action.run(); }
    void register(Runnable action) { mission.session().registerResourceCleanup(mission, action); }
    void remove(Runnable action) { mission.session().removeResourceCleanup(action); }
    /** Tracks actual delegate operations, rather than application callback lifetime. */
    final class Access
    {
        private final Closeable delegate;
        private final Runnable afterClose;
        private final Consumer<IOException> closeFailure;
        private final Runnable revoke = this::requestClose;
        private int operations;
        private boolean closing, scheduled;
        Access(Closeable delegate, Runnable afterClose)
        { this(delegate, afterClose, failure -> System.getLogger(ResourceOwner.class.getName()).log(System.Logger.Level.WARNING, "Resource close failed", failure)); }
        Access(Closeable delegate, Runnable afterClose, Consumer<IOException> closeFailure)
        {
            this.delegate = delegate;
            this.afterClose = afterClose;
            this.closeFailure = closeFailure;
            register(revoke);
        }
        synchronized void enter() throws IOException
        {
            requireActive();
            if (closing) throw new IOException("Resource stream is closed");
            operations++;
        }
        synchronized void leave()
        {
            operations--;
            scheduleIfReady();
        }
        synchronized void requestClose()
        {
            closing = true;
            scheduleIfReady();
        }
        void closeNormally() throws IOException
        {
            synchronized (this)
            {
                if (scheduled) return;
                closing = true;
                if (operations != 0) { scheduleIfReady(); return; }
                scheduled = true;
            }
            try { delegate.close(); }
            finally { remove(revoke); afterClose.run(); }
        }
        private void scheduleIfReady()
        {
            if (!closing || operations != 0 || scheduled) return;
            scheduled = true;
            Thread.startVirtualThread(() -> {
                try { delegate.close(); }
                catch (IOException failure) { closeFailure.accept(failure); }
                finally { remove(revoke); afterClose.run(); }
            });
        }
    }

    public InputStream track(InputStream delegate) throws IOException
    {
        Access access = new Access(delegate, () -> {});
        try { requireActive(); }
        catch (IOException expired) { access.requestClose(); throw expired; }
        return new InputStream()
        {
            @Override public int read() throws IOException
            {
                byte[] value = new byte[1];
                return read(value, 0, 1) == -1 ? -1 : value[0] & 255;
            }
            @Override public int read(byte[] bytes, int offset, int length) throws IOException
            {
                Objects.checkFromIndexSize(offset, length, bytes.length);
                access.enter();
                try
                {
                    byte[] scratch = new byte[length];
                    int count = delegate.read(scratch, 0, length);
                    return commit(() -> {
                        if (count > 0) System.arraycopy(scratch, 0, bytes, offset, count);
                        return count;
                    });
                }
                finally { access.leave(); }
            }
            @Override public long skip(long count) throws IOException
            {
                access.enter();
                try { long skipped = delegate.skip(count); requireActive(); return skipped; }
                finally { access.leave(); }
            }
            @Override public int available() throws IOException
            {
                access.enter();
                try { int available = delegate.available(); requireActive(); return available; }
                finally { access.leave(); }
            }
            @Override public synchronized void reset() throws IOException
            {
                access.enter();
                try { delegate.reset(); requireActive(); }
                finally { access.leave(); }
            }
            @Override public void close() throws IOException { access.closeNormally(); }
        };
    }
}
