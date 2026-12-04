package ai.loomspan.internal.runtime.trace;

import ai.loomspan.internal.core.FinalizedTraceArtifact;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

public final class ScheduledCompletionGraceRetention implements CompletionGraceRetention
{
    private static final Logger LOGGER = LoggerFactory.getLogger(ScheduledCompletionGraceRetention.class);

    private final Duration grace;
    private final Clock clock;
    private final ScheduledExecutorService executor;
    private final Function<String, Runnable> retainMutation;
    private final Map<Path, RetentionState> states = new HashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean();

    public ScheduledCompletionGraceRetention(Duration grace, Function<String, Runnable> retainMutation)
    {
        this(
                grace,
                Clock.systemUTC(),
                Executors.newSingleThreadScheduledExecutor(runnable ->
                        Thread.ofPlatform().daemon().name("loomspan-trace-grace").unstarted(runnable)),
                retainMutation);
    }

    ScheduledCompletionGraceRetention(Duration grace, Clock clock, ScheduledExecutorService executor,
            Function<String, Runnable> retainMutation)
    {
        this.grace = Objects.requireNonNull(grace, "grace must not be null");
        if (grace.isNegative())
        {
            throw new IllegalArgumentException("grace must not be negative");
        }
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.executor = Objects.requireNonNull(executor, "executor must not be null");
        this.retainMutation = Objects.requireNonNull(retainMutation, "retainMutation must not be null");
    }

    @Override
    public Optional<RetainedArtifact> retainOrDelete(
            Path activePath,
            Path completedPath,
            Instant finalizedAt,
            String traceId,
            String sessionId,
            String generationId) throws IOException
    {
        Objects.requireNonNull(activePath, "activePath must not be null");
        Objects.requireNonNull(completedPath, "completedPath must not be null");
        Objects.requireNonNull(finalizedAt, "finalizedAt must not be null");
        Instant expiresAt;
        try
        {
            expiresAt = finalizedAt.plus(grace);
        }
        catch (RuntimeException ex)
        {
            throw new IllegalArgumentException("finalizedAt plus grace must be representable", ex);
        }
        Path active = activePath.toAbsolutePath().normalize();
        Path destination = completedPath.toAbsolutePath().normalize();
        RetentionState state;
        synchronized (this)
        {
            if (closed.get() || grace.isZero() || !expiresAt.isAfter(Instant.now(clock)))
            {
                Files.deleteIfExists(active);
                return Optional.empty();
            }
            if (states.containsKey(destination))
            {
                throw new IllegalStateException("Completion retention already owns the exact artifact path");
            }
            state = new RetentionState(active, destination, traceId, sessionId, expiresAt, Files.size(active),
                    retainMutation.apply(generationId));
            states.put(destination, state);
        }
        ScheduledFuture<?> future;
        try
        {
            future = executor.schedule(() -> expire(state), delayUntil(expiresAt), TimeUnit.NANOSECONDS);
        }
        catch (RejectedExecutionException ex)
        {
            synchronized (this)
            {
                // Only the still-live publisher can touch the active path after this.
                cancelUnpublished(state);
                Files.deleteIfExists(active);
            }
            return Optional.empty();
        }
        catch (RuntimeException | Error ex)
        {
            synchronized (this)
            {
                cancelUnpublished(state);
            }
            throw ex;
        }
        synchronized (this)
        {
            state.future = future;
            try
            {
                if (closed.get() || state.closed || !expiresAt.isAfter(Instant.now(clock)))
                {
                    Files.deleteIfExists(active);
                    return Optional.empty();
                }
                TraceFilePublication.publish(active, destination);
                state.path = destination;
                state.published = true;
                return Optional.of(new RetainedArtifact(expiresAt, state.sizeBytes));
            }
            finally
            {
                if (!state.published) cancelUnpublished(state);
            }
        }
    }

    private long delayUntil(Instant expiresAt)
    {
        try
        {
            return Math.max(0, Duration.between(Instant.now(clock), expiresAt).toNanos());
        }
        catch (ArithmeticException ex)
        {
            return Long.MAX_VALUE;
        }
    }

    // Called under the retention monitor, before an unpublished callback can claim IO.
    private void cancelUnpublished(RetentionState state)
    {
        if (state.future != null) state.future.cancel(false);
        if (states.remove(state.destination, state))
        {
            state.closed = true;
            state.releaseMutation.run();
        }
    }

