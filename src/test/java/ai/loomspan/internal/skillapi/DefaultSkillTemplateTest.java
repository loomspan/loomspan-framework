package ai.loomspan.internal.skillapi;

import tools.jackson.databind.ObjectMapper;
import ai.loomspan.api.SkillException;
import ai.loomspan.api.SkillExecutionView;
import ai.loomspan.api.SkillInputValidationException;
import ai.loomspan.internal.core.LoomspanSessionRunner;
import ai.loomspan.internal.core.CapabilityExecutionRouter;
import ai.loomspan.internal.core.CapabilityInvoker;
import ai.loomspan.api.SkillKind;
import ai.loomspan.internal.core.CapabilityMetadata;
import ai.loomspan.internal.core.CapabilityToolDescriptor;
import ai.loomspan.internal.core.TestCapabilityRegistry;
import ai.loomspan.internal.core.FrameworkExecutionLifecycle;
import ai.loomspan.autoconfigure.LoomspanProperties;
import ai.loomspan.internal.runtime.observation.NoOpExecutionObservationHandleFactory;
import ai.loomspan.internal.runtime.trace.ImmediateCompletionRetention;
import ai.loomspan.internal.serialization.LoomspanJacksonCodecs;
import org.springframework.context.support.StaticApplicationContext;
import ai.loomspan.internal.core.SkillExecutionDescriptor;
import ai.loomspan.internal.runtime.input.SkillInputContract;
import ai.loomspan.internal.runtime.input.SkillInputContractResolver;
import ai.loomspan.internal.runtime.input.SkillInputValidator;
import ai.loomspan.internal.security.SkillRoleEvaluator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DefaultSkillTemplateTest {

    @Test
    void invocationIdentityMatchesRootWithoutPublicMapping()
    {
        var registry = new TestCapabilityRegistry();
        registry.register("default:invoice-parser", yamlSkillMetadata());
        var router = mock(CapabilityExecutionRouter.class);
        var mapper = mock(SkillExecutionViewMapper.class);
        var rootId = new AtomicReference<String>();
        var failure = new AtomicReference<RuntimeException>();
        when(router.execute(any(), any(), any(), eq(null))).thenAnswer(call -> {
            ai.loomspan.internal.core.LoomspanSession session = call.getArgument(2);
            rootId.set(session.getSessionId());
            if (failure.get() != null) throw failure.get();
            return "  {\"value\":42}\r\n";
        });
        var template = new DefaultSkillTemplate(registry.manager(), router, new LoomspanSessionRunner(4),
                new ObjectMapper(), new SkillInputValidator(), new SkillRoleEvaluator(null, null), null, mapper);
        var lifecycle = new FrameworkExecutionLifecycle(new StaticApplicationContext(), Duration.ofSeconds(1),
                Executors.newSingleThreadExecutor());
        var handoff = new DefaultSkillInvocationHandoff(template, lifecycle);
        try
        {
            List<java.util.function.Supplier<ai.loomspan.api.SkillInvocationResult>> operations = List.of(
                    () -> template.invoke("default", "invoice-parser", Map.of("payload", "hello")),
                    () -> template.invoke("default", "invoice-parser", new InvoiceRequest("hello")),
                    () -> template.invoke("default", "invoice-parser", Map.of("payload", "hello"), null),
                    () -> template.invoke("default", "invoice-parser", new InvoiceRequest("hello"), null),
                    () -> handoff.handoff("default", "invoice-parser", Map.of("payload", "hello")).invoke(),
                    () -> handoff.handoff("default", "invoice-parser", Map.of("payload", "hello")).invoke(null));
            var ids = new java.util.HashSet<String>();
            for (var operation : operations)
            {
                var result = operation.get();
                assertThat(result.text()).isEqualTo("  {\"value\":42}\r\n");
                assertThat(result.sessionId()).isEqualTo(rootId.get()).isNotBlank();
                assertThat(ids.add(result.sessionId())).isTrue();
            }
            for (RuntimeException source : List.of(new IllegalStateException("execution"),
                    new SkillException("authored"), new ai.loomspan.api.RecoverableSkillException("recover"),
                    new ai.loomspan.api.PlannerInabilityException("unable"),
                    new SkillInputValidationException("invalid", List.of()), new AccessDeniedException("denied")))
            {
                failure.set(source);
                for (var operation : operations)
                    assertThatThrownBy(operation::get).hasCause(source).satisfies(error -> {
                        if (error instanceof ai.loomspan.api.SkillAccessDeniedException denial)
                            assertThat(denial.getSessionId()).isEqualTo(rootId.get());
                        else
                        {
                            assertThat(error).isInstanceOf(source instanceof SkillException ? source.getClass() : SkillException.class);
                            assertThat(((SkillException) error).getSessionId()).isEqualTo(rootId.get());
                        }
                    });
            }
            org.mockito.Mockito.verifyNoInteractions(mapper);
        }
        finally { lifecycle.destroy(); }
    }

    @Test
    void mappingFailurePreservesSuccessfulResultAndRootIdentity()
    {
        var registry = new TestCapabilityRegistry();
        registry.register("default:invoice-parser", yamlSkillMetadata());
        var router = mock(CapabilityExecutionRouter.class);
        var mapper = mock(SkillExecutionViewMapper.class);
        var rootId = new AtomicReference<String>();
        var mappingFailure = new IllegalArgumentException("mapping failed");
        when(router.execute(any(), any(), any(), eq(null))).thenAnswer(call -> {
            ai.loomspan.internal.core.LoomspanSession session = call.getArgument(2);
            rootId.set(session.getSessionId());
            return "  {\"value\":42}\r\n";
        });
        when(mapper.map(any())).thenThrow(mappingFailure);
        var template = new DefaultSkillTemplate(registry.manager(), router, new LoomspanSessionRunner(4),
                new ObjectMapper(), new SkillInputValidator(), new SkillRoleEvaluator(null, null), null, mapper);
        var observerCalled = new AtomicBoolean();
        var result = template.invoke("default", "invoice-parser", Map.of("payload", "hello"),
                view -> observerCalled.set(true));

        assertThat(result.text()).isEqualTo("  {\"value\":42}\r\n");
        assertThat(result.sessionId()).isEqualTo(rootId.get()).isNotBlank();
        assertThat(observerCalled).isFalse();
        verify(router).execute(any(), any(), any(), eq(null));
        verify(mapper).map(any());
    }

    @Test
    void initializationFailureStillExposesAllocatedIdentity()
    {
        var registry = new TestCapabilityRegistry();
        registry.register("default:invoice-parser", yamlSkillMetadata());
        var router = mock(CapabilityExecutionRouter.class);
        var rootId = new AtomicReference<String>();
        var initializationFailure = new IllegalStateException("initialization failed");
        var runner = new LoomspanSessionRunner(4, ai.loomspan.internal.core.TracePersistencePolicy.NEVER,
                fixedClock(), (id, entry) -> { rootId.set(id); throw initializationFailure; });
        var template = new DefaultSkillTemplate(registry.manager(), router, runner,
                new ObjectMapper(), new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);
        assertThatThrownBy(() -> template.invoke("default", "invoice-parser", Map.of("payload", "hello")))
                .isInstanceOf(SkillException.class).hasCause(initializationFailure)
                .satisfies(error -> assertThat(((SkillException) error).getSessionId()).isEqualTo(rootId.get()).isNotBlank());
        org.mockito.Mockito.verifyNoInteractions(router);
    }

    @Test
    void preSessionFailureCannotReuseAnotherInvocationsIdentity()
    {
        var registry = new TestCapabilityRegistry();
        registry.register("default:invoice-parser", yamlSkillMetadata());
        var router = mock(CapabilityExecutionRouter.class);
        var strategy = mock(SecurityContextHolderStrategy.class);
        var foreign = new SkillException("previous", null, null, "another-root");
        when(strategy.getContext()).thenThrow(foreign);
        var template = new DefaultSkillTemplate(registry.manager(), router, new LoomspanSessionRunner(4),
                new ObjectMapper(), new SkillInputValidator(), new SkillRoleEvaluator(null, null), strategy);
        var lifecycle = new FrameworkExecutionLifecycle(new StaticApplicationContext(), Duration.ofSeconds(1),
                Executors.newSingleThreadExecutor());
        try
        {
            var handoff = new DefaultSkillInvocationHandoff(template, lifecycle);
            for (org.assertj.core.api.ThrowableAssert.ThrowingCallable operation :
                    List.<org.assertj.core.api.ThrowableAssert.ThrowingCallable>of(
                            () -> template.invoke("default", "invoice-parser", Map.of("payload", "hello")),
                            () -> handoff.handoff("default", "invoice-parser", Map.of("payload", "hello"))))
                assertThatThrownBy(operation).isInstanceOf(SkillException.class).hasCause(foreign)
                        .satisfies(error -> assertThat(((SkillException) error).getSessionId()).isNull());
            assertThat(foreign.getSessionId()).isEqualTo("another-root");
            org.mockito.Mockito.verifyNoInteractions(router);
        }
        finally { lifecycle.destroy(); }
    }

    @Test
    void ownershipReleaseFailureStillExposesRootIdentity()
    {
        var registry = new TestCapabilityRegistry();
        registry.register("default:invoice-parser", yamlSkillMetadata());
        var router = mock(CapabilityExecutionRouter.class);
        var template = new DefaultSkillTemplate(registry.manager(), router, new LoomspanSessionRunner(4),
                new ObjectMapper(), new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);
        var rootId = new AtomicReference<String>();
        when(router.execute(any(), any(), any(), eq(null))).thenAnswer(call -> {
            ai.loomspan.internal.core.LoomspanSession session = call.getArgument(2);
            rootId.set(session.getSessionId());
            return "ok";
        });
        var original = template.prepareMap("default", "invoice-parser", Map.of("payload", "hello"));
        var lease = mock(ai.loomspan.internal.skill.SkillGenerationManager.OwnerLease.class);
        org.mockito.Mockito.doThrow(new IllegalStateException("release failed")).when(lease).close();
        var prepared = new DefaultSkillTemplate.PreparedInput(original.snapshot(), original.capability(), original.validation(), lease);
        try
        {
            assertThatThrownBy(() -> template.invokePrepared(prepared, null, null, null))
                    .isInstanceOf(SkillException.class).hasCauseInstanceOf(IllegalStateException.class)
                    .satisfies(error -> assertThat(((SkillException) error).getSessionId()).isEqualTo(rootId.get()));
        }
        finally { original.lease().close(); }
    }

    @Test
    void callerIdentityMatchesCanonicalTraceAcrossRetentionPolicies(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)
            throws Exception
    {
        for (var policy : ai.loomspan.internal.core.TracePersistencePolicy.values())
            for (boolean admitted : List.of(false, true))
                for (boolean observe : List.of(false, true))
                    for (boolean fail : List.of(false, true))
                    {
                        var registry = new TestCapabilityRegistry();
                        registry.register("default:invoice-parser", yamlSkillMetadata());
                        var router = mock(CapabilityExecutionRouter.class);
                        var rootId = new AtomicReference<String>();
                        var activePath = new AtomicReference<String>();
                        var view = new AtomicReference<SkillExecutionView>();
                        when(router.execute(any(), any(), any(), eq(null))).thenAnswer(call -> {
                            ai.loomspan.internal.core.LoomspanSession session = call.getArgument(2);
                            rootId.set(session.getSessionId());
                            activePath.set(session.getExecutionTrace().filePath());
                            if (fail) throw new IllegalStateException("execution failed");
                            return "exact";
                        });
                        var lifecycle = new FrameworkExecutionLifecycle(new StaticApplicationContext(), Duration.ofSeconds(1),
                                Executors.newSingleThreadExecutor());
                        var runner = new LoomspanSessionRunner(4, policy, fixedClock(), NoOpExecutionObservationHandleFactory.INSTANCE,
                                ImmediateCompletionRetention.INSTANCE, new LoomspanProperties.Session.Quotas(),
                                LoomspanJacksonCodecs.defaults().canonicalTrace(), lifecycle, root);
                        var template = new DefaultSkillTemplate(registry.manager(), router, runner, new ObjectMapper(),
                                new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);
                        java.util.function.Consumer<SkillExecutionView> observer = observe ? view::set : null;
                        java.util.function.Supplier<ai.loomspan.api.SkillInvocationResult> invoke = admitted
                                ? () -> new DefaultSkillInvocationHandoff(template, lifecycle)
                                        .handoff("default", "invoice-parser", Map.of("payload", "hello")).invoke(observer)
                                : () -> template.invoke("default", "invoice-parser", Map.of("payload", "hello"), observer);
                        try
                        {
                            String callerId;
                            if (fail)
                            {
                                var failure = org.assertj.core.api.Assertions.catchThrowableOfType(SkillException.class, invoke::get);
                                callerId = failure.getSessionId();
                            }
                            else
                            {
                                var result = invoke.get();
                                assertThat(result.text()).isEqualTo("exact");
                                callerId = result.sessionId();
                            }
                            assertThat(callerId).isNotBlank().isEqualTo(rootId.get());
                            if (observe) assertThat(view.get().sessionId()).isEqualTo(callerId);
                            else assertThat(view).hasNullValue();
                            String active = activePath.get();
                            var trace = java.nio.file.Path.of(active.substring(0, active.length() - ".in-progress".length()));
                            boolean retained = policy == ai.loomspan.internal.core.TracePersistencePolicy.ALWAYS
                                    || (policy == ai.loomspan.internal.core.TracePersistencePolicy.ONERROR && fail);
                            assertThat(java.nio.file.Files.exists(trace)).isEqualTo(retained);
                            if (retained)
                            {
                                var records = new java.util.ArrayList<ai.loomspan.internal.core.TraceRecord>();
                                ai.loomspan.internal.runtime.trace.ExecutionTraceReaders.ndjson().read(trace, records::add);
                                assertThat(records).isNotEmpty().allSatisfy(record -> assertThat(record.sessionId()).isEqualTo(callerId));
                                assertThat(records.getFirst().data().path("sessionId").asText()).isEqualTo(callerId);
                            }
                        }
                        finally { lifecycle.destroy(); }
                    }
    }

    @Test
    void finalizationFailureStillExposesIdentityWhenRequestedViewIsUnavailable(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path root)
    {
        var registry = new TestCapabilityRegistry();
        registry.register("default:invoice-parser", yamlSkillMetadata());
        var router = mock(CapabilityExecutionRouter.class);
        var rootId = new AtomicReference<String>();
        when(router.execute(any(), any(), any(), eq(null))).thenAnswer(call -> {
            ai.loomspan.internal.core.LoomspanSession session = call.getArgument(2);
            rootId.set(session.getSessionId());
            String active = session.getExecutionTrace().filePath();
            var completed = java.nio.file.Path.of(active.substring(0, active.length() - ".in-progress".length()));
            java.nio.file.Files.createDirectory(completed);
            java.nio.file.Files.writeString(completed.resolve("marker"), "owned");
            return "ok";
        });
        var lifecycle = new FrameworkExecutionLifecycle(new StaticApplicationContext(), Duration.ofSeconds(1), Executors.newSingleThreadExecutor());
        var runner = new LoomspanSessionRunner(4, ai.loomspan.internal.core.TracePersistencePolicy.ALWAYS, fixedClock(),
                NoOpExecutionObservationHandleFactory.INSTANCE, ImmediateCompletionRetention.INSTANCE,
                new LoomspanProperties.Session.Quotas(), LoomspanJacksonCodecs.defaults().canonicalTrace(), lifecycle, root);
        var template = new DefaultSkillTemplate(registry.manager(), router, runner, new ObjectMapper(),
                new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);
        try
        {
            assertThatThrownBy(() -> template.invoke("default", "invoice-parser", Map.of("payload", "hello"),
                    view -> { throw new AssertionError("view unavailable"); }))
                    .isInstanceOf(SkillException.class).hasCauseInstanceOf(IllegalStateException.class)
                    .satisfies(error -> {
                        assertThat(((SkillException) error).getSessionId()).isEqualTo(rootId.get()).isNotBlank();
                        assertThat(error.getCause()).hasMessageContaining("Failed to finalize execution trace");
                        assertThat(error.getSuppressed()).isEmpty();
                    });
        }
        finally { lifecycle.destroy(); }
    }

    @Test
    void handoffCapturesPreparedInputAndCallingAuthentication()
    {
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        CapabilityMetadata metadata = yamlSkillMetadata();
        registry.register(metadata.name(), metadata);
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(2), executor);
        var codecs = LoomspanJacksonCodecs.defaults();
        var runner = new LoomspanSessionRunner(4, ai.loomspan.internal.core.TracePersistencePolicy.ALWAYS,
                fixedClock(), NoOpExecutionObservationHandleFactory.INSTANCE,
                ImmediateCompletionRetention.INSTANCE, new LoomspanProperties.Session.Quotas(),
                codecs.canonicalTrace(), lifecycle,
                ai.loomspan.internal.runtime.trace.DefaultExecutionTraceHandle.defaultDirectory());
        DefaultSkillTemplate template = new DefaultSkillTemplate(
                registry.manager(), router, runner, new ObjectMapper(), new SkillInputValidator(),
                new SkillRoleEvaluator(null, null), null);
        DefaultSkillInvocationHandoff handoff = new DefaultSkillInvocationHandoff(template, lifecycle);
        var captured = new UsernamePasswordAuthenticationToken(
                "captured", "n/a", List.of(new SimpleGrantedAuthority("ROLE_ALLOWED")));
        var worker = new UsernamePasswordAuthenticationToken("worker", "n/a", List.of());
        AtomicReference<Object> observedAuthentication = new AtomicReference<>();
        when(router.execute(eq(metadata), eq(Map.of("payload", "hello")), any(), eq(null)))
                .thenAnswer(invocation -> {
                    ai.loomspan.internal.core.LoomspanSession session = invocation.getArgument(2);
                    observedAuthentication.set(session.getAuthentication().orElse(null));
                    return "ok";
                });
        SecurityContextHolder.getContext().setAuthentication(captured);
        Map<String, Object> mutableInput = new LinkedHashMap<>();
        mutableInput.put("payload", "hello");
        var admitted = handoff.handoff("default", "invoice-parser", mutableInput);
        String generationId = admitted.generationId();
        assertThat(generationId).isEqualTo(registry.manager().active("default").id()).isNotBlank();
        mutableInput.clear();
        SecurityContextHolder.getContext().setAuthentication(worker);

        assertThat(admitted.invoke().text()).isEqualTo("ok");
        assertThat(admitted.generationId()).isEqualTo(generationId);
        assertThat(((AtomicReference<?>) org.springframework.test.util.ReflectionTestUtils
                .getField(admitted, "payload")).get()).isNull();
        assertThat(observedAuthentication).hasValue(captured);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isSameAs(worker);
        admitted.release();
        assertThat(admitted.generationId()).isEqualTo(generationId);
        assertThatThrownBy(admitted::invoke)
                .isInstanceOf(SkillException.class)
                .hasMessage("Skill 'default:invoice-parser' execution failed.");
        lifecycle.destroy();
    }

    @Test
    void releasedAndCutOffHandoffsCannotExecute()
    {
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register("default:invoice-parser", yamlSkillMetadata());
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        var context = new StaticApplicationContext();
        var executor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofMillis(1), executor);
        var codecs = LoomspanJacksonCodecs.defaults();
        var runner = new LoomspanSessionRunner(4, ai.loomspan.internal.core.TracePersistencePolicy.NEVER,
                fixedClock(), NoOpExecutionObservationHandleFactory.INSTANCE,
                ImmediateCompletionRetention.INSTANCE, new LoomspanProperties.Session.Quotas(),
                codecs.canonicalTrace(), lifecycle,
                ai.loomspan.internal.runtime.trace.DefaultExecutionTraceHandle.defaultDirectory());
        DefaultSkillInvocationHandoff handoff = new DefaultSkillInvocationHandoff(
                new DefaultSkillTemplate(registry.manager(), router, runner, new ObjectMapper(),
                        new SkillInputValidator(), new SkillRoleEvaluator(null, null), null), lifecycle);
        var released = handoff.handoff("default", "invoice-parser", Map.of("payload", "hello"));
        String generationId = released.generationId();
        assertThat(generationId).isNotBlank();
        released.release();
        released.release();
        assertThat(released.generationId()).isEqualTo(generationId);
        assertThatThrownBy(released::invoke).isInstanceOf(SkillException.class);

        var cutOff = handoff.handoff("default", "invoice-parser", Map.of("payload", "hello"));
        assertThat(cutOff.generationId()).isEqualTo(generationId);
        lifecycle.stop();
        assertThat(((AtomicReference<?>) org.springframework.test.util.ReflectionTestUtils
                .getField(cutOff, "payload")).get()).isNull();
        assertThatThrownBy(cutOff::invoke).isInstanceOf(SkillException.class);
        assertThat(cutOff.generationId()).isEqualTo(generationId);
        verify(router, never()).execute(any(), any(), any(), any());
        lifecycle.destroy();
    }

    @Test
    void concurrentIdReadsDoNotClaimOrChangeAnExecutingAdmission() throws Exception
    {
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        CapabilityMetadata metadata = yamlSkillMetadata();
        registry.register(metadata.name(), metadata);
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        CountDownLatch executing = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        when(router.execute(eq(metadata), any(), any(), eq(null))).thenAnswer(invocation -> {
            executing.countDown();
            assertThat(finish.await(2, TimeUnit.SECONDS)).isTrue();
            return "ok";
        });
        var context = new StaticApplicationContext();
        var lifecycleExecutor = Executors.newSingleThreadExecutor();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(2), lifecycleExecutor);
        var codecs = LoomspanJacksonCodecs.defaults();
        var runner = new LoomspanSessionRunner(4, ai.loomspan.internal.core.TracePersistencePolicy.NEVER,
                fixedClock(), NoOpExecutionObservationHandleFactory.INSTANCE,
                ImmediateCompletionRetention.INSTANCE, new LoomspanProperties.Session.Quotas(),
                codecs.canonicalTrace(), lifecycle,
                ai.loomspan.internal.runtime.trace.DefaultExecutionTraceHandle.defaultDirectory());
        var template = new DefaultSkillTemplate(registry.manager(), router, runner, new ObjectMapper(),
                new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);
        var admitted = new DefaultSkillInvocationHandoff(template, lifecycle)
                .handoff("default", "invoice-parser", Map.of("payload", "hello"));
        String id = admitted.generationId();
        try (var readers = Executors.newVirtualThreadPerTaskExecutor())
        {
            var pendingReads = java.util.stream.IntStream.range(0, 8)
                    .mapToObj(index -> readers.submit(() -> {
                        for (int i = 0; i < 1000; i++)
                            assertThat(admitted.generationId()).isEqualTo(id);
                        return admitted.generationId();
                    })).toList();
            for (var read : pendingReads)
                assertThat(read.get(2, TimeUnit.SECONDS)).isEqualTo(id);
            var invocation = readers.submit(() -> admitted.invoke());
            assertThat(executing.await(2, TimeUnit.SECONDS)).isTrue();
            var executingReads = java.util.stream.IntStream.range(0, 8)
                    .mapToObj(index -> readers.submit(admitted::generationId)).toList();
            for (var read : executingReads)
                assertThat(read.get(2, TimeUnit.SECONDS)).isEqualTo(id);
            finish.countDown();
            assertThat(invocation.get(2, TimeUnit.SECONDS).text()).isEqualTo("ok");
            assertThat(admitted.generationId()).isEqualTo(id);
            assertThatThrownBy(admitted::invoke).isInstanceOf(SkillException.class);
        }
        finally
        {
            finish.countDown();
            lifecycle.destroy();
        }
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void capturesCurrentSecurityContextAuthenticationForRootInvocation() {
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        DefaultSkillTemplate template = new DefaultSkillTemplate(
                registry.manager(),
                router,
                new LoomspanSessionRunner(4, ai.loomspan.internal.core.TracePersistencePolicy.ALWAYS, fixedClock()),
                new ObjectMapper(),
                new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);
        CapabilityMetadata yamlSkill = yamlSkillMetadata();
        registry.register("default:invoice-parser", yamlSkill);
        var authentication = new UsernamePasswordAuthenticationToken(
                "alice",
                "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_ALLOWED")));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        AtomicReference<Object> observedAuthentication = new AtomicReference<>();
        when(router.execute(eq(yamlSkill), eq(Map.of("payload", "hello")), any(), eq(null)))
                .thenAnswer(invocation -> {
                    ai.loomspan.internal.core.LoomspanSession session = invocation.getArgument(2);
                    observedAuthentication.set(session.getAuthentication().orElse(null));
                    return "\"ok\"";
                });

        template.invoke("default", "invoice-parser", Map.of("payload", "hello"));

        assertThat(observedAuthentication.get()).isSameAs(authentication);
    }

    @Test
    void snapshotsAccessDeniedExceptionWithSessionIdentity() {
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        DefaultSkillTemplate template = templateWithRegisteredSkill(router);
        AccessDeniedException failure = new AccessDeniedException("default-denied");
        when(router.execute(any(), any(), any(), eq(null))).thenThrow(failure);

        assertThatThrownBy(() -> template.invoke("default", "invoice-parser", Map.of("payload", "hello")))
                .isInstanceOf(ai.loomspan.api.SkillAccessDeniedException.class).hasCause(failure)
                .satisfies(error -> assertThat(((ai.loomspan.api.SkillAccessDeniedException) error).getSessionId()).isNotBlank());
    }

    @Test
    void snapshotsExistingSkillExceptionWithSessionIdentity() {
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        DefaultSkillTemplate template = templateWithRegisteredSkill(router);
        SkillException failure = new SkillException("safe");
        when(router.execute(any(), any(), any(), eq(null))).thenThrow(failure);

        assertThatThrownBy(() -> template.invoke("default", "invoice-parser", Map.of("payload", "hello")))
                .isInstanceOf(SkillException.class).hasCause(failure)
                .satisfies(error -> assertThat(((SkillException) error).getSessionId()).isNotBlank());
    }

    @Test
    void executionFailureDeliversAvailableHistoryOnceWithoutChangingFacadeFailure() {
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        DefaultSkillTemplate template = templateWithRegisteredSkill(router);
        IllegalStateException failure = new IllegalStateException("internal provider details");
        when(router.execute(any(), any(), any(), eq(null))).thenAnswer(invocation -> {
            ai.loomspan.internal.core.LoomspanSession session = invocation.getArgument(2);
            session.recordFailure(new IllegalStateException("preceding failure"),
                    Map.of("message", "preceding history"), null);
            throw failure;
        });
        AtomicInteger observerCalls = new AtomicInteger();
        AtomicReference<SkillExecutionView> observed = new AtomicReference<>();

        assertThatThrownBy(() -> template.invoke(
                "default", "invoice-parser", Map.of("payload", "hello"), view -> {
                    observerCalls.incrementAndGet();
                    observed.set(view);
                }))
                .isInstanceOf(SkillException.class)
                .hasMessage("Skill 'default:invoice-parser' execution failed.")
                .hasCause(failure)
                .satisfies(error -> assertThat(((SkillException) error).getSessionId()).isEqualTo(observed.get().sessionId()));
        assertThat(observerCalls).hasValue(1);
        assertThat(observed.get().events()).extracting(event -> event.type())
                .containsExactly("ERROR", "ERROR");
        assertThat(observed.get().events()).extracting(event -> event.details().get("message"))
                .containsExactly("preceding history", "Session execution failed");
    }

    @Test
    void validateUsesInvocationPreparationAndCallingAuthenticationWithoutExecution()
    {
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        CapabilityMetadata restricted = new CapabilityMetadata(
                "yaml:invoiceParser", "default:invoice-parser", "Invoice parser",
                SkillExecutionDescriptor.none(),
                ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of("ALLOWED")),
                noopInvoker(), SkillKind.JAVA,
                CapabilityToolDescriptor.generic("default:invoice-parser", "Invoice parser"),
                yamlSkillMetadata().inputContract(), null);
        registry.register("default:invoice-parser", restricted);
        LoomspanSessionRunner sessionRunner = mock(LoomspanSessionRunner.class);
        DefaultSkillTemplate template = new DefaultSkillTemplate(
                registry.manager(), router,
                sessionRunner,
                new ObjectMapper(), new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);

        assertThatThrownBy(() -> template.validate("default", "invoice-parser", Map.of("payload", "hello")))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Access denied for capability 'default:invoice-parser'");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "alice", "n/a", List.of(new SimpleGrantedAuthority("ROLE_ALLOWED"))));

        ai.loomspan.internal.core.LoomspanSession existingSession =
                ai.loomspan.internal.core.TestLoomspanSessions.create(4, "existing");
        ai.loomspan.internal.core.ExecutionBinding existingBinding =
                ai.loomspan.internal.core.ExecutionBinding.sessionOnly(existingSession, ai.loomspan.testkit.TestSkillGenerations.snapshot(ai.loomspan.testkit.TestSkillGenerations.empty()));
        ai.loomspan.internal.core.ExecutionBindingScope.runWith(existingBinding, () -> {
            template.validate("default", "invoice-parser", Map.of("payload", "hello"));
            template.validate("default", "invoice-parser", new InvoiceRequest("hello"));
            assertThat(ai.loomspan.internal.core.ExecutionBindingScope.requireCurrent()).isSameAs(existingBinding);
        });

        verify(router, never()).execute(any(), any(), any(), any());
        org.mockito.Mockito.verifyNoInteractions(sessionRunner);
    }

    @Test
    void validateMatchesInvokeValidationAndObjectConversionFailures()
    {
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        DefaultSkillTemplate template = templateWithRegisteredSkill(router);

        Throwable validateInputFailure = org.assertj.core.api.Assertions.catchThrowable(
                () -> template.validate("default", "invoice-parser", Map.of()));
        Throwable invokeInputFailure = org.assertj.core.api.Assertions.catchThrowable(
                () -> template.invoke("default", "invoice-parser", Map.of()));
        assertThat(validateInputFailure).isInstanceOf(SkillInputValidationException.class);
        assertThat(invokeInputFailure).isInstanceOf(SkillInputValidationException.class);
        assertThat(validateInputFailure.getMessage()).isEqualTo(invokeInputFailure.getMessage());
        assertThat(((SkillInputValidationException) validateInputFailure).getIssues())
                .isEqualTo(((SkillInputValidationException) invokeInputFailure).getIssues());

        Throwable validateConversionFailure = org.assertj.core.api.Assertions.catchThrowable(
                () -> template.validate("default", "invoice-parser", (Object) "not-an-object"));
        Throwable invokeConversionFailure = org.assertj.core.api.Assertions.catchThrowable(
                () -> template.invoke("default", "invoice-parser", (Object) "not-an-object"));
        assertThat(validateConversionFailure).isInstanceOf(SkillException.class)
                .hasMessage("Skill 'default:invoice-parser' execution failed.")
                .hasCauseInstanceOf(RuntimeException.class);
        assertThat(invokeConversionFailure).isInstanceOf(SkillException.class)
                .hasMessage(validateConversionFailure.getMessage())
                .hasCauseInstanceOf(validateConversionFailure.getCause().getClass());
        verify(router, never()).execute(any(), any(), any(), any());
    }

    @Test
    void validatePreservesDistinctNullRulesAndUnknownFailure()
    {
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        registry.register("default:generic", new CapabilityMetadata(
                "yaml:generic", "default:generic", "Generic", SkillExecutionDescriptor.none(),
                ai.loomspan.internal.security.SkillAccessPolicy.unrestricted(), noopInvoker(),
                SkillKind.JAVA, CapabilityToolDescriptor.generic("default:generic", "Generic"), null));
        DefaultSkillTemplate template = new DefaultSkillTemplate(
                registry.manager(), router, new LoomspanSessionRunner(4), new ObjectMapper(),
                new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);

        template.validate("default", "generic", (Map<String, Object>) null);
        assertThatThrownBy(() -> template.validate("default", "generic", (Object) null))
                .isInstanceOf(SkillInputValidationException.class)
                .hasMessage("Skill input must not be null.");
        assertThatThrownBy(() -> template.validate("default", "missing", Map.of()))
                .isInstanceOf(SkillException.class)
                .hasMessage("Unknown skill 'default:missing'");
        verify(router, never()).execute(any(), any(), any(), any());
    }

    @Test
    void failureObserverFailureDoesNotMaskExecutionFailure()
    {
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        DefaultSkillTemplate template = templateWithRegisteredSkill(router);
        IllegalStateException executionFailure = new IllegalStateException("execution failed");
        IllegalArgumentException observerFailure = new IllegalArgumentException("observer failed");
        when(router.execute(any(), any(), any(), eq(null))).thenThrow(executionFailure);

        assertThatThrownBy(() -> template.invoke("default", "invoice-parser", Map.of("payload", "hello"), view -> {
            throw observerFailure;
        }))
                .isInstanceOf(SkillException.class)
                .hasCause(executionFailure);
        assertThat(executionFailure.getSuppressed()).contains(observerFailure);
    }

    @Test
    void mappingFailurePreservesOriginalSkillFailureAndRootIdentity()
    {
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        CapabilityMetadata metadata = yamlSkillMetadata();
        registry.register(metadata.name(), metadata);
        SkillException executionFailure = new SkillException("execution failed");
        var originalDetail = new IllegalStateException("original detail");
        executionFailure.addSuppressed(originalDetail);
        IllegalArgumentException mapperFailure = new IllegalArgumentException("mapping failed");
        var rootId = new AtomicReference<String>();
        when(router.execute(any(), any(), any(), eq(null))).thenAnswer(call -> {
            ai.loomspan.internal.core.LoomspanSession session = call.getArgument(2);
            rootId.set(session.getSessionId());
            throw executionFailure;
        });
        SkillExecutionViewMapper mapper = mock(SkillExecutionViewMapper.class);
        when(mapper.map(any(ai.loomspan.internal.core.LoomspanSession.class))).thenThrow(mapperFailure);
        DefaultSkillTemplate template = new DefaultSkillTemplate(
                registry.manager(), router, new LoomspanSessionRunner(4), new ObjectMapper(),
                new SkillInputValidator(), new SkillRoleEvaluator(null, null), null, mapper);
        AtomicBoolean observerCalled = new AtomicBoolean();

        assertThatThrownBy(() -> template.invoke(metadata.identity().namespace(), metadata.identity().localName(), Map.of("payload", "hello"),
                view -> observerCalled.set(true)))
                .isInstanceOf(SkillException.class)
                .hasMessage("execution failed")
                .hasCause(executionFailure)
                .satisfies(error -> {
                    assertThat(((SkillException) error).getSessionId()).isEqualTo(rootId.get()).isNotBlank();
                    assertThat(error.getSuppressed()).containsExactly(originalDetail);
                });
        assertThat(observerCalled).isFalse();
        assertThat(executionFailure.getSuppressed()).containsExactly(originalDetail);
        verify(router).execute(any(), any(), any(), eq(null));
        verify(mapper).map(any());
    }

    @Test
    void wrapsSecurityContextLookupFailureWithSafeSkillExceptionAndCause() {
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        SecurityContextHolderStrategy strategy = mock(SecurityContextHolderStrategy.class);
        IllegalStateException failure = new IllegalStateException("security context unavailable");
        when(strategy.getContext()).thenThrow(failure);
        DefaultSkillTemplate template = new DefaultSkillTemplate(
                registry.manager(),
                router,
                new LoomspanSessionRunner(4, ai.loomspan.internal.core.TracePersistencePolicy.ALWAYS, fixedClock()),
                new ObjectMapper(),
                new SkillInputValidator(), new SkillRoleEvaluator(null, null), strategy);
        registry.register("default:invoice-parser", yamlSkillMetadata());

        assertThatThrownBy(() -> template.invoke("default", "invoice-parser", Map.of("payload", "hello")))
                .isInstanceOf(SkillException.class)
                .hasMessage("Skill 'default:invoice-parser' execution failed.")
                .hasCause(failure);
        verify(router, never()).execute(any(), any(), any(), any());
    }

    @Test
    void doesNotCatchError() {
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        DefaultSkillTemplate template = templateWithRegisteredSkill(router);
        AssertionError failure = new AssertionError("fatal");
        when(router.execute(any(), any(), any(), eq(null))).thenThrow(failure);

        assertThatThrownBy(() -> template.invoke("default", "invoice-parser", Map.of("payload", "hello")))
                .isSameAs(failure);
    }

    @Test
    void rejectsImplementationTargetIdsAsUnknownYamlSkills() {
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        DefaultSkillTemplate template = new DefaultSkillTemplate(
                registry.manager(),
                router,
                new LoomspanSessionRunner(4, ai.loomspan.internal.core.TracePersistencePolicy.ALWAYS, fixedClock()),
                new ObjectMapper(),
                new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);

        assertThatThrownBy(() -> template.invoke("default", "missing-skill", Map.of()))
                .isInstanceOf(SkillException.class)
                .hasMessageContaining("Unknown skill");
        assertThatThrownBy(() -> template.invoke("default", "java-skill", Map.of()))
                .isInstanceOf(SkillException.class)
                .hasMessageContaining("Unknown skill");
    }

    @Test
    void invalidRootReferencesKeepTheFacadeFailureBoundary() {
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        DefaultSkillTemplate template = new DefaultSkillTemplate(registry.manager(), router,
                new LoomspanSessionRunner(4, ai.loomspan.internal.core.TracePersistencePolicy.ALWAYS, fixedClock()),
                new ObjectMapper(), new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);
        var context = new StaticApplicationContext();
        var lifecycle = new FrameworkExecutionLifecycle(context, Duration.ofSeconds(2), Executors.newSingleThreadExecutor());
        var handoff = new DefaultSkillInvocationHandoff(template, lifecycle);
        try {
            for (String name : List.of("orders:lookup", "bean#javaSkill", "a".repeat(65))) {
                List<org.assertj.core.api.ThrowableAssert.ThrowingCallable> operations = List.of(
                        () -> template.validate("default", name, Map.of()),
                        () -> template.validate("default", name, (Object) Map.of()),
                        () -> template.invoke("default", name, Map.of()),
                        () -> template.invoke("default", name, (Object) Map.of()),
                        () -> template.invoke("default", name, Map.of(), view -> { throw new AssertionError("unexpected observer"); }),
                        () -> template.invoke("default", name, (Object) Map.of(), view -> { throw new AssertionError("unexpected observer"); }),
                        () -> handoff.handoff("default", name, Map.of()),
                        () -> handoff.handoff("default", name, (Object) Map.of()));
                operations.forEach(operation -> assertThatThrownBy(operation)
                        .isInstanceOf(SkillException.class).hasCauseInstanceOf(IllegalArgumentException.class));
            }
            verify(router, never()).execute(any(), any(), any(), any());
        } finally {
            lifecycle.destroy();
        }
    }

    @Test
    void rejectsCustomRegistryMetadataThatDoesNotMatchRequestedYamlName() {
        CapabilityMetadata otherSkill = yamlSkillMetadata();
        assertThatThrownBy(() -> new ai.loomspan.internal.skill.SkillGeneration("default", "candidate",
                Map.of("requested-skill", otherSkill), Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("capability key");
    }

    @Test
    void skillTemplateNullInputAndObserverLifecycle() {
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        DefaultSkillTemplate template = new DefaultSkillTemplate(
                registry.manager(),
                router,
                new LoomspanSessionRunner(4, ai.loomspan.internal.core.TracePersistencePolicy.ALWAYS, fixedClock()),
                new ObjectMapper(),
                new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);
        CapabilityMetadata yamlSkill = new CapabilityMetadata(
                "yaml:invoiceParser",
                "default:invoice-parser",
                "Invoice parser",
                SkillExecutionDescriptor.none(), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                noopInvoker(),
                SkillKind.JAVA,
                CapabilityToolDescriptor.generic("default:invoice-parser", "Invoice parser"),
                new SkillInputContractResolver().resolveJavaCapability("""
                        {"type":"object","properties":{"payload":{"type":"string"}},"required":["payload"],"additionalProperties":false}
                        """),
                null);
        registry.register("default:invoice-parser", yamlSkill);
        when(router.execute(eq(yamlSkill), eq(Map.of("payload", "hello")), any(), eq(null))).thenReturn("\"ok\"");

        assertThatThrownBy(() -> template.invoke("default", "invoice-parser", (Object) null))
                .isInstanceOf(SkillInputValidationException.class);
        assertThatThrownBy(() -> template.invoke("default", "invoice-parser", (Map<String, Object>) null))
                .isInstanceOf(SkillInputValidationException.class);

        AtomicReference<SkillExecutionView> observed = new AtomicReference<>();
        var result = template.invoke("default", "invoice-parser", Map.of("payload", "hello"), observed::set);

        assertThat(result.text()).isEqualTo("\"ok\"");
        assertThat(observed.get()).isNotNull();
        assertThat(result.sessionId()).isEqualTo(observed.get().sessionId());
        assertThat(observed.get().sessionId()).isNotBlank();
        assertThat(observed.get().events()).isNotNull();

        assertThatThrownBy(() -> template.invoke("default", "invoice-parser", Map.of(), observed::set))
                .isInstanceOf(SkillInputValidationException.class);
        verify(router, never()).execute(eq(yamlSkill), eq(Map.of()), any(), eq(null));
    }

    @Test
    void objectOverloadDelegatesThroughValidatedMapPath() {
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        DefaultSkillTemplate template = new DefaultSkillTemplate(
                registry.manager(),
                router,
                new LoomspanSessionRunner(4, ai.loomspan.internal.core.TracePersistencePolicy.ALWAYS, fixedClock()),
                new ObjectMapper(),
                new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);
        CapabilityMetadata yamlSkill = yamlSkillMetadata();
        registry.register("default:invoice-parser", yamlSkill);
        when(router.execute(eq(yamlSkill), eq(Map.of("payload", "hello")), any(), eq(null))).thenReturn("\"ok\"");

        var result = template.invoke("default", "invoice-parser", new InvoiceRequest("hello"));

        assertThat(result.text()).isEqualTo("\"ok\"");
        verify(router).execute(eq(yamlSkill), eq(Map.of("payload", "hello")), any(), eq(null));
    }

    @Test
    void observerExceptionPropagatesAfterExecutionCompletes() {
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        DefaultSkillTemplate template = new DefaultSkillTemplate(
                registry.manager(),
                router,
                new LoomspanSessionRunner(4, ai.loomspan.internal.core.TracePersistencePolicy.ALWAYS, fixedClock()),
                new ObjectMapper(),
                new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);
        CapabilityMetadata yamlSkill = yamlSkillMetadata();
        registry.register("default:invoice-parser", yamlSkill);
        when(router.execute(eq(yamlSkill), eq(Map.of("payload", "hello")), any(), eq(null))).thenReturn("\"ok\"");

        assertThatThrownBy(() -> template.invoke("default", "invoice-parser", Map.of("payload", "hello"), view -> {
            throw new IllegalStateException("observer failed");
        }))
                .isInstanceOf(SkillException.class)
                .hasCauseInstanceOf(IllegalStateException.class);
        verify(router).execute(eq(yamlSkill), eq(Map.of("payload", "hello")), any(), eq(null));
    }

    @Test
    void invalidInputDoesNotInvokeObserver() {
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        DefaultSkillTemplate template = new DefaultSkillTemplate(
                registry.manager(),
                router,
                new LoomspanSessionRunner(4, ai.loomspan.internal.core.TracePersistencePolicy.ALWAYS, fixedClock()),
                new ObjectMapper(),
                new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);
        CapabilityMetadata yamlSkill = yamlSkillMetadata();
        registry.register("default:invoice-parser", yamlSkill);
        AtomicBoolean observerCalled = new AtomicBoolean(false);

        assertThatThrownBy(() -> template.invoke("default", "invoice-parser", Map.of(), view -> observerCalled.set(true)))
                .isInstanceOf(SkillInputValidationException.class)
                .satisfies(error -> assertThat(((SkillInputValidationException) error).getFailureDiagnosis()).hasValueSatisfying(diagnosis -> {
                    assertThat(diagnosis.skillName()).isEqualTo("default:invoice-parser");
                    assertThat(diagnosis.stage()).isEqualTo(ai.loomspan.api.SkillContractStage.INPUT_SCHEMA);
                    assertThat(diagnosis.issues()).isNotEmpty();
                }));

        assertThat(observerCalled.get()).isFalse();
        verify(router, never()).execute(eq(yamlSkill), eq(Map.of()), any(), eq(null));
    }

    /** Retained actual public map-boundary fixtures; execution awaits full source restoration. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test void publicMapRejectsNonStringKeysAndNonJsonValuesBeforeAdmissionOrExecution() {
        TestCapabilityRegistry registry=new TestCapabilityRegistry();
        var router=mock(CapabilityExecutionRouter.class);
        var runner=mock(LoomspanSessionRunner.class);
        var contract=new SkillInputContractResolver().resolveJavaCapability("""
                {"type":"object","properties":{"value":{"type":"object","additionalProperties":{}}}}
                """);
        var capability=new CapabilityMetadata("java:keys","default:keys","keys",SkillExecutionDescriptor.none(),
                ai.loomspan.internal.security.SkillAccessPolicy.unrestricted(),input->{throw new AssertionError("must not execute");},
                SkillKind.JAVA,CapabilityToolDescriptor.generic("default:keys","keys"),contract,null);
        registry.register(capability.name(),capability);
        var template=new DefaultSkillTemplate(registry.manager(),router,runner,new ObjectMapper(),new SkillInputValidator(),new SkillRoleEvaluator(null,null),null);
        for(Object key:java.util.Arrays.asList(1,true,null)) {
            var collision=new LinkedHashMap<Object,Object>();collision.put(key,"numeric");collision.put("1","string");
            for(Map<String,Object> input:List.<Map<String,Object>>of((Map<String,Object>)(Map<?,?>)collision,Map.of("value",collision),Map.of("extra",List.of(Map.of("deep",collision))))) {
                assertThatThrownBy(()->template.validate(capability.identity().namespace(), capability.identity().localName(),input)).isInstanceOf(SkillInputValidationException.class);
                assertThatThrownBy(()->template.invoke(capability.identity().namespace(), capability.identity().localName(),input)).isInstanceOf(SkillInputValidationException.class);
                assertThat(collision).hasSize(2);assertThat(collision.get(key)).isEqualTo("numeric");assertThat(collision.get("1")).isEqualTo("string");
            }
        }
        var stream=new java.io.InputStream(){public int read(){throw new AssertionError("do not consume");}};
        var resource=new org.springframework.core.io.AbstractResource(){public String getDescription(){return "untouched";}public java.io.InputStream getInputStream(){throw new AssertionError("do not open");}};
        for(Object invalid:List.of(stream,resource,new byte[]{1},new Object(),Double.NaN,Float.POSITIVE_INFINITY)) {
            var input=Map.<String,Object>of("extra",List.of(Map.of("deep",invalid)));
            assertThatThrownBy(()->template.validate(capability.identity().namespace(), capability.identity().localName(),input)).isInstanceOf(SkillInputValidationException.class);
            assertThatThrownBy(()->template.invoke(capability.identity().namespace(), capability.identity().localName(),input)).isInstanceOf(SkillInputValidationException.class);
            assertThat(((Map<?,?>)((List<?>)input.get("extra")).getFirst()).get("deep")).isSameAs(invalid);
        }
        org.mockito.Mockito.verifyNoInteractions(router,runner);
    }

    @Test void publicMapPreservesPresentNullOptionalAbsenceAndExactValues() {
        TestCapabilityRegistry registry=new TestCapabilityRegistry();var router=mock(CapabilityExecutionRouter.class);
        var contract=new SkillInputContractResolver().resolveJavaCapability("""
                {"type":"object","required":["value"],"properties":{"value":{},"optional":{}},"additionalProperties":false}
                """);
        var capability=new CapabilityMetadata("java:json","default:json","json",SkillExecutionDescriptor.none(),
                ai.loomspan.internal.security.SkillAccessPolicy.unrestricted(),input->"unused",SkillKind.JAVA,
                CapabilityToolDescriptor.generic("default:json","json"),contract,null);
        registry.register(capability.name(),capability);
        var template=new DefaultSkillTemplate(registry.manager(),router,new LoomspanSessionRunner(4),new ObjectMapper(),new SkillInputValidator(),new SkillRoleEvaluator(null,null),null);
        when(router.execute(eq(capability),any(),any(),eq(null))).thenAnswer(call->{
            Map<String,Object> received=call.getArgument(1);assertThat(received).containsKey("value").doesNotContainKey("optional");return "ok";
        });
        var input=new LinkedHashMap<String,Object>();input.put("value",null);
        template.validate(capability.identity().namespace(), capability.identity().localName(),input);assertThat(template.invoke(capability.identity().namespace(), capability.identity().localName(),input).text()).isEqualTo("ok");assertThat(input).containsEntry("value",null).doesNotContainKey("optional");
        var exact=new java.math.BigDecimal("0.12345678901234567890123456789");input.put("value",Map.of("literal","ref://ordinary","number",exact));
        assertThat(template.invoke(capability.identity().namespace(), capability.identity().localName(),input).text()).isEqualTo("ok");assertThat(((Map<?,?>)input.get("value")).get("number")).isSameAs(exact);
        assertThatThrownBy(()->template.invoke(capability.identity().namespace(), capability.identity().localName(),Map.of())).isInstanceOf(SkillInputValidationException.class);
    }
    private CapabilityMetadata yamlSkillMetadata() {
        return new CapabilityMetadata(
                "yaml:invoiceParser",
                "default:invoice-parser",
                "Invoice parser",
                SkillExecutionDescriptor.none(), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                noopInvoker(),
                SkillKind.JAVA,
                CapabilityToolDescriptor.generic("default:invoice-parser", "Invoice parser"),
                new SkillInputContractResolver().resolveJavaCapability("""
                        {"type":"object","properties":{"payload":{"type":"string"}},"required":["payload"],"additionalProperties":false}
                        """),
                null);
    }

    private DefaultSkillTemplate templateWithRegisteredSkill(CapabilityExecutionRouter router) {
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register("default:invoice-parser", yamlSkillMetadata());
        return new DefaultSkillTemplate(
                registry.manager(),
                router,
                new LoomspanSessionRunner(4, ai.loomspan.internal.core.TracePersistencePolicy.ALWAYS, fixedClock()),
                new ObjectMapper(),
                new SkillInputValidator(), new SkillRoleEvaluator(null, null), null);
    }

    private record InvoiceRequest(String payload) {
    }

    private CapabilityInvoker noopInvoker() {
        return arguments -> "\"ok\"";
    }

    private Clock fixedClock() {
        return Clock.fixed(Instant.parse("2026-03-30T12:00:00Z"), ZoneOffset.UTC);
    }
}
