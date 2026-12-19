package ai.loomspan.internal.core;

import ai.loomspan.internal.runtime.observation.ExecutionObservationHandleFactory;
import ai.loomspan.internal.runtime.observation.NoOpExecutionObservationHandleFactory;
import ai.loomspan.internal.runtime.trace.CompletionGraceRetention;
import ai.loomspan.internal.runtime.trace.DefaultExecutionTraceHandle;
import ai.loomspan.internal.runtime.trace.ConfiguredLimitsSnapshot;
import ai.loomspan.autoconfigure.LoomspanProperties;
import org.springframework.lang.Nullable;
import org.springframework.security.core.Authentication;

import java.nio.file.Path;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import tools.jackson.databind.ObjectMapper;
import ai.loomspan.internal.skill.SkillAdmissionSnapshot;

public class LoomspanSessionRunner
{
    private final int maxDepth;
    private final Path traceDirectory;
    private final TracePersistencePolicy tracePersistencePolicy;
    private final Clock clock;
    private final ExecutionObservationHandleFactory observationHandleFactory;
    private final InternalExecutionTraceHandleFactory traceHandleFactory;
    private @Nullable CompletionGraceRetention generationTraceRetention;
    private final ObjectMapper canonicalTraceMapper;
    private final @Nullable FrameworkExecutionLifecycle frameworkLifecycle;

    public LoomspanSessionRunner(int maxDepth)
    {
        this(maxDepth, TracePersistencePolicy.ONERROR, Clock.systemUTC());
    }

    public LoomspanSessionRunner(int maxDepth, TracePersistencePolicy tracePersistencePolicy)
    {
        this(maxDepth, tracePersistencePolicy, Clock.systemUTC());
    }

    public LoomspanSessionRunner(int maxDepth, TracePersistencePolicy tracePersistencePolicy, Clock clock)
    {
        this(maxDepth, tracePersistencePolicy, clock, NoOpExecutionObservationHandleFactory.INSTANCE);
    }

    public LoomspanSessionRunner(
            int maxDepth,
            TracePersistencePolicy tracePersistencePolicy,
            Clock clock,
            ExecutionObservationHandleFactory observationHandleFactory)
    {
        this(maxDepth, tracePersistencePolicy, clock, observationHandleFactory,
                (sessionId, entrySkill, generationId, policy, handleClock, observationHandle) ->
                        new DefaultExecutionTraceHandle(
                                sessionId, entrySkill, generationId, DefaultExecutionTraceHandle.defaultDirectory(),
                                policy, handleClock, observationHandle));
    }

    public LoomspanSessionRunner(
            int maxDepth,
            TracePersistencePolicy tracePersistencePolicy,
            Clock clock,
            ExecutionObservationHandleFactory observationHandleFactory,
            CompletionGraceRetention completionGraceRetention)
    {
        this(maxDepth, tracePersistencePolicy, clock, observationHandleFactory,
                (sessionId, entrySkill, generationId, policy, handleClock, observationHandle) ->
                        new DefaultExecutionTraceHandle(
                                sessionId,
                                entrySkill,
                                generationId,
                                DefaultExecutionTraceHandle.defaultDirectory(),
                                policy,
                                handleClock,
                                observationHandle,
                                Objects.requireNonNull(
                                        completionGraceRetention,
                                        "completionGraceRetention must not be null")));
    }

    public LoomspanSessionRunner(
            int maxDepth,
            TracePersistencePolicy tracePersistencePolicy,
            Clock clock,
            ExecutionObservationHandleFactory observationHandleFactory,
            CompletionGraceRetention completionGraceRetention,
            LoomspanProperties.Session.Quotas quotas)
    {
        this(maxDepth, tracePersistencePolicy, clock, observationHandleFactory,
                (sessionId, entrySkill, generationId, policy, handleClock, observationHandle) ->
                        new DefaultExecutionTraceHandle(
                                sessionId,
                                entrySkill,
                                generationId,
                                DefaultExecutionTraceHandle.defaultDirectory(),
                                policy,
                                handleClock,
                                observationHandle,
                                Objects.requireNonNull(
                                        completionGraceRetention,
                                        "completionGraceRetention must not be null"),
                                ConfiguredLimitsSnapshot.from(quotas)));
    }

