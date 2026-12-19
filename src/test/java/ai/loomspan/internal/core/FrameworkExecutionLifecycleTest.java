package ai.loomspan.internal.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.support.StaticApplicationContext;

import java.time.Duration;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import ai.loomspan.autoconfigure.LoomspanProperties;
import ai.loomspan.internal.runtime.observation.NoOpExecutionObservationHandleFactory;
import ai.loomspan.internal.runtime.trace.ImmediateCompletionRetention;
import ai.loomspan.internal.serialization.LoomspanJacksonCodecs;
import ai.loomspan.internal.runtime.trace.BlockingTraceHandleTestSupport;

class FrameworkExecutionLifecycleTest
{
    @Test
    void nestedPhysicalWorkRetainsRootOwnershipAfterLogicalCompletionAndCutoff() throws Exception
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(1), executor);
        var fixture = new TestCapabilityRegistry();
        fixture.register("default:leaf", ai.loomspan.testkit.TestSkillGenerations.leaf());
        var manager = fixture.manager();
        var retired = new CopyOnWriteArrayList<String>();
        manager.onGenerationRetired(retired::add);
        var captured = manager.capture(SkillIdentity.parse("default:leaf"));
        String oldId = captured.snapshot().entryGeneration().id();
        var root = lifecycle.admitRoot(captured.lease());
        var session = ai.loomspan.internal.core.TestLoomspanSessions.create("retirement", "default:entry", 8);
        session.attachAdmittedRoot(root);
        var parent = new MissionContext(session, "default:parent", "default-parent", null);
        var child = new MissionContext(session, "child", "child", parent);
        assertThat(root.claimExecution()).isTrue();
        parent.lifecycle().markOwningStarted();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Thread physicalWorker = Thread.ofVirtual().start(() -> {
            child.lifecycle().markOwningStarted();
            started.countDown();
            try
            {
                while (release.getCount() != 0)
                    try { release.await(); }
                    catch (InterruptedException ignored) { /* Uncooperative physical work. */ }
            }
            finally { child.lifecycle().owningReturned(); }
        });
        assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
        ai.loomspan.testkit.TestSkillGenerations.activate(manager, fixture.generation());
        assertThat(manager.namespaceSnapshots().getFirst().priorGenerationsDrained()).isFalse();
        ai.loomspan.testkit.TestSkillGenerations.activate(manager, ai.loomspan.testkit.TestSkillGenerations.empty());
        assertThat(manager.namespaceSnapshots().getFirst().priorGenerationsDrained()).isFalse();
        assertThat(retired).doesNotContain(oldId);

        parent.lifecycle().closeNow();
        child.lifecycle().frameworkCutoff(System.nanoTime());
        child.lifecycle().closeNow();
        root.completeExecution();
        assertThat(retired).doesNotContain(oldId);
        parent.lifecycle().owningReturned();
        assertThat(retired).doesNotContain(oldId);
        physicalWorker.interrupt();
        assertThat(retired).doesNotContain(oldId);
        assertThat(manager.namespaceSnapshots().getFirst().priorGenerationsDrained()).isFalse();
        release.countDown();
        physicalWorker.join(Duration.ofSeconds(2));
        assertThat(physicalWorker.isAlive()).isFalse();
        assertThat(retired).contains(oldId).hasSize(2);
        assertThat(manager.namespaceSnapshots().getFirst().priorGenerationsDrained()).isTrue();
        root.completeExecution();
        assertThat(retired).contains(oldId).hasSize(2);
        lifecycle.destroy();
    }

    @Test
    @Timeout(value = 3, unit = TimeUnit.SECONDS)
    void updateActivationGateAndShutdownClosureHaveOneOrdering() throws Exception
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(1), executor);
        var activationEntered = new CountDownLatch(1);
        var releaseActivation = new CountDownLatch(1);
        var closureStarted = new CountDownLatch(1);
        var activated = new AtomicBoolean();
        var closureCompleted = new AtomicBoolean();
        var activationFailure = new AtomicReference<Throwable>();
        Thread publisher = Thread.ofVirtual().start(() -> {
            try
            {
                lifecycle.whileAdmissionOpen(() -> {
                    activationEntered.countDown();
                    try { releaseActivation.await(); }
                    catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new AssertionError(ex); }
                    activated.set(true);
                });
            }
            catch (Throwable ex) { activationFailure.set(ex); }
        });
        try
        {
            assertThat(activationEntered.await(1, TimeUnit.SECONDS)).isTrue();
            Thread closer = Thread.ofVirtual().start(() -> {
                closureStarted.countDown();
                lifecycle.closeAdmission();
                closureCompleted.set(true);
            });
            assertThat(closureStarted.await(1, TimeUnit.SECONDS)).isTrue();
            long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            while (closer.getState() != Thread.State.BLOCKED && System.nanoTime() < waitDeadline)
                Thread.onSpinWait();
            assertThat(closer.getState()).isEqualTo(Thread.State.BLOCKED);
            assertThat(closureCompleted).isFalse();
            releaseActivation.countDown();
            publisher.join(Duration.ofSeconds(1));
            closer.join(Duration.ofSeconds(1));
            assertThat(activationFailure.get()).isNull();
            assertThat(activated).isTrue();
            assertThat(closureCompleted).isTrue();
            assertThatThrownBy(() -> lifecycle.whileAdmissionOpen(() -> activated.set(false)))
                    .isInstanceOf(RejectedExecutionException.class);
            assertThat(activated).isTrue();
        }
        finally
        {
            releaseActivation.countDown();
            lifecycle.destroy();
        }
    }

    @Test
    @Timeout(value = 3, unit = TimeUnit.SECONDS)
    void actualTraceCompletionWriteRemainsUnderRootUntilReleased() throws Exception
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(2), executor);
        var trace = new BlockingTraceHandleTestSupport();
        var runner = new LoomspanSessionRunner(3, TracePersistencePolicy.ALWAYS, Clock.systemUTC(),
                NoOpExecutionObservationHandleFactory.INSTANCE, trace::create, lifecycle);
        var observerEntered = new AtomicBoolean();
        Thread caller = Thread.ofVirtual().start(() -> runner.callWithNewSession(
                "entry", ai.loomspan.testkit.TestSkillGenerations.snapshot(ai.loomspan.testkit.TestSkillGenerations.empty()), null,
                session -> "done", (result, session, failure) -> {
                    observerEntered.set(true);
                    assertThat(lifecycle.activeRootCount()).isOne();
                    return result;
                }));
        assertThat(trace.awaitCompletionAppend(1, TimeUnit.SECONDS)).isTrue();
        assertThat(lifecycle.activeRootCount()).isOne();
        Thread stopper = Thread.ofVirtual().start(lifecycle::stop);
        Thread.sleep(25L);
        assertThat(stopper.isAlive()).isTrue();
        assertThat(observerEntered).isFalse();

        trace.releaseCompletionAppend();
        caller.join(Duration.ofSeconds(1));
        stopper.join(Duration.ofSeconds(1));
        assertThat(observerEntered).isTrue();
        assertThat(lifecycle.activeRootCount()).isZero();
        lifecycle.destroy();
    }

    @Test
    @Timeout(value = 3, unit = TimeUnit.SECONDS)
    void blockedActualTraceCompletionCannotExtendShutdownBudget() throws Exception
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofMillis(50), executor);
        var trace = new BlockingTraceHandleTestSupport();
        var runner = new LoomspanSessionRunner(3, TracePersistencePolicy.ALWAYS, Clock.systemUTC(),
                NoOpExecutionObservationHandleFactory.INSTANCE, trace::create, lifecycle);
        Thread caller = Thread.ofVirtual().start(
                () -> runner.runWithNewSession("entry", ai.loomspan.testkit.TestSkillGenerations.snapshot(ai.loomspan.testkit.TestSkillGenerations.empty()), session -> { }));
        assertThat(trace.awaitCompletionAppend(1, TimeUnit.SECONDS)).isTrue();

        long started = System.nanoTime();
        lifecycle.stop();
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertThat(elapsedMillis).isLessThan(500L);
        assertThat(lifecycle.activeRootCount()).isOne();
        trace.releaseCompletionAppend();
        caller.join(Duration.ofSeconds(1));
        assertThat(caller.isAlive()).isFalse();
        assertThat(lifecycle.activeRootCount()).isZero();
        lifecycle.destroy();
    }

    @Test
    void pendingAdmissionExecutesExactlyOnceAndCompletesOneRoot()
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(1), executor);
        var root = lifecycle.admitRoot();

        assertThat(root.claimExecution()).isTrue();
        assertThat(root.claimExecution()).isFalse();
        root.close();
        assertThat(lifecycle.activeRootCount()).isOne();
        root.completeExecution();
        root.completeExecution();
        assertThat(lifecycle.activeRootCount()).isZero();
        lifecycle.destroy();
    }

    @Test
    void pendingAdmissionReleaseIsIdempotentAndPreventsExecution()
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(1), executor);
        var fixture = new TestCapabilityRegistry();
        fixture.register("default:leaf", ai.loomspan.testkit.TestSkillGenerations.leaf());
        var manager = fixture.manager();
        var root = lifecycle.admitRoot(manager.capture(SkillIdentity.parse("default:leaf")).lease());
        ai.loomspan.testkit.TestSkillGenerations.activate(manager, ai.loomspan.testkit.TestSkillGenerations.empty());
        assertThat(manager.namespaceSnapshots().getFirst().priorGenerationsDrained()).isFalse();

        root.close();
        root.close();

        assertThat(root.claimExecution()).isFalse();
        assertThat(lifecycle.activeRootCount()).isZero();
        assertThat(manager.namespaceSnapshots().getFirst().priorGenerationsDrained()).isTrue();
        lifecycle.destroy();
    }

    @Test
    void cutoffInvalidatesAndReleasesPendingAdmission()
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var nanoTime = new AtomicLong(100L);
        var lifecycle = new FrameworkExecutionLifecycle(
                context, Duration.ofNanos(50L), executor, nanoTime::get);
        var root = lifecycle.admitRoot();
        lifecycle.closeAdmission();
        nanoTime.set(151L);

        lifecycle.stop();

        assertThat(root.claimExecution()).isFalse();
        root.close();
        assertThat(lifecycle.activeRootCount()).isZero();
        lifecycle.destroy();
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void executionClaimWinsReleaseAndCutoffWithoutPrematureRootRelease() throws Exception
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var nanoTime = new AtomicLong(100L);
        var lifecycle = new FrameworkExecutionLifecycle(
                context, Duration.ofNanos(50L), executor, nanoTime::get);
        var root = lifecycle.admitRoot();
        var claimed = new CountDownLatch(1);
        var complete = new CountDownLatch(1);
        var executionFailure = new AtomicReference<Throwable>();
        Thread execution = Thread.ofVirtual().start(() -> {
            try
            {
                assertThat(root.claimExecution()).isTrue();
                claimed.countDown();
                complete.await();
                root.completeExecution();
            }
            catch (Throwable ex)
            {
                executionFailure.set(ex);
            }
        });
        assertThat(claimed.await(1, TimeUnit.SECONDS)).isTrue();

        root.close();
        lifecycle.closeAdmission();
        nanoTime.set(151L);
        lifecycle.stop();

        assertThat(root.claimExecution()).isFalse();
        assertThat(lifecycle.activeRootCount()).isOne();
        complete.countDown();
        execution.join(Duration.ofSeconds(1));
        assertThat(execution.isAlive()).isFalse();
        assertThat(executionFailure.get()).isNull();
        assertThat(lifecycle.activeRootCount()).isZero();
        lifecycle.destroy();
    }

    @Test
    void acceptsPositiveDurationsLargerThanNanosecondsCanRepresent()
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(
                context, Duration.ofSeconds(Long.MAX_VALUE), executor, () -> 0L);

        lifecycle.closeAdmission();

        assertThat(lifecycle.deadlineNanos()).isEqualTo(Long.MAX_VALUE);
        lifecycle.destroy();
    }

    @Test
    void owningCloseEventAtomicallyRejectsLateRootsAndDoesNotWait()
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(1), executor);
        var root = lifecycle.admitRoot();

        lifecycle.onApplicationEvent(new ContextClosedEvent(context));

        assertThat(lifecycle.supportsAsyncExecution()).isFalse();
        assertThat(lifecycle.activeRootCount()).isOne();
        assertThatThrownBy(lifecycle::admitRoot).isInstanceOf(RejectedExecutionException.class);
        root.close();
        root.close();
        assertThat(lifecycle.activeRootCount()).isZero();
        lifecycle.destroy();
    }

    @Test
    void foreignContextEventDoesNotCloseAdmission()
    {
        var owner = new StaticApplicationContext();
        var foreign = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(owner, Duration.ofSeconds(1), executor);

        lifecycle.onApplicationEvent(new ContextClosedEvent(foreign));

        lifecycle.admitRoot().close();
        lifecycle.destroy();
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void deadlinePublishesLockFreeMissionCutoffAndCancelsRegisteredFuture()
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofMillis(25), executor);
        var root = lifecycle.admitRoot();
        var session = ai.loomspan.internal.core.TestLoomspanSessions.create("shutdown", "default:entry", 3);
        session.attachAdmittedRoot(root);
        var mission = new MissionContext(session, "entry", "frame", null);
        var future = new FutureTask<Void>(() -> null);
        mission.lifecycle().registerOwningFuture(future);
        var invocation = ExecutorInvocations.create(java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of(),
                "default:entry", "generation", "consumer-generation", mission.lifecycle()::isCancelled, mission.lifecycle()::remainingExecutionTime, org.mockito.Mockito.mock(ai.loomspan.api.extensions.v1.ExecutorDiagnostics.class), org.mockito.Mockito.mock(ai.loomspan.api.SkillResources.class));
        assertThat(invocation.remainingTime()).isEmpty();
        assertThat(invocation.isCancelled()).isFalse();

        lifecycle.stop();

        assertThat(invocation.remainingTime()).contains(Duration.ZERO);
        assertThat(invocation.isCancelled()).isTrue();
        assertThat(future.isCancelled()).isTrue();
        assertThat(mission.lifecycle().primaryCancellation()).get()
                .extracting(MissionLifecycle.PrimaryCancellation::cause)
                .isInstanceOf(FrameworkShutdownException.class);
        root.close();
        lifecycle.destroy();
    }

    @Test
    void runnerCompletionOccursAfterBindingRestorationAndBeforeRootRelease()
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(1), executor);
        var codecs = LoomspanJacksonCodecs.defaults();
        var runner = new LoomspanSessionRunner(3, TracePersistencePolicy.ONERROR, Clock.systemUTC(),
                NoOpExecutionObservationHandleFactory.INSTANCE, ImmediateCompletionRetention.INSTANCE,
                new LoomspanProperties.Session.Quotas(), codecs.canonicalTrace(), lifecycle,
                ai.loomspan.internal.runtime.trace.DefaultExecutionTraceHandle.defaultDirectory());

        String value = runner.callWithNewSession("entry", ai.loomspan.testkit.TestSkillGenerations.snapshot(ai.loomspan.testkit.TestSkillGenerations.empty()), null, session -> "done", (result, session, failure) -> {
            assertThat(ExecutionBindingScope.current()).isEmpty();
            assertThat(lifecycle.activeRootCount()).isOne();
            return result;
        });

        assertThat(value).isEqualTo("done");
        assertThat(lifecycle.activeRootCount()).isZero();
        lifecycle.destroy();
    }

    @Test
    void failureCompletionOccursOnceAfterBindingRestorationAndBeforeRootRelease()
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(5), executor);
        var codecs = LoomspanJacksonCodecs.defaults();
        var runner = new LoomspanSessionRunner(3, TracePersistencePolicy.NEVER, Clock.systemUTC(),
                NoOpExecutionObservationHandleFactory.INSTANCE, ImmediateCompletionRetention.INSTANCE,
                new LoomspanProperties.Session.Quotas(), codecs.canonicalTrace(), lifecycle,
                ai.loomspan.internal.runtime.trace.DefaultExecutionTraceHandle.defaultDirectory());
        IllegalStateException failure = new IllegalStateException("failed");
        AtomicLong callbacks = new AtomicLong();
        AtomicBoolean resultWasNull = new AtomicBoolean();
        AtomicReference<Throwable> observedFailure = new AtomicReference<>();
        AtomicBoolean journalWasAvailable = new AtomicBoolean();
        AtomicBoolean bindingWasRestored = new AtomicBoolean();
        AtomicLong rootsDuringCompletion = new AtomicLong();

        assertThatThrownBy(() -> runner.callWithNewSession("entry", ai.loomspan.testkit.TestSkillGenerations.snapshot(ai.loomspan.testkit.TestSkillGenerations.empty()), null, session -> {
            throw failure;
        }, (result, session, completionFailure) -> {
            callbacks.incrementAndGet();
            resultWasNull.set(result == null);
            observedFailure.set(completionFailure);
            journalWasAvailable.set(session.getFinalizedExecutionJournal().isPresent());
            bindingWasRestored.set(ExecutionBindingScope.current().isEmpty());
            rootsDuringCompletion.set(lifecycle.activeRootCount());
            return null;
        })).isSameAs(failure);

        assertThat(callbacks).hasValue(1);
        assertThat(resultWasNull).isTrue();
        assertThat(observedFailure).hasValue(failure);
        assertThat(journalWasAvailable).isTrue();
        assertThat(bindingWasRestored).isTrue();
        assertThat(rootsDuringCompletion).hasValue(1);
        assertThat(lifecycle.activeRootCount()).isZero();
        lifecycle.destroy();
    }

    @Test
    @Timeout(value = 3, unit = TimeUnit.SECONDS)
    void shutdownWaitsForSlowFailureCompletionUnderOneRoot() throws Exception
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(2), executor);
        var codecs = LoomspanJacksonCodecs.defaults();
        var runner = new LoomspanSessionRunner(3, TracePersistencePolicy.NEVER, Clock.systemUTC(),
                NoOpExecutionObservationHandleFactory.INSTANCE, ImmediateCompletionRetention.INSTANCE,
                new LoomspanProperties.Session.Quotas(), codecs.canonicalTrace(), lifecycle,
                ai.loomspan.internal.runtime.trace.DefaultExecutionTraceHandle.defaultDirectory());
        var completionEntered = new CountDownLatch(1);
        var releaseCompletion = new CountDownLatch(1);
        var invocationFailure = new AtomicReference<Throwable>();
        var completionThread = new AtomicReference<Thread>();
        var stopReturned = new AtomicBoolean();
        IllegalStateException failure = new IllegalStateException("failed");

        Thread caller = Thread.ofVirtual().start(() -> {
            try
            {
                runner.callWithNewSession("entry", ai.loomspan.testkit.TestSkillGenerations.snapshot(ai.loomspan.testkit.TestSkillGenerations.empty()), null, session -> {
                    throw failure;
                }, (result, session, observedFailure) -> {
                    completionThread.set(Thread.currentThread());
                    completionEntered.countDown();
                    try { releaseCompletion.await(); }
                    catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                    return null;
                });
            }
            catch (Throwable ex)
            {
                invocationFailure.set(ex);
            }
        });
        assertThat(completionEntered.await(1, TimeUnit.SECONDS)).isTrue();
        Thread stopper = Thread.ofVirtual().start(() -> {
            lifecycle.stop();
            stopReturned.set(true);
        });

        try
        {
            Thread.sleep(25L);
            assertThat(stopReturned).isFalse();
            assertThat(lifecycle.activeRootCount()).isOne();
            assertThat(completionThread).hasValue(caller);
        }
        finally
        {
            releaseCompletion.countDown();
        }
        caller.join(Duration.ofSeconds(1));
        stopper.join(Duration.ofSeconds(1));
        assertThat(caller.isAlive()).isFalse();
        assertThat(stopper.isAlive()).isFalse();
        assertThat(invocationFailure).hasValue(failure);
        assertThat(stopReturned).isTrue();
        assertThat(lifecycle.activeRootCount()).isZero();
        lifecycle.destroy();
    }

    @Test
    void missionRegisteredAfterAdmissionCloseInheritsTheSharedDeadline()
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var nanoTime = new AtomicLong(100L);
        var lifecycle = new FrameworkExecutionLifecycle(
                context, Duration.ofNanos(50L), executor, nanoTime::get);
        var root = lifecycle.admitRoot();
        lifecycle.closeAdmission();
        var session = ai.loomspan.internal.core.TestLoomspanSessions.create("late-mission", "default:entry", 3);
        session.attachAdmittedRoot(root);
        var mission = new MissionContext(session, "entry", "frame", null, nanoTime::get);
        var binding = ai.loomspan.testkit.TestSkillGenerations.binding(session, mission, new PhysicalBranchContext(session), ai.loomspan.testkit.TestSkillGenerations.empty());

        MissionLifecycle.PrimaryCancellation cancellation = mission.lifecycle().beginCancellation(
                binding, new IllegalStateException("local"), () -> "failure", false);

        assertThat(cancellation.deadlineNanos()).isEqualTo(150L);
        root.close();
        lifecycle.destroy();
    }

    @Test
    void repeatedCloseDoesNotRenewTheDeadline()
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var nanoTime = new AtomicLong(100L);
        var lifecycle = new FrameworkExecutionLifecycle(
                context, Duration.ofNanos(50L), executor, nanoTime::get);

        lifecycle.closeAdmission();
        nanoTime.set(1_000L);
        lifecycle.closeAdmission();

        assertThat(lifecycle.deadlineNanos()).isEqualTo(150L);
        lifecycle.destroy();
    }

    @Test
    void saturatedDeadlineStillConsumesElapsedTime()
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var nanoTime = new AtomicLong(100L);
        var lifecycle = new FrameworkExecutionLifecycle(
                context, Duration.ofNanos(Long.MAX_VALUE - 50L), executor, nanoTime::get);

        lifecycle.closeAdmission();
        nanoTime.set(200L);

        assertThat(lifecycle.deadlineNanos()).isEqualTo(Long.MAX_VALUE);
        assertThat(lifecycle.remainingNanos()).isEqualTo(Long.MAX_VALUE - 200L);
        lifecycle.destroy();
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void interruptedStopWaitsForAdmittedRootInsteadOfPublishingEarlyCutoff() throws Exception
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(1), executor);
        var root = lifecycle.admitRoot();
        var session = ai.loomspan.internal.core.TestLoomspanSessions.create("interrupted-stop", "default:entry", 3);
        session.attachAdmittedRoot(root);
        var mission = new MissionContext(session, "entry", "frame", null);
        var future = new FutureTask<Void>(() -> null);
        mission.lifecycle().registerOwningFuture(future);
        var stopReturned = new AtomicBoolean();
        Thread stopThread = Thread.ofVirtual().start(() -> {
            lifecycle.stop();
            stopReturned.set(true);
        });
        long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (!isWaiting(stopThread) && System.nanoTime() < waitDeadline)
            Thread.onSpinWait();
        assertThat(isWaiting(stopThread)).isTrue();

        stopThread.interrupt();
        Thread.sleep(25L);

        assertThat(stopReturned).isFalse();
        assertThat(future.isCancelled()).isFalse();
        root.close();
        stopThread.join(Duration.ofSeconds(1));
        assertThat(stopReturned).isTrue();
        assertThat(stopThread.isInterrupted()).isTrue();
        lifecycle.destroy();
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void interruptedStopKeepsWaitingForExecutorWithinTheSharedBudget() throws Exception
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var workStarted = new CountDownLatch(1);
        var releaseWork = new AtomicBoolean();
        executor.submit(() -> {
            workStarted.countDown();
            while (!releaseWork.get()) Thread.onSpinWait();
        });
        assertThat(workStarted.await(1, TimeUnit.SECONDS)).isTrue();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(1), executor);
        var stopReturned = new AtomicBoolean();
        Thread stopThread = Thread.ofVirtual().start(() -> {
            lifecycle.stop();
            stopReturned.set(true);
        });
        long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (!isWaiting(stopThread) && System.nanoTime() < waitDeadline)
            Thread.onSpinWait();
        assertThat(isWaiting(stopThread)).isTrue();

        try
        {
            stopThread.interrupt();
            Thread.sleep(25L);

            assertThat(stopReturned).isFalse();
        }
        finally
        {
            releaseWork.set(true);
        }
        stopThread.join(Duration.ofSeconds(1));
        assertThat(stopReturned).isTrue();
        assertThat(stopThread.isInterrupted()).isTrue();
        lifecycle.destroy();
    }

    private static boolean isWaiting(Thread thread)
    {
        return thread.getState() == Thread.State.WAITING || thread.getState() == Thread.State.TIMED_WAITING;
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void destructionFallbackDoesNotWaitForUncooperativeExecutorWork() throws Exception
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var started = new CountDownLatch(1);
        var release = new AtomicBoolean();
        executor.submit(() -> {
            started.countDown();
            while (!release.get()) Thread.onSpinWait();
        });
        assertThat(started.await(1, TimeUnit.SECONDS)).isTrue();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(1), executor);

        lifecycle.destroy();

        assertThat(executor.isShutdown()).isTrue();
        assertThat(executor.isTerminated()).isFalse();
        release.set(true);
        assertThat(executor.awaitTermination(1, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void frameworkCutoffDoesNotWaitForMissionLockHeldByWriter() throws Exception
    {
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofMillis(25), executor);
        var root = lifecycle.admitRoot();
        var session = ai.loomspan.internal.core.TestLoomspanSessions.create("blocked-writer", "default:entry", 3);
        session.attachAdmittedRoot(root);
        var mission = new MissionContext(session, "entry", "frame", null);
        var binding = ai.loomspan.testkit.TestSkillGenerations.binding(session, mission, new PhysicalBranchContext(session), ai.loomspan.testkit.TestSkillGenerations.empty());
        var writerEntered = new CountDownLatch(1);
        var releaseWriter = new CountDownLatch(1);
        var writerFailure = new AtomicReference<Throwable>();
        Thread writer = Thread.ofVirtual().start(() -> {
            try
            {
                MissionLifecycle.runIfWritable(binding, () -> {
                    writerEntered.countDown();
                    try { releaseWriter.await(); }
                    catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                });
            }
            catch (Throwable ex) { writerFailure.set(ex); }
        });
        assertThat(writerEntered.await(1, TimeUnit.SECONDS)).isTrue();

        lifecycle.stop();

        releaseWriter.countDown();
        writer.join(Duration.ofSeconds(1));
        assertThat(writer.isAlive()).isFalse();
        assertThat(writerFailure.get()).isNull();
        assertThat(mission.lifecycle().primaryCancellation()).get()
                .extracting(MissionLifecycle.PrimaryCancellation::cause)
                .isInstanceOf(FrameworkShutdownException.class);
        assertThat(MissionLifecycle.runIfWritable(binding, () -> { })).isFalse();
        root.close();
        lifecycle.destroy();
    }
}
