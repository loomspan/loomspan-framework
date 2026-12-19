package ai.loomspan.internal.core;
import ai.loomspan.api.ResourceWriter;

import ai.loomspan.api.SkillKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.context.support.DefaultLifecycleProcessor;
import org.springframework.beans.factory.SmartInitializingSingleton;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import ai.loomspan.autoconfigure.LoomspanProperties;
import ai.loomspan.internal.runtime.observation.NoOpExecutionObservationHandleFactory;
import ai.loomspan.internal.runtime.trace.ImmediateCompletionRetention;
import ai.loomspan.internal.serialization.LoomspanJacksonCodecs;
import ai.loomspan.internal.runtime.input.SkillInputValidator;
import ai.loomspan.internal.security.SkillAccessPolicy;
import ai.loomspan.internal.security.SkillRoleEvaluator;
import ai.loomspan.internal.skillapi.DefaultSkillTemplate;
import ai.loomspan.internal.skillapi.DefaultSkillInvocationHandoff;
import ai.loomspan.api.AdmittedSkillInvocation;
import ai.loomspan.api.SkillInvocationHandoff;
import tools.jackson.databind.ObjectMapper;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;

class FrameworkShutdownIntegrationTest
{
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void resourceWritesHonorGraceAndBlockedCallbacksCannotExtendCutoff(boolean finishDuringGrace,
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception
    {
        var context = new AnnotationConfigApplicationContext();
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context,
                finishDuringGrace ? Duration.ofSeconds(2) : Duration.ofMillis(50), executor);
        var root = lifecycle.admitRoot();
        assertThat(root.claimExecution()).isTrue();
        var session = TestLoomspanSessions.withId("resource-shutdown", "default:entry", 3);
        session.attachAdmittedRoot(root);
        var binding = TestExecutionBindings.missionBinding(session);
        var vfs = new ai.loomspan.internal.vfs.SessionLocalVirtualFileSystem(directory);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var finished = new java.util.concurrent.CountDownLatch(1);
        var reader = new java.util.concurrent.atomic.AtomicReference<java.io.InputStream>();
        var writer = new java.util.concurrent.atomic.AtomicReference<java.io.OutputStream>();
        var workerFailure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        Thread worker = Thread.startVirtualThread(() -> {
            try {
                ExecutionBindingScope.callWith(binding, () -> {
                    reader.set(vfs.create(session, "published", null, output -> output.write(1)).getInputStream());
                    ai.loomspan.api.ResourceWriter callback = output -> {
                        writer.set(output); entered.countDown();
                        boolean done = false;
                        while (!done) try { done = release.await(5, TimeUnit.SECONDS); }
                        catch (InterruptedException ignored) { /* Deliberately uncooperative caller. */ }
                        output.write(2);
                    };
                    if (finishDuringGrace) vfs.create(session, "pending", null, callback);
                    else assertThatThrownBy(() -> vfs.create(session, "pending", null, callback))
                            .isInstanceOf(java.io.IOException.class);
                    return null;
                });
            } catch (Throwable failure) { workerFailure.set(failure); }
            finally { binding.requireMission().lifecycle().closeNow(); root.completeExecution(); finished.countDown(); }
        });
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            if (finishDuringGrace) {
                Thread stopper = Thread.startVirtualThread(lifecycle::stop);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
                while (lifecycle.deadlineNanos() == Long.MAX_VALUE && System.nanoTime() < deadline) Thread.onSpinWait();
                assertThat(lifecycle.deadlineNanos()).isNotEqualTo(Long.MAX_VALUE);
                release.countDown();
                stopper.join(Duration.ofSeconds(5));
                assertThat(stopper.isAlive()).isFalse();
                assertThat(directory.resolve(session.entryNamespace()).resolve(session.getSessionId()).resolve("pending")).exists();
            } else {
                lifecycle.stop();
                assertThat(finished.getCount()).isEqualTo(1);
                assertThatThrownBy(reader.get()::read).isInstanceOf(java.io.IOException.class);
                assertThatThrownBy(() -> writer.get().write(3)).isInstanceOf(java.io.IOException.class);
            }
        } finally { release.countDown(); }
        assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
        worker.join(Duration.ofSeconds(5));
        assertThat(workerFailure.get()).isNull();
        lifecycle.destroy();
        context.close();
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void handedOffInvocationStartsAfterFrameworkCloseWithoutReacquiringAdmission() throws Exception
    {
        var context = new AnnotationConfigApplicationContext();
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(1), executor);
        var codecs = LoomspanJacksonCodecs.defaults();
        var runner = new LoomspanSessionRunner(3, TracePersistencePolicy.NEVER, Clock.systemUTC(),
                NoOpExecutionObservationHandleFactory.INSTANCE, ImmediateCompletionRetention.INSTANCE,
                new LoomspanProperties.Session.Quotas(), codecs.canonicalTrace(), lifecycle,
                ai.loomspan.internal.runtime.trace.DefaultExecutionTraceHandle.defaultDirectory());
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        CapabilityMetadata metadata = new CapabilityMetadata("test:root", "default:root", "Root",
                SkillExecutionDescriptor.none(), SkillAccessPolicy.unrestricted(), arguments -> "ok",
                SkillKind.JAVA, CapabilityToolDescriptor.generic("default:root", "Root"), null);
        registry.register("default:root", metadata);
        var template = new DefaultSkillTemplate(registry.manager(), router, runner, new ObjectMapper(),
                new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);
        var handoff = new DefaultSkillInvocationHandoff(template, lifecycle);
        org.mockito.Mockito.when(router.execute(any(), any(), any(), any())).thenReturn("ok");
        var admitted = handoff.handoff("default", "root", Map.of());
        String generationId = admitted.generationId();
        assertThat(generationId).isEqualTo(registry.manager().active("default").id());
        assertThat(lifecycle.activeRootCount()).isOne();