    public LoomspanSessionRunner(
            int maxDepth,
            TracePersistencePolicy tracePersistencePolicy,
            Clock clock,
            ExecutionObservationHandleFactory observationHandleFactory,
            CompletionGraceRetention completionGraceRetention,
            LoomspanProperties.Session.Quotas quotas,
            ObjectMapper canonicalTraceMapper)
    {
        this(maxDepth, tracePersistencePolicy, clock, observationHandleFactory,
                (sessionId, entrySkill, generationId, policy, handleClock, observationHandle) ->
                        new DefaultExecutionTraceHandle(
                                sessionId, entrySkill, generationId, DefaultExecutionTraceHandle.defaultDirectory(),
                                policy, handleClock, observationHandle,
                                Objects.requireNonNull(completionGraceRetention,
                                        "completionGraceRetention must not be null"),
                                ConfiguredLimitsSnapshot.from(quotas),
                                Objects.requireNonNull(canonicalTraceMapper,
                                        "canonicalTraceMapper must not be null")), canonicalTraceMapper);
    }

    LoomspanSessionRunner(
            int maxDepth,
            TracePersistencePolicy tracePersistencePolicy,
            Clock clock,
            ExecutionObservationHandleFactory observationHandleFactory,
            InternalExecutionTraceHandleFactory traceHandleFactory)
    {
        this(maxDepth, tracePersistencePolicy, clock, observationHandleFactory, traceHandleFactory,
                ai.loomspan.internal.serialization.LoomspanJacksonCodecs.defaults().canonicalTrace(), null,
                DefaultExecutionTraceHandle.defaultDirectory());
    }

    LoomspanSessionRunner(
            int maxDepth,
            TracePersistencePolicy tracePersistencePolicy,
            Clock clock,
            ExecutionObservationHandleFactory observationHandleFactory,
            InternalExecutionTraceHandleFactory traceHandleFactory,
            FrameworkExecutionLifecycle frameworkLifecycle)
    {
        this(maxDepth, tracePersistencePolicy, clock, observationHandleFactory, traceHandleFactory,
                ai.loomspan.internal.serialization.LoomspanJacksonCodecs.defaults().canonicalTrace(),
                Objects.requireNonNull(frameworkLifecycle, "frameworkLifecycle must not be null"),
                DefaultExecutionTraceHandle.defaultDirectory());
    }

    private LoomspanSessionRunner(
            int maxDepth,
            TracePersistencePolicy tracePersistencePolicy,
            Clock clock,
            ExecutionObservationHandleFactory observationHandleFactory,
            InternalExecutionTraceHandleFactory traceHandleFactory,
            ObjectMapper canonicalTraceMapper)
    {
        this(maxDepth, tracePersistencePolicy, clock, observationHandleFactory, traceHandleFactory,
                canonicalTraceMapper, null, DefaultExecutionTraceHandle.defaultDirectory());
    }

    private LoomspanSessionRunner(
            int maxDepth,
            TracePersistencePolicy tracePersistencePolicy,
            Clock clock,
            ExecutionObservationHandleFactory observationHandleFactory,
            InternalExecutionTraceHandleFactory traceHandleFactory,
            ObjectMapper canonicalTraceMapper,
            @Nullable FrameworkExecutionLifecycle frameworkLifecycle,
            Path traceDirectory)
    {
        if (maxDepth <= 0)
        {
            throw new IllegalArgumentException("maxDepth must be greater than zero");
        }

        this.maxDepth = maxDepth;
        this.traceDirectory = Objects.requireNonNull(traceDirectory, "traceDirectory must not be null");
        this.tracePersistencePolicy = tracePersistencePolicy == null ? TracePersistencePolicy.ONERROR : tracePersistencePolicy;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.observationHandleFactory = Objects.requireNonNull(
                observationHandleFactory, "observationHandleFactory must not be null");
        this.traceHandleFactory = Objects.requireNonNull(traceHandleFactory, "traceHandleFactory must not be null");
        this.canonicalTraceMapper = Objects.requireNonNull(canonicalTraceMapper,
                "canonicalTraceMapper must not be null");
        this.frameworkLifecycle = frameworkLifecycle;
    }

    public LoomspanSessionRunner(
            int maxDepth,
            TracePersistencePolicy tracePersistencePolicy,
            Clock clock,
            ExecutionObservationHandleFactory observationHandleFactory,
            CompletionGraceRetention completionGraceRetention,
            LoomspanProperties.Session.Quotas quotas,
            ObjectMapper canonicalTraceMapper,
            FrameworkExecutionLifecycle frameworkLifecycle,
            Path traceDirectory)
    {
        this(maxDepth, tracePersistencePolicy, clock, observationHandleFactory,
                (sessionId, entrySkill, generationId, policy, handleClock, observationHandle) ->
                        new DefaultExecutionTraceHandle(
                                sessionId, entrySkill, generationId, traceDirectory, policy, handleClock, observationHandle,
                                Objects.requireNonNull(completionGraceRetention,
                                        "completionGraceRetention must not be null"),
                                ConfiguredLimitsSnapshot.from(quotas),
                                Objects.requireNonNull(canonicalTraceMapper,
                                        "canonicalTraceMapper must not be null")),
                canonicalTraceMapper, Objects.requireNonNull(frameworkLifecycle), traceDirectory);
        this.generationTraceRetention = completionGraceRetention;
    }

