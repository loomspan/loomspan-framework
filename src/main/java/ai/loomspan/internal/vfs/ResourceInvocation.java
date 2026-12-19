package ai.loomspan.internal.vfs;

import java.io.*;
import java.util.*;
import java.util.function.Consumer;

/** Invocation authority. Only in-memory transitions run under this monitor. */
public final class ResourceInvocation implements AutoCloseable
{
    private volatile boolean revoked;
    private final List<ResourceInvocation> authorities;
    private final Set<Runnable> listeners = new HashSet<>();
    private final Runnable parentRevocation = this::close;

    public ResourceInvocation() { this(List.of()); }
    /** Authorities are ordered from the session through mission ancestors to the leaf. */
    public ResourceInvocation(List<ResourceInvocation> authorities) {
        this.authorities = List.copyOf(authorities);
        for (ResourceInvocation authority : this.authorities) {
            if (!revoked) authority.onRevocation(parentRevocation);
            if (revoked) authority.remove(parentRevocation);
        }
    }

    public void requireActive() throws IOException
    {
        if (revoked) throw new IOException("Resource invocation has expired");
        for (ResourceInvocation authority : authorities) authority.requireActive();
    }

    @FunctionalInterface
    public interface Commit<T> { T run() throws IOException; }

    public <T> T commit(Commit<T> action) throws IOException
    {
        return commitUnderAuthority(0, action);
    }

    private <T> T commitUnderAuthority(int index, Commit<T> action) throws IOException
    {
        if (index < authorities.size())
            return authorities.get(index).commit(() -> commitUnderAuthority(index + 1, action));
        synchronized (this) {
            requireActive();
            return action.run();
        }
    }

    public void onRevocation(Runnable listener)
    {
        synchronized (this) { if (!revoked) { listeners.add(listener); return; } }
        listener.run();
    }

    public synchronized void remove(Runnable listener) { listeners.remove(listener); }

    @Override public void close()
    {
        List<Runnable> actions;
        synchronized (this)
        {
            if (revoked) return;
            revoked = true;
            actions = List.copyOf(listeners);
            listeners.clear();
        }
        authorities.forEach(authority -> authority.remove(parentRevocation));
        actions.forEach(Runnable::run);
    }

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
        { this(delegate, afterClose, failure -> System.getLogger(ResourceInvocation.class.getName()).log(System.Logger.Level.WARNING, "Resource close failed", failure)); }
        Access(Closeable delegate, Runnable afterClose, Consumer<IOException> closeFailure)
        {
            this.delegate = delegate;
            this.afterClose = afterClose;
            this.closeFailure = closeFailure;
            onRevocation(revoke);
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