    @Override
    public Optional<ArtifactLease> acquire(FinalizedTraceArtifact artifact) throws IOException
    {
        Objects.requireNonNull(artifact, "artifact must not be null");
        if (closed.get())
        {
            return Optional.empty();
        }
        Path exactPath = artifact.artifactPath().toAbsolutePath().normalize();
        RetentionState state = null;
        if (artifact.artifactExpiresAt() != null)
        {
            synchronized (this)
            {
                state = states.get(exactPath);
                if (closed.get() || state == null || !state.published || state.closed || state.expired
                        || !state.matches(artifact)
                        || !Instant.now(clock).isBefore(state.expiresAt))
                {
                    return Optional.empty();
                }
                state.readers++;
            }
        }

        InputStream input;
        try
        {
            input = Files.newInputStream(exactPath);
        }
        catch (NoSuchFileException ex)
        {
            if (state != null)
            {
                releaseReader(state);
            }
            return Optional.empty();
        }
        catch (IOException | RuntimeException ex)
        {
            if (state != null)
            {
                releaseReader(state);
            }
            throw ex;
        }
        return Optional.of(new Lease(input, artifact.sizeBytes(), state));
    }

    private void expire(RetentionState state)
    {
        synchronized (this)
        {
            if (state.closed || states.get(state.destination) != state)
            {
                return;
            }
            state.expired = true;
            if (state.readers != 0) return;
            state.closed = true;
            states.remove(state.destination, state);
            if (!state.published)
            {
                // The publisher can still touch the active path. Keep this unlink
                // serialized with its in-progress publication.
                delete(state);
                return;
            }
        }
        delete(state);
    }

    private void releaseReader(RetentionState state)
    {
        boolean delete = false;
        synchronized (this)
        {
            if (state.readers <= 0)
            {
                throw new IllegalStateException("artifact lease accounting underflow");
            }
            state.readers--;
            if (state.readers == 0
                    && (state.expired || !Instant.now(clock).isBefore(state.expiresAt))
                    && !state.closed)
            {
                state.expired = true;
                state.closed = true;
                states.remove(state.destination, state);
                delete = true;
            }
        }
        if (delete)
        {
            delete(state);
        }
    }

    private static void delete(RetentionState state)
    {
        try
        {
            Files.deleteIfExists(state.path);
        }
        catch (IOException ex)
        {
            LOGGER.warn(
                    "Delayed trace deletion failed traceId={} sessionId={} exceptionClass={}",
                    state.traceId, state.sessionId, ex.getClass().getName());
        }
        finally
        {
            state.releaseMutation.run();
        }
    }

    @Override
    public synchronized void close()
    {
        if (!closed.compareAndSet(false, true))
        {
            return;
        }
        states.values().forEach(state ->
        {
            state.closed = true;
            if (state.future != null)
            {
                state.future.cancel(false);
            }
            if (state.published) state.releaseMutation.run();
            else delete(state);
        });
        states.clear();
        executor.shutdownNow();
    }

    synchronized int retainedArtifactCount()
    {
        return states.size();
    }

    private final class Lease implements ArtifactLease
    {
        private final InputStream input;
        private final long sizeBytes;
        private final RetentionState state;
        private final AtomicBoolean released = new AtomicBoolean();

        private Lease(InputStream input, long sizeBytes, RetentionState state)
        {
            this.input = input;
            this.sizeBytes = sizeBytes;
            this.state = state;
        }

        @Override
        public InputStream input()
        {
            return input;
        }

        @Override
        public long sizeBytes()
        {
            return sizeBytes;
        }

        @Override
        public void close() throws IOException
        {
            if (!released.compareAndSet(false, true))
            {
                return;
            }
            try
            {
                input.close();
            }
            finally
            {
                if (state != null)
                {
                    releaseReader(state);
                }
            }
        }
    }

    private static final class RetentionState
    {
        private Path path;
        private final Path destination;
        private boolean published;
        private final String traceId;
        private final String sessionId;
        private final Instant expiresAt;
        private final long sizeBytes;
        private final Runnable releaseMutation;
        private ScheduledFuture<?> future;
        private int readers;
        private boolean expired;
        private boolean closed;

        private RetentionState(Path path, Path destination, String traceId, String sessionId, Instant expiresAt,
                long sizeBytes, Runnable releaseMutation)
        {
            this.path = path;
            this.destination = destination;
            this.traceId = traceId;
            this.sessionId = sessionId;
            this.expiresAt = expiresAt;
            this.sizeBytes = sizeBytes;
            this.releaseMutation = releaseMutation;
        }

        private boolean matches(FinalizedTraceArtifact artifact)
        {
            return traceId.equals(artifact.traceId())
                    && sessionId.equals(artifact.sessionId())
                    && expiresAt.equals(artifact.artifactExpiresAt())
                    && sizeBytes == artifact.sizeBytes();
        }
    }
}