    public void runWithNewSession(String entrySkill, SkillAdmissionSnapshot snapshot, Consumer<LoomspanSession> action)
    {
        runWithNewSession(entrySkill, snapshot, null, action);
    }

    public void runWithNewSession(String entrySkill, SkillAdmissionSnapshot snapshot,
            @Nullable Authentication authentication, Consumer<LoomspanSession> action)
    {
        Objects.requireNonNull(action, "action must not be null");
        executeRoot(entrySkill, authentication, snapshot, session -> { action.accept(session); return null; },
                (ignored, session, failure) -> null);
    }

    public <T> T callWithNewSession(String entrySkill, SkillAdmissionSnapshot snapshot, Function<LoomspanSession, T> action)
    {
        return callWithNewSession(entrySkill, snapshot, null, action);
    }

    public <T> T callWithNewSession(String entrySkill, SkillAdmissionSnapshot snapshot,
            @Nullable Authentication authentication, Function<LoomspanSession, T> action)
    {
        return callWithNewSession(entrySkill, snapshot, authentication, action,
                (result, session, failure) -> result);
    }

    public <T, R> R callWithNewSession(String entrySkill, SkillAdmissionSnapshot snapshot,
            @Nullable Authentication authentication,
            Function<LoomspanSession, T> action, RootCompletion<T, R> completion)
    {
        return executeRoot(entrySkill, authentication, snapshot, null, action, completion);
    }

    public <T, R> R callWithNewSession(String entrySkill, SkillAdmissionSnapshot snapshot,
            @Nullable Authentication authentication, AutoCloseable generationOwner,
            Function<LoomspanSession, T> action, RootCompletion<T, R> completion)
    {
        return executeRoot(entrySkill, authentication, snapshot, generationOwner, action, completion);
    }

    private <T, R> R executeRoot(String entrySkill, @Nullable Authentication authentication,
            SkillAdmissionSnapshot snapshot, Function<LoomspanSession, T> action, RootCompletion<T, R> completion)
    {
        return executeRoot(entrySkill, authentication, snapshot, null, action, completion);
    }

    private <T, R> R executeRoot(String entrySkill, @Nullable Authentication authentication,
            SkillAdmissionSnapshot snapshot, @Nullable AutoCloseable generationOwner,
            Function<LoomspanSession, T> action, RootCompletion<T, R> completion)
    {
        Objects.requireNonNull(action, "action must not be null");
        Objects.requireNonNull(completion, "completion must not be null");
        FrameworkExecutionLifecycle.AdmittedRoot root;
        try { root = frameworkLifecycle == null ? null : frameworkLifecycle.admitRoot(generationOwner); }
        catch (RuntimeException | Error ex)
        {
            closeOwner(generationOwner);
            throw ex;
        }
        try { return executeAdmittedRoot(entrySkill, authentication, snapshot, root, action, completion); }
        finally { if (root == null) closeOwner(generationOwner); }
    }

    private static void closeOwner(@Nullable AutoCloseable owner)
    {
        if (owner == null) return;
        try { owner.close(); }
        catch (Exception ex) { throw new IllegalStateException("Generation ownership release failed", ex); }
    }

    public <T, R> R callWithAdmittedSession(String entrySkill, SkillAdmissionSnapshot snapshot,
            @Nullable Authentication authentication,
            FrameworkExecutionLifecycle.AdmittedRoot root,
            Function<LoomspanSession, T> action, RootCompletion<T, R> completion)
    {
        Objects.requireNonNull(root, "root must not be null");
        return executeAdmittedRoot(entrySkill, authentication, snapshot, root, action, completion);
    }