        Thread stopper = Thread.ofVirtual().start(lifecycle::stop);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (lifecycle.deadlineNanos() == Long.MAX_VALUE && System.nanoTime() < deadline)
            Thread.onSpinWait();

        assertThat(admitted.invoke().text()).isEqualTo("ok");
        assertThat(admitted.generationId()).isEqualTo(generationId);
        stopper.join(Duration.ofSeconds(1));
        assertThat(stopper.isAlive()).isFalse();
        assertThat(lifecycle.activeRootCount()).isZero();
        verify(router).execute(any(), any(), any(), any());
        assertThatThrownBy(() -> handoff.handoff("default", "root", Map.of()))
                .isInstanceOf(ai.loomspan.api.SkillException.class)
                .hasCauseInstanceOf(RejectedExecutionException.class)
                .satisfies(failure -> assertThat(((ai.loomspan.api.SkillException) failure).getSessionId()).isNull());
        lifecycle.destroy();
        context.close();
    }

    @Test
    void parentAndChildCloseEventsOnlyCloseTheirOwningLifecycle()
    {
        var parent = new AnnotationConfigApplicationContext();
        parent.refresh();
        var child = new AnnotationConfigApplicationContext();
        child.setParent(parent);
        child.refresh();
        var parentExecutor = Executors.newVirtualThreadPerTaskExecutor();
        var childExecutor = Executors.newVirtualThreadPerTaskExecutor();
        var parentLifecycle = new FrameworkExecutionLifecycle(parent, Duration.ofMillis(100), parentExecutor);
        var childLifecycle = new FrameworkExecutionLifecycle(child, Duration.ofMillis(100), childExecutor);

        parentLifecycle.onApplicationEvent(new ContextClosedEvent(child));
        childLifecycle.onApplicationEvent(new ContextClosedEvent(parent));

        parentLifecycle.admitRoot().close();
        childLifecycle.admitRoot().close();
        parentLifecycle.destroy();
        childLifecycle.destroy();
        child.close();
        parent.close();
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void closeEventRejectsLateRootBeforeSessionConstruction()
    {
        var context = new AnnotationConfigApplicationContext();
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofMillis(100), executor);
        var observationCreations = new AtomicInteger();
        var actionCalled = new AtomicBoolean();
        var codecs = LoomspanJacksonCodecs.defaults();
        var runner = new LoomspanSessionRunner(
                3,
                TracePersistencePolicy.ONERROR,
                Clock.systemUTC(),
                (sessionId, entrySkill) -> {
                    observationCreations.incrementAndGet();
                    return NoOpExecutionObservationHandleFactory.INSTANCE.create(sessionId, entrySkill);
                },
                ImmediateCompletionRetention.INSTANCE,
                new LoomspanProperties.Session.Quotas(),
                codecs.canonicalTrace(),
                lifecycle, ai.loomspan.internal.runtime.trace.DefaultExecutionTraceHandle.defaultDirectory());
        context.addApplicationListener(lifecycle);
        context.refresh();
        var admitted = lifecycle.admitRoot();

        context.publishEvent(new ContextClosedEvent(context));

        assertThatThrownBy(() -> runner.callWithNewSession("late", ai.loomspan.testkit.TestSkillGenerations.snapshot(ai.loomspan.testkit.TestSkillGenerations.empty()), session -> {
            actionCalled.set(true);
            return "unreachable";
        })).isInstanceOf(RejectedExecutionException.class);
        assertThat(observationCreations).hasValue(0);
        assertThat(actionCalled).isFalse();
        admitted.close();
        lifecycle.stop();
        lifecycle.destroy();
        context.close();
    }

    @Test
    void validationDoesNotReserveAdmissionForLaterInvocation()
    {
        var context = new AnnotationConfigApplicationContext();
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofMillis(100), executor);
        var codecs = LoomspanJacksonCodecs.defaults();
        var runner = new LoomspanSessionRunner(3, TracePersistencePolicy.NEVER, Clock.systemUTC(),
                NoOpExecutionObservationHandleFactory.INSTANCE, ImmediateCompletionRetention.INSTANCE,
                new LoomspanProperties.Session.Quotas(), codecs.canonicalTrace(), lifecycle,
                ai.loomspan.internal.runtime.trace.DefaultExecutionTraceHandle.defaultDirectory());
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        registry.register("default:root", new CapabilityMetadata("test:root", "default:root", "Root",
                SkillExecutionDescriptor.none(), SkillAccessPolicy.unrestricted(), arguments -> "ok",
                SkillKind.JAVA, CapabilityToolDescriptor.generic("default:root", "Root"), null));
        var template = new DefaultSkillTemplate(registry.manager(), router, runner, new ObjectMapper(),
                new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);
        context.addApplicationListener(lifecycle);
        context.refresh();

        template.validate("default", "root", Map.of());
        context.publishEvent(new ContextClosedEvent(context));

        assertThatThrownBy(() -> template.invoke("default", "root", Map.of()))
                .isInstanceOf(ai.loomspan.api.SkillException.class)
                .hasCauseInstanceOf(java.util.concurrent.RejectedExecutionException.class)
                .satisfies(failure -> assertThat(((ai.loomspan.api.SkillException) failure).getSessionId()).isNull());
        verify(router, never()).execute(any(), any(), any(), any());
        lifecycle.stop();
        lifecycle.destroy();
        context.close();
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void standardAsynchronousMulticasterStillClosesFrameworkAdmissionSynchronously()
    {
        var context = new AnnotationConfigApplicationContext();
        var eventExecutor = Executors.newSingleThreadExecutor();
        var missionExecutor = Executors.newVirtualThreadPerTaskExecutor();
        var multicaster = new SimpleApplicationEventMulticaster();
        multicaster.setTaskExecutor(eventExecutor);
        context.getBeanFactory().registerSingleton(
                AnnotationConfigApplicationContext.APPLICATION_EVENT_MULTICASTER_BEAN_NAME, multicaster);
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofMillis(100), missionExecutor);
        context.addApplicationListener(lifecycle);
        context.refresh();

        context.publishEvent(new ContextClosedEvent(context));

        assertThatThrownBy(lifecycle::admitRoot).isInstanceOf(RejectedExecutionException.class);
        lifecycle.stop();
        lifecycle.destroy();
        eventExecutor.shutdownNow();
        context.close();
    }

    @Test
    void independentCloseListenersWorkInEitherRegistrationOrder()
    {
        verifyIndependentListeners(true);
        verifyIndependentListeners(false);
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void skippedOrFailedEventDeliveryStillUsesNonwaitingFallback()
    {
        var context = new AnnotationConfigApplicationContext();
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(1), executor);
        var admitted = lifecycle.admitRoot();

        lifecycle.destroy();

        assertThatThrownBy(lifecycle::admitRoot).isInstanceOf(RejectedExecutionException.class);
        assertThat(executor.isShutdown()).isTrue();
        admitted.close();
        lifecycle.destroy();
        context.close();
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void failedStartupDestroysTheLifecycleWithoutWaiting()
    {
        var context = new AnnotationConfigApplicationContext();
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        context.registerBean(FrameworkExecutionLifecycle.class,
                () -> new FrameworkExecutionLifecycle(context, Duration.ofSeconds(1), executor));
        context.registerBean(SmartInitializingSingleton.class,
                () -> () -> { throw new IllegalStateException("startup failed"); });

        assertThatThrownBy(context::refresh).isInstanceOf(RuntimeException.class);

        assertThat(executor.isShutdown()).isTrue();
        context.close();
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void throwingCloseListenerCannotSkipLifecycleStopFallback()
    {
        var context = new AnnotationConfigApplicationContext();
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofMillis(25), executor);
        context.getBeanFactory().registerSingleton("frameworkExecutionLifecycle", lifecycle);
        context.addApplicationListener((ContextClosedEvent event) -> {
            throw new IllegalStateException("listener failed");
        });
        context.addApplicationListener(lifecycle);
        context.refresh();

        context.close();

        assertThatThrownBy(lifecycle::admitRoot).isInstanceOf(RejectedExecutionException.class);
        assertThat(executor.isShutdown()).isTrue();
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void shorterSpringPhaseTimeoutDoesNotTruncateFrameworkWaitAndKeepsLowerPhaseResourceRunning()
            throws Exception
    {
        var context = new AnnotationConfigApplicationContext();
        var missionExecutor = Executors.newVirtualThreadPerTaskExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(1), missionExecutor);
        var requiredResource = new RecordingLifecycle();
        context.getBeanFactory().registerSingleton("frameworkExecutionLifecycle", lifecycle);
        context.getBeanFactory().registerSingleton("requiredResource", requiredResource);
        context.addApplicationListener(lifecycle);
        context.refresh();
        ((DefaultLifecycleProcessor) context.getBean(
                AbstractApplicationContext.LIFECYCLE_PROCESSOR_BEAN_NAME))
                .setTimeoutPerShutdownPhase(10L);
        var admitted = lifecycle.admitRoot();

        Thread closeThread = Thread.ofVirtual().start(context::close);
        long eventDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (lifecycle.deadlineNanos() == Long.MAX_VALUE && System.nanoTime() < eventDeadline)
            Thread.onSpinWait();
        assertThat(lifecycle.deadlineNanos()).isNotEqualTo(Long.MAX_VALUE);
        Thread.sleep(50L);
        assertThat(closeThread.isAlive()).isTrue();
        assertThat(requiredResource.running.get()).isTrue();

        admitted.close();
        closeThread.join(Duration.ofSeconds(1));
        assertThat(closeThread.isAlive()).isFalse();
        assertThat(requiredResource.running.get()).isFalse();
    }

    private static final class RecordingLifecycle implements SmartLifecycle
    {
        private final AtomicBoolean running = new AtomicBoolean();

        @Override public void start() { running.set(true); }
        @Override public void stop() { running.set(false); }
        @Override public boolean isRunning() { return running.get(); }
        @Override public int getPhase() { return 0; }
    }

    private static void verifyIndependentListeners(boolean hostFirst)
    {
        var context = new AnnotationConfigApplicationContext();
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofMillis(100), executor);
        var eventReturns = new AtomicInteger();
        context.refresh();
        var codecs = LoomspanJacksonCodecs.defaults();
        var runner = new LoomspanSessionRunner(3, TracePersistencePolicy.NEVER, Clock.systemUTC(),
                NoOpExecutionObservationHandleFactory.INSTANCE, ImmediateCompletionRetention.INSTANCE,
                new LoomspanProperties.Session.Quotas(), codecs.canonicalTrace(), lifecycle,
                ai.loomspan.internal.runtime.trace.DefaultExecutionTraceHandle.defaultDirectory());
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        CapabilityMetadata metadata = new CapabilityMetadata("test:root", "default:root", "Root",
                SkillExecutionDescriptor.none(), SkillAccessPolicy.unrestricted(), arguments -> "ok",
                SkillKind.JAVA, CapabilityToolDescriptor.generic("default:root", "Root"), null);
        registry.register("default:root", metadata);
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        org.mockito.Mockito.when(router.execute(any(), any(), any(), any())).thenReturn("ok");
        var template = new DefaultSkillTemplate(registry.manager(), router, runner, new ObjectMapper(),
                new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);
        var handoff = new DefaultSkillInvocationHandoff(template, lifecycle);
        var hostGate = new ApplicationDispatchGate(handoff);
        ApplicationListener<ContextClosedEvent> hostCloseListener = event -> {
            hostGate.close();
            eventReturns.incrementAndGet();
        };
        if (hostFirst)
        {
            context.addApplicationListener(hostCloseListener);
            context.addApplicationListener(lifecycle);
        }
        else
        {
            context.addApplicationListener(lifecycle);
            context.addApplicationListener(hostCloseListener);
        }
        var admitted = hostGate.handoff("default", "root", Map.of());
        assertThat(admitted).isNotNull();

        context.publishEvent(new ContextClosedEvent(context));

        assertThat(hostGate.closed()).isTrue();
        assertThat(eventReturns).hasValue(1);
        assertThatThrownBy(lifecycle::admitRoot).isInstanceOf(RejectedExecutionException.class);
        assertThat(admitted.invoke().text()).isEqualTo("ok");
        verify(router).execute(any(), any(), any(), any());
        assertThat(hostGate.handoff("default", "root", Map.of())).isNull();
        assertThat(hostGate.handoffAttempts()).isOne();
        admitted.release();
        lifecycle.stop();
        lifecycle.destroy();
        context.close();
    }

    private static final class ApplicationDispatchGate
    {
        private final SkillInvocationHandoff handoff;
        private boolean closed;
        private int handoffAttempts;

        private ApplicationDispatchGate(SkillInvocationHandoff handoff)
        {
            this.handoff = handoff;
        }

        synchronized AdmittedSkillInvocation handoff(String namespace, String localName, Map<String, Object> input)
        {
            if (closed) return null;
            handoffAttempts++;
            return handoff.handoff(namespace, localName, input);
        }

        synchronized void close() { closed = true; }
        synchronized boolean closed() { return closed; }
        synchronized int handoffAttempts() { return handoffAttempts; }
    }
}