    private <T, R> R executeAdmittedRoot(String entrySkill, @Nullable Authentication authentication,
            SkillAdmissionSnapshot snapshot,
            @Nullable FrameworkExecutionLifecycle.AdmittedRoot root,
            Function<LoomspanSession, T> action, RootCompletion<T, R> completion)
    {
        Objects.requireNonNull(action, "action must not be null");
        Objects.requireNonNull(completion, "completion must not be null");
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        var generation = snapshot.entryGeneration();
        if (root != null && !root.claimExecution())
            throw new java.util.concurrent.RejectedExecutionException(
                    "Loomspan invocation admission is no longer executable");
        try
        {
            if (ExecutionBindingScope.current().isPresent())
                throw new IllegalArgumentException("Cannot bind an execution from a different session inside the current scope.");
            var captured = generation.runtime();
            InternalExecutionTraceHandleFactory selectedTraceFactory = captured == null || generationTraceRetention == null
                    ? traceHandleFactory
                    : (sessionId, selectedEntrySkill, namespaceMetadata, policy, handleClock, observationHandle) ->
                            new DefaultExecutionTraceHandle(
                                    sessionId, selectedEntrySkill, namespaceMetadata, traceDirectory, policy, handleClock, observationHandle,
                                    generationTraceRetention,
                                    ConfiguredLimitsSnapshot.from(captured.properties().getSession().getQuotas()),
                                    canonicalTraceMapper);
            String sessionId = UUID.randomUUID().toString();
            completion.started(sessionId);
            LoomspanSession session = new LoomspanSession(
                sessionId,
                entrySkill,
                CapturedNamespaceMetadata.from(snapshot),
                captured == null ? maxDepth : captured.properties().getSession().getMaxDepth(),
                null,
                null,
                null,
                null,
                authentication,
                captured == null ? tracePersistencePolicy : captured.tracePersistence(),
                clock,
                observationHandleFactory,
                selectedTraceFactory,
                () -> UUID.randomUUID().toString(),
                canonicalTraceMapper);
            if (root != null) session.attachAdmittedRoot(root);
            T result;
            try
            {
                result = ExecutionBindingScope.supplyWith(ExecutionBinding.sessionOnly(session, snapshot), () ->
                {
                    Throwable failure = null;
                    try { return action.apply(session); }
                    catch (RuntimeException | Error ex) { failure = ex; throw ex; }
                    finally { completeSession(session, failure); }
                });
            }
            catch (RuntimeException | Error failure)
            {
                try { completion.complete(null, session, failure); }
                catch (RuntimeException | Error completionFailure)
                {
                    if (completionFailure != failure) failure.addSuppressed(completionFailure);
                }
                throw failure;
            }
            return completion.complete(result, session, null);
        }
        finally
        {
            if (root != null) root.completeExecution();
        }
    }

    @FunctionalInterface
    public interface RootCompletion<T, R>
    {
        default void started(String sessionId) {}

        R complete(@Nullable T result, LoomspanSession session, @Nullable Throwable failure);
    }

    private void finalizeSessionTrace(LoomspanSession session, @Nullable Throwable failure)
    {
        ExecutionBinding binding = ExecutionBindingScope.requireCurrent();
        if (binding.session() != session)
        {
            throw new IllegalArgumentException("Explicit session does not match the current execution binding.");
        }
        PhysicalBranchContext branch = binding.branch();
        if (session.getExecutionTrace().completed())
        {
            return;
        }
        LinkedHashMap<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("entryPoint", "session-runner");
        metadata.put("remainingFrames", branch.depth());

        if (branch.depth() > 0)
        {
            IllegalStateException openFrameFailure = new IllegalStateException(
                    "Cannot finalize standalone session '%s' with %d open execution frame(s)."
                            .formatted(session.getSessionId(), branch.depth()));
            String failureId = session.recordFailure(openFrameFailure,
                    Map.of("message", "Standalone session completed with open execution frames"), branch.leaf().orElse(null));
            session.markTraceErrored();
            session.finalizeTrace(new TraceCompletion(
                    TraceOutcome.FAILED,
                    session.getSessionUsage().orElse(
                            ai.loomspan.internal.runtime.usage.SessionUsageSnapshot.empty()),
                    failureId,
                    Map.copyOf(metadata)));
            throw openFrameFailure;
        }

        String terminalFailureId = null;
        if (failure != null)
        {
            LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
            TraceFailureMetadata.addTo(payload, failure, "Session execution failed");
            terminalFailureId = session.recordFailure(failure, Map.copyOf(payload), branch.leaf().orElse(null));
        }

        session.finalizeTrace(new TraceCompletion(
                failure == null
                        ? TraceOutcome.SUCCEEDED
                        : (Thread.currentThread().isInterrupted() ? TraceOutcome.ABORTED : TraceOutcome.FAILED),
                session.getSessionUsage().orElse(
                        ai.loomspan.internal.runtime.usage.SessionUsageSnapshot.empty()),
                terminalFailureId,
                Map.copyOf(metadata)));
    }

    private void completeSession(LoomspanSession session, @Nullable Throwable failure)
    {
        session.resourceLifetime().close();
        RuntimeException cleanupFailure = null;

        try
        {
            finalizeSessionTrace(session, failure);
        }
        catch (RuntimeException ex)
        {
            cleanupFailure = ex;
        }

        if (cleanupFailure != null)
        {
            if (failure != null)
            {
                if (!session.hasFailureRecordingFailure())
                {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            else
            {
                throw cleanupFailure;
            }
        }
    }
}
