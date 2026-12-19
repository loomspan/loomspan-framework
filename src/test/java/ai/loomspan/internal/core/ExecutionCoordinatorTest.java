package ai.loomspan.internal.core;

import ai.loomspan.api.SkillKind;
import ai.loomspan.autoconfigure.AiDriver;
import ai.loomspan.internal.model.ModelInteractionFactory;
import ai.loomspan.internal.runtime.LoomspanMissionTimeoutException;
import ai.loomspan.internal.runtime.DefaultMissionExecutionEngine;
import ai.loomspan.internal.runtime.MissionExecutionEngine;
import ai.loomspan.internal.runtime.planning.DefaultPlanningService;
import ai.loomspan.internal.runtime.planning.PlanningService;
import ai.loomspan.internal.runtime.state.DefaultExecutionStateService;
import ai.loomspan.internal.runtime.state.ExecutionStateService;
import ai.loomspan.internal.runtime.tool.DefaultCapabilityInvoker;
import ai.loomspan.internal.runtime.tool.DefaultToolSurfaceService;
import ai.loomspan.internal.runtime.tool.CapabilityBindingFactory;
import ai.loomspan.internal.runtime.tool.ToolSurfaceService;
import ai.loomspan.internal.security.AccessGuard;
import ai.loomspan.internal.security.DefaultAccessGuard;
import ai.loomspan.internal.skill.EffectiveSkillExecutionConfiguration;
import ai.loomspan.internal.skill.SkillVisibilityResolver;
import ai.loomspan.internal.skill.YamlSkillDefinition;
import ai.loomspan.internal.skill.YamlSkillManifest;
import ai.loomspan.internal.vfs.RefResolver;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.lang.Nullable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

class ExecutionCoordinatorTest {

    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-03-15T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void nestedChildPreservesNullContextThroughValidationExecutionAndCanonicalTrace()
    {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("serviceHistory", null);
        context.put("referenceEvidence", List.of());
        context.put("equipment", "pump");
        Map<String, Object> input = Map.of("context", context, "requiredInput", "compare");
        var childInput = new java.util.concurrent.atomic.AtomicReference<Map<String, Object>>();
        ExecutionCoordinator coordinator = nullInputCoordinator(
                (session, definition, objective, missionInput, model, tools, planning, authentication) -> {
                    if (definition.identity().toString().equals("default:parent-skill"))
                        return String.valueOf(tools.getFirst().invoke(input, null));
                    childInput.set(missionInput);
                    return "compared";
                });
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("null-child", "default:parent-skill", 3, null, TracePersistencePolicy.ALWAYS);

        assertThat(coordinator.execute("default:parent-skill", "Compare equipment", session, null)).isEqualTo("compared");
        assertThat(childInput.get()).isEqualTo(input);
        TraceRecord parent = missionOpened(session, "default:parent-skill");
        TraceRecord child = missionOpened(session, "default:compare-options");
        assertThat(child.parentFrameId()).isNotNull();
        assertThat(child.parentFrameId()).isNotEqualTo(child.frameId());
        assertThat(parent.parentFrameId()).isNull();
        assertThat(child.data().path("missionInput")).isEqualTo(new tools.jackson.databind.ObjectMapper().valueToTree(input));
        assertThat(child.data().path("missionInput").path("context").has("serviceHistory")).isTrue();
        assertThat(child.data().path("missionInput").path("context").path("serviceHistory").isNull()).isTrue();
        assertThat(readTraceRecords(session)).extracting(TraceRecord::recordType).doesNotContain(TraceRecordType.ERROR_RECORDED);
    }

    @Test
    @SuppressWarnings("unchecked")
    void nullBearingMapAndListSnapshotsRemainImmutableAndIsolatedFromExecutionInputMutation()
    {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("note", "inspection");
        item.put("value", 7);
        List<Object> items = new ArrayList<>();
        items.add(null);
        items.add(item);
        items.add(null);
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("serviceHistory", null);
        context.put("referenceEvidence", items);
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("context", context);
        input.put("requiredInput", "original");
        var expected = new tools.jackson.databind.ObjectMapper().valueToTree(input);
        var captured = new java.util.concurrent.atomic.AtomicReference<Map<String, Object>>();
        ExecutionCoordinator coordinator = nullInputCoordinator(
                (session, definition, objective, missionInput, model, tools, planning, authentication) -> {
                    assertThat(missionInput).isSameAs(input);
                    Map<String, Object> snapshot = (Map<String, Object>) ExecutionBindingScope.requireCurrent()
                            .branch().leaf().orElseThrow().parameters().get("missionInput");
                    captured.set(snapshot);
                    Map<String, Object> capturedContext = (Map<String, Object>) snapshot.get("context");
                    List<Object> capturedItems = (List<Object>) capturedContext.get("referenceEvidence");
                    assertThatThrownBy(() -> snapshot.put("extra", true)).isInstanceOf(UnsupportedOperationException.class);
                    assertThatThrownBy(() -> capturedContext.put("extra", true)).isInstanceOf(UnsupportedOperationException.class);
                    assertThatThrownBy(() -> capturedItems.add("extra")).isInstanceOf(UnsupportedOperationException.class);
                    assertThatThrownBy(() -> ((Map<String, Object>) capturedItems.get(1)).put("extra", true))
                            .isInstanceOf(UnsupportedOperationException.class);
                    item.put("value", 99);
                    items.removeFirst();
                    context.put("serviceHistory", "later");
                    input.put("requiredInput", "later");
                    return "executed";
                });
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("null-snapshot", "default:compare-options", 3, null, TracePersistencePolicy.ALWAYS);

        assertThat(coordinator.execute("default:compare-options", "Compare equipment", input, session, null)).isEqualTo("executed");
        assertThat((tools.jackson.databind.JsonNode) new tools.jackson.databind.ObjectMapper().valueToTree(captured.get())).isEqualTo(expected);
        assertThat(missionOpened(session, "default:compare-options").data().path("missionInput")).isEqualTo(expected);
    }

    @Test
    void nestedChildRequiredNullStillFailsNormalValidationBeforeSkillExecution()
    {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("context", Map.of());
        input.put("requiredInput", null);
        var childExecuted = new java.util.concurrent.atomic.AtomicBoolean();
        ExecutionCoordinator coordinator = nullInputCoordinator(
                (session, definition, objective, missionInput, model, tools, planning, authentication) -> {
                    if (definition.identity().toString().equals("default:parent-skill"))
                        return String.valueOf(tools.getFirst().invoke(input, null));
                    childExecuted.set(true);
                    return "unexpected";
                });
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("null-validation", "default:parent-skill", 3, null, TracePersistencePolicy.ALWAYS);

        Throwable failure = catchThrowable(() -> coordinator.execute("default:parent-skill", "Compare equipment", session, null));
        assertThat(failure).isInstanceOf(ai.loomspan.api.SkillInputValidationException.class);
        assertThat(((ai.loomspan.api.SkillInputValidationException) failure).getIssues())
                .anySatisfy(issue -> {
                    assertThat(issue.path()).isEqualTo("/requiredInput");
                    assertThat(issue.code()).isEqualTo("type");
                });
        assertThat(childExecuted).isFalse();
        assertThat(readTraceRecords(session)).filteredOn(record -> record.recordType() == TraceRecordType.ERROR_RECORDED)
                .isNotEmpty();
    }

    private static TraceRecord missionOpened(LoomspanSession session, String skillName)
    {
        return readTraceRecords(session).stream()
                .filter(record -> record.recordType() == TraceRecordType.FRAME_OPENED)
                .filter(record -> record.frameType() == TraceFrameType.ROOT_MISSION)
                .filter(record -> skillName.equals(record.route())).findFirst().orElseThrow();
    }

    private static ExecutionCoordinator nullInputCoordinator(MissionExecutionEngine engine)
    {
        var configuration = new EffectiveSkillExecutionConfiguration("gpt-5", "test-connection", AiDriver.OPENAI, "openai/gpt-5", "medium");
        YamlSkillManifest childManifest = manifest("default:compare-options", List.of());
        childManifest.setInputSchema(ai.loomspan.internal.serialization.LoomspanJacksonCodecs.defaults().schemaTree().readTree("""
                {"type":"object","required":["requiredInput"],"properties":{
                  "context":{"type":"object","properties":{"referenceEvidence":{"type":"array","items":{"type":"object"}}}},
                  "requiredInput":{"type":"string"}}}
                """));
        var parentDefinition = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest("default:parent-skill", List.of("default:compare-options")), configuration);
        var childDefinition = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), childManifest, configuration);
        var catalog = new StubYamlSkillCatalog(parentDefinition, childDefinition);
        var registry = new TestCapabilityRegistry();
        var resolver = new ai.loomspan.internal.runtime.input.SkillInputContractResolver();
        for (YamlSkillDefinition definition : List.of(parentDefinition, childDefinition))
        {
            String name = definition.identity().toString();
            registry.register(name, new CapabilityMetadata("yaml:" + name, name, name,
                    SkillExecutionDescriptor.from(configuration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                    arguments -> { throw new AssertionError("YAML must enter its mission engine"); }, SkillKind.YAML,
                    CapabilityToolDescriptor.generic(name, name), resolver.resolveYamlCapability(definition), null));
        }
        return coordinator(catalog, registry,
                (name, session, authentication) -> name.equals("default:parent-skill") ? List.of(registry.getCapability("default:compare-options")) : List.of(),
                new RecordingModelInteractionFactory(new FakeCoordinatorChatClient(null, "unused", null, false)),
                (value, session) -> value, null, engine);
    }

    @Test
    void failedMissionFrameOpenReleasesRetiredGeneration()
    {
        CapabilityMetadata javaSkill = new CapabilityMetadata(
                "java:lookup", "default:direct-lookup", "Java lookup", SkillExecutionDescriptor.none(),
                ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "unused", SkillKind.JAVA,
                CapabilityToolDescriptor.generic("default:direct-lookup", "Java lookup"), null);
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(javaSkill.name(), javaSkill);
        var generations = registry.manager();
        var retired = new java.util.concurrent.CopyOnWriteArrayList<String>();
        generations.onGenerationRetired(retired::add);
        var captured = generations.capture(SkillIdentity.parse(javaSkill.name()));
        var lifecycle = new FrameworkExecutionLifecycle(new StaticApplicationContext(),
                Duration.ofSeconds(1), Executors.newSingleThreadExecutor());
        var root = lifecycle.admitRoot(captured.lease());
        var session = ai.loomspan.internal.core.TestLoomspanSessions.create("failed-frame", "default:direct-lookup", 3);
        session.attachAdmittedRoot(root);
        assertThat(root.claimExecution()).isTrue();
        ai.loomspan.testkit.TestSkillGenerations.activate(generations, ai.loomspan.testkit.TestSkillGenerations.empty());
        assertThat(retired).isEmpty();

        ExecutionStateService state = new DefaultExecutionStateService(FIXED_CLOCK)
        {
            @Override
            public ExecutionFrame openMissionFrame(LoomspanSession session, String route,
                    Map<String, Object> parameters)
            {
                throw new IllegalStateException("frame-open-failed");
            }
        };
        ExecutionCoordinator coordinator = coordinator(new StubYamlSkillCatalog(), registry,
                (currentSkillName, sessionState, authentication) -> List.of(),
                (definition, mode) -> { throw new AssertionError("Java must not create a model interaction"); },
                (value, currentSession) -> value, null, state, fixedPlanningService(state),
                (currentSession, definition, objective, missionInput, model, tools, planning, authentication) -> {
                    throw new AssertionError("Java must not enter a model execution engine");
                }, null);

        try
        {
            assertThatThrownBy(() -> coordinator.execute("default:direct-lookup", "lookup", session, null))
                    .isInstanceOf(IllegalStateException.class).hasMessage("frame-open-failed");
            root.completeExecution();
            assertThat(retired).containsExactly(captured.snapshot().entryGeneration().id());
        }
        finally { lifecycle.destroy(); }
    }

    @Test
    void executesJavaOnTheDirectWorkerWithResolvedInputAndNoModelAttempt()
    {
        var resolved = new ByteArrayResource(new byte[] {1, 2, 3});
        var handlerAuthentication = new java.util.concurrent.atomic.AtomicReference<String>();
        var handlerInput = new java.util.concurrent.atomic.AtomicReference<Map<String, Object>>();
        CapabilityMetadata javaSkill = new CapabilityMetadata(
                "java:lookup", "default:direct-lookup", "Java lookup", SkillExecutionDescriptor.none(),
                ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of("JAVA_USER")),
                arguments -> {
                    handlerAuthentication.set(org.springframework.security.core.context.SecurityContextHolder
                            .getContext().getAuthentication().getName());
                    handlerInput.set(arguments);
                    return "resolved";
                }, SkillKind.JAVA,
                CapabilityToolDescriptor.generic("default:direct-lookup", "Java lookup"), null);
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(javaSkill.name(), javaSkill);
        ExecutionStateService state = fixedStateService();
        ExecutionCoordinator coordinator = coordinator(
                new StubYamlSkillCatalog(), registry,
                (currentSkillName, sessionState, authentication) -> List.of(),
                (definition, mode) -> { throw new AssertionError("Java must not create a model interaction"); },
                (value, session) -> "ref://attachment".equals(value) ? resolved : value,
                null, state, fixedPlanningService(state),
                (session, definition, objective, missionInput, model, tools, planning, authentication) -> {
                    throw new AssertionError("Java must not enter a model execution engine");
                }, null);
        var caller = UsernamePasswordAuthenticationToken.authenticated(
                "java-caller", "unused", AuthorityUtils.createAuthorityList("ROLE_JAVA_USER"));
        LoomspanSession session = TestLoomspanSessions.withId(
                "session-java", "default:direct-lookup", 2, null, TracePersistencePolicy.ALWAYS);

        assertThat(coordinator.execute(
                "default:direct-lookup", "Resolve the attachment", Map.of("attachment", "ref://attachment"), session, caller))
                .isEqualTo("resolved");
        assertThat(handlerAuthentication).hasValue("java-caller");
        assertThat(handlerInput.get()).containsEntry("attachment", resolved);
        assertThat(readTraceRecords(session)).extracting(TraceRecord::recordType)
                .contains(TraceRecordType.FRAME_OPENED, TraceRecordType.FRAME_CLOSED, TraceRecordType.TRACE_COMPLETED)
                .doesNotContain(TraceRecordType.MODEL_REQUEST_SENT, TraceRecordType.MODEL_RESPONSE_RECEIVED);
    }

    @Test
    void deniesRestrictedRootSkillBeforePlanningOrModelExecution() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        YamlSkillManifest manifest = plannedManifest("default:root-visible-skill", List.of("default:allowed-visible-skill"));
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest,
                executionConfiguration));

        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of("ROOT")),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        CapabilityMetadata childMetadata = new CapabilityMetadata(
                "yaml:child",
                "default:allowed-visible-skill",
                "child",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "child", SkillKind.JAVA,
                CapabilityToolDescriptor.generic("default:allowed-visible-skill", "child"), null);

        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);
        registry.register(childMetadata.name(), childMetadata);

        FakeCoordinatorChatClient chatClient = new FakeCoordinatorChatClient(
                new ExecutionPlan(
                        "plan-root-rbac",
                        "default:root-visible-skill",
                        Instant.parse("2026-03-15T12:00:00Z"),
                        List.of(toolTask("task-1", "Use allowedVisibleSkill", "default:allowed-visible-skill"))),
                "unused",
                "{\"value\":\"hello\"}");

        ExecutionCoordinator coordinator = coordinator(
                catalog,
                registry,
                (currentSkillName, sessionState, authentication) -> List.of(childMetadata),
                new RecordingModelInteractionFactory(chatClient),
                (value, session) -> value,
                null,
                true);

        LoomspanSession mismatched = ai.loomspan.internal.core.TestLoomspanSessions.create("session-mismatch", "default:another-entry", 3);
        assertThatThrownBy(() -> coordinator.execute("default:root-visible-skill", "Say hello", mismatched, null))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("current captured source");
        assertThat(ExecutionBindingScope.current()).isEmpty();

        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:root-visible-skill", 3);

        assertThatThrownBy(() -> coordinator.execute("default:root-visible-skill", "Say hello", session, null))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("default:root-visible-skill");
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot())).isEmpty();
        assertThat(session.getJournalSnapshot()).isEmpty();
        assertThat(chatClient.systemMessagesSeen).isEmpty();
        assertThat(ExecutionBindingScope.current()).isEmpty();
    }

    @Test
    void usesCapturedSessionAuthenticationWithoutMutatingIt() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        YamlSkillManifest manifest = plannedManifest("default:root-visible-skill", List.of("default:allowed-visible-skill"));
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest,
                executionConfiguration));

        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of("ROOT")),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        CapabilityMetadata childMetadata = new CapabilityMetadata(
                "yaml:child",
                "default:allowed-visible-skill",
                "child",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "child", SkillKind.JAVA,
                CapabilityToolDescriptor.generic("default:allowed-visible-skill", "child"), null);

        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);
        registry.register(childMetadata.name(), childMetadata);

        FakeCoordinatorChatClient chatClient = new FakeCoordinatorChatClient(
                new ExecutionPlan(
                        "plan-root-rbac",
                        "default:root-visible-skill",
                        Instant.parse("2026-03-15T12:00:00Z"),
                        List.of(toolTask("task-1", "Use allowedVisibleSkill", "default:allowed-visible-skill"))),
                "unused",
                "{\"value\":\"hello\"}");

        ExecutionCoordinator coordinator = coordinator(
                catalog,
                registry,
                (currentSkillName, sessionState, authentication) -> List.of(childMetadata),
                new RecordingModelInteractionFactory(chatClient),
                (value, session) -> value,
                null,
                true);

        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:root-visible-skill", 3);
        session.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                "user",
                "pw",
                AuthorityUtils.createAuthorityList("ROLE_ROOT")));

        var capturedAuthentication = session.getAuthentication().orElseThrow();
        assertThat(coordinator.execute("default:root-visible-skill", "Say hello", session, null)).isEqualTo("unused");
        assertThat(session.getAuthentication()).containsSame(capturedAuthentication);
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot())).isPresent();
        assertThat(chatClient.systemMessagesSeen).isNotEmpty();
        assertThat(ExecutionBindingScope.current()).isEmpty();
    }

    @Test
    void usesValidatedYamlExecutionConfigAndUpdatesPlanThroughToolInvocation() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        YamlSkillManifest manifest = plannedManifest("default:root-visible-skill", List.of("default:allowed-visible-skill"));
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest,
                executionConfiguration));

        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        CapabilityMetadata childMetadata = new CapabilityMetadata(
                "yaml:child",
                "default:allowed-visible-skill",
                "child",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "child:" + arguments.get("value"), SkillKind.JAVA,
                CapabilityToolDescriptor.generic("default:allowed-visible-skill", "child"), null);

        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);
        registry.register(childMetadata.name(), childMetadata);

        FakeCoordinatorChatClient chatClient = new FakeCoordinatorChatClient(
                new ExecutionPlan(
                        "plan-1",
                        "default:root-visible-skill",
                        Instant.parse("2026-03-15T12:00:00Z"),
                        List.of(toolTask("task-1", "Use allowedVisibleSkill", "default:allowed-visible-skill"))),
                "mission complete",
                "{\"value\":\"ref://artifacts/input.txt\"}");
        RecordingModelInteractionFactory factory = new RecordingModelInteractionFactory(chatClient);
        SkillVisibilityResolver visibilityResolver = (currentSkillName, sessionState, authentication) -> List.of(childMetadata);
        RefResolver refResolver = (value, session) -> value instanceof String text && text.startsWith("ref://")
                ? "resolved-content"
                : value;
        ExecutionCoordinator coordinator = coordinator(
                catalog,
                registry,
                visibilityResolver,
                factory,
                refResolver,
                null,
                true);

        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:root-visible-skill", 3);
        String response = coordinator.execute(
                "default:root-visible-skill",
                "Say hello",
                session,
                UsernamePasswordAuthenticationToken.authenticated(
                        "user",
                        "pw",
                        AuthorityUtils.createAuthorityList("ROLE_ALLOWED")));

        assertThat(response).isEqualTo("mission complete");
        assertThat(factory.lastDefinition).isEqualTo(catalog.getSkill("default:root-visible-skill"));
        assertThat(factory.lastDefinition.executionConfiguration()).isEqualTo(executionConfiguration);
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot())).isPresent();
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot()).orElseThrow().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.COMPLETED);
        assertThat(session.getJournalSnapshot()).filteredOn(entry -> entry.type() != JournalEntryType.SKILL_STARTED && entry.type() != JournalEntryType.SKILL_FINISHED).extracting(JournalEntry::type)
                .contains(JournalEntryType.PLAN_CREATED, JournalEntryType.PLAN_UPDATED, JournalEntryType.TOOL_CALL, JournalEntryType.TOOL_RESULT);
        assertThat(session.getJournalSnapshot()).filteredOn(entry -> entry.type() != JournalEntryType.SKILL_STARTED && entry.type() != JournalEntryType.SKILL_FINISHED).extracting(JournalEntry::type)
                .containsSubsequence(
                        JournalEntryType.PLAN_CREATED,
                        JournalEntryType.TOOL_CALL,
                        JournalEntryType.PLAN_UPDATED,
                        JournalEntryType.TOOL_RESULT);
        assertThat(chatClient.toolNamesSeen).containsExactly("default:allowed-visible-skill");
        assertThat(chatClient.toolNamesByCall).containsExactly(List.of(), List.of("default:allowed-visible-skill"));
        assertThat(chatClient.systemMessagesSeen).hasSize(2);
        assertThat(chatClient.systemMessagesSeen.get(1)).contains(
                java.util.Optional.ofNullable(session.getExecutionPlanSnapshot()).orElseThrow().planId(),
                "VALID",
                "task-1",
                "Use allowedVisibleSkill");
        assertThat(chatClient.systemMessagesSeen.get(1)).doesNotContain("plan-1");
        assertThat(chatClient.lastToolResult).isEqualTo("child:resolved-content");
        assertThat(session.getJournalSnapshot().stream()
                .filter(entry -> entry.type() == JournalEntryType.TOOL_CALL)
                .findFirst()
                .orElseThrow()
                .payload()
                .get("details")
                .get("arguments"))
                .isEqualTo(new tools.jackson.databind.ObjectMapper().valueToTree(Map.of("value", "ref://artifacts/input.txt")));
        assertThat(ExecutionBindingScope.current()).isEmpty();
    }

    @Test
    void skipsPlanningPromptWhenSkillDisablesPlanningMode() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        YamlSkillManifest manifest = manifest("default:root-visible-skill", List.of("default:allowed-visible-skill"));
        manifest.setPlanningMode(false);
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest,
                executionConfiguration));

        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        CapabilityMetadata childMetadata = new CapabilityMetadata(
                "yaml:child",
                "default:allowed-visible-skill",
                "child",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "child:" + arguments.get("value"), SkillKind.JAVA,
                CapabilityToolDescriptor.generic("default:allowed-visible-skill", "child"), null);

        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);
        registry.register(childMetadata.name(), childMetadata);

        FakeCoordinatorChatClient chatClient = new FakeCoordinatorChatClient(
                new ExecutionPlan(
                        "unused-plan",
                        "default:root-visible-skill",
                        Instant.parse("2026-03-15T12:00:00Z"),
                        List.of(toolTask("task-1", "Use allowedVisibleSkill", "default:allowed-visible-skill"))),
                "mission complete",
                "{\"value\":\"hello\"}",
                false);
        RecordingModelInteractionFactory factory = new RecordingModelInteractionFactory(chatClient);

        ExecutionCoordinator coordinator = coordinator(
                catalog,
                registry,
                (currentSkillName, sessionState, authentication) -> List.of(childMetadata),
                factory,
                (value, session) -> value,
                null,
                true);

        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:root-visible-skill", 3);
        String response = coordinator.execute("default:root-visible-skill", "Say hello", session, null);

        assertThat(response).isEqualTo("mission complete");
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot())).isEmpty();
        assertThat(session.getJournalSnapshot()).filteredOn(entry -> entry.type() != JournalEntryType.SKILL_STARTED && entry.type() != JournalEntryType.SKILL_FINISHED).extracting(JournalEntry::type)
                .containsExactly(JournalEntryType.UNPLANNED_TOOL_EXECUTION, JournalEntryType.TOOL_RESULT);
        assertThat(chatClient.systemMessagesSeen).containsExactly("Execute the mission using only the visible YAML tools when needed.");
        assertThat(chatClient.toolNamesByCall).containsExactly(List.of("default:allowed-visible-skill"));
    }

    @Test
    void usesStepExecutionChatClientWhenStepLoopEngineIsSelected() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        YamlSkillManifest manifest = manifest("default:root-visible-skill", List.of());
        manifest.setPlanningMode(true);
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest,
                executionConfiguration));
        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);

        FakeCoordinatorChatClient defaultChatClient = new FakeCoordinatorChatClient(null, "unused", null, false);
        FakeCoordinatorChatClient stepChatClient = new FakeCoordinatorChatClient(null, "unused", null, false);
        RecordingModelInteractionFactory factory = new RecordingModelInteractionFactory(defaultChatClient, stepChatClient);
        ExecutionStateService stateService = fixedStateService();
        MissionExecutionEngine defaultEngine = (session, definition, objective, missionInput, chatClient, visibleTools, planningEnabled, authentication) -> {
            throw new AssertionError("Default engine should not be selected");
        };
        MissionExecutionEngine stepEngine = (session, definition, objective, missionInput, chatClient, visibleTools, planningEnabled, authentication) -> {
            assertThat(chatClient).isSameAs(stepChatClient);
            return "step loop complete";
        };

        ExecutionCoordinator coordinator = new GenerationBoundCoordinator(registry.generation(catalog),
                factory,
                new DefaultToolSurfaceService((currentSkillName, sessionState, authentication) -> List.of()),
                (session, definition, capabilities, authentication) -> List.of(),
                defaultEngine,
                stepEngine,
                stateService,
                new DefaultAccessGuard(),
                (value, session) -> value,
                new ai.loomspan.internal.security.ScopedAuthentication(null),
                new ai.loomspan.internal.runtime.MissionWorkExecutor(stateService, java.time.Duration.ofSeconds(5), java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor(), new ai.loomspan.internal.runtime.usage.NoOpSessionUsageService()));

        String response = coordinator.execute("default:root-visible-skill", "Say hello", ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:root-visible-skill", 3), null);

        assertThat(response).isEqualTo("step loop complete");
        assertThat(factory.stepExecutionRequested).isTrue();
    }

    @Test
    void doesNotSelectStepLoopWhenPlanningModeIsNotExplicitlyEnabled() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        YamlSkillManifest manifest = manifest("default:root-visible-skill", List.of());
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest,
                executionConfiguration));
        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);

        FakeCoordinatorChatClient defaultChatClient = new FakeCoordinatorChatClient(null, "unused", null, false);
        FakeCoordinatorChatClient stepChatClient = new FakeCoordinatorChatClient(null, "unused", null, false);
        RecordingModelInteractionFactory factory = new RecordingModelInteractionFactory(defaultChatClient, stepChatClient);
        ExecutionStateService stateService = fixedStateService();
        MissionExecutionEngine defaultEngine = (session, definition, objective, missionInput, chatClient, visibleTools, planningEnabled, authentication) -> {
            assertThat(chatClient).isSameAs(defaultChatClient);
            return "one shot complete";
        };
        MissionExecutionEngine stepEngine = (session, definition, objective, missionInput, chatClient, visibleTools, planningEnabled, authentication) -> {
            throw new AssertionError("Step loop should not be selected without explicit planning_mode: true");
        };

        ExecutionCoordinator coordinator = new GenerationBoundCoordinator(registry.generation(catalog),
                factory,
                new DefaultToolSurfaceService((currentSkillName, sessionState, authentication) -> List.of()),
                (session, definition, capabilities, authentication) -> List.of(),
                defaultEngine,
                stepEngine,
                stateService,
                new DefaultAccessGuard(),
                (value, session) -> value,
                new ai.loomspan.internal.security.ScopedAuthentication(null),
                new ai.loomspan.internal.runtime.MissionWorkExecutor(stateService, java.time.Duration.ofSeconds(5), java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor(), new ai.loomspan.internal.runtime.usage.NoOpSessionUsageService()));

        String response = coordinator.execute("default:root-visible-skill", "Say hello", ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:root-visible-skill", 3), null);

        assertThat(response).isEqualTo("one shot complete");
        assertThat(factory.stepExecutionRequested).isFalse();
    }

    @Test
    void clearsInheritedEvidenceBeforeNestedSkillExecution() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        YamlSkillManifest manifest = manifest("default:root-visible-skill", List.of());
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest,
                executionConfiguration), new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]),
                manifest("default:top-entry", List.of("default:root-visible-skill")), executionConfiguration));
        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);
        registry.register("default:top-entry", new CapabilityMetadata("yaml:parent", "default:top-entry", "parent",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.unrestricted(),
                input -> "unused", SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:top-entry", "parent"), null));

        ExecutionStateService stateService = fixedStateService();
        MissionExecutionEngine assertingEngine = (session, definition, objective, missionInput, chatClient, visibleTools, planningEnabled, authentication) -> {
            assertThat(ExecutionBindingScope.requireCurrent().requireMission().successfulDirectSkills()).isEmpty();
            return "nested complete";
        };
        ExecutionCoordinator coordinator = coordinator(
                catalog,
                registry,
                (currentSkillName, sessionState, authentication) -> List.of(),
                new RecordingModelInteractionFactory(new FakeCoordinatorChatClient(null, "unused", null, false)),
                (value, session) -> value,
                null,
                stateService,
                fixedPlanningService(stateService),
                assertingEngine,
                null);

        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-nested", "default:top-entry", 3);
        MissionContext parent = new MissionContext(session, "default:top-entry", "parent-frame", null);
        PhysicalBranchContext branch = new PhysicalBranchContext(session);
        String response = ExecutionBindingScope.supplyWith(ai.loomspan.testkit.TestSkillGenerations.binding(session, parent, branch,
                registry.generation(catalog)), () -> {
            ExecutionFrame parentFrame = stateService.openMissionFrame(session, "default:top-entry", Map.of("objective", "default:parent"));
            stateService.recordSuccessfulSkill("default:invoice-parser", "task-1", false);
            try {
                return coordinator.execute("default:root-visible-skill", "child objective", session, null);
            }
            finally {
                stateService.closeMissionFrame(session, parentFrame);
            }
        });

        assertThat(response).isEqualTo("nested complete");
        assertThat(session.entrySkill()).isEqualTo("default:top-entry");
        assertThat(parent.successfulDirectSkills()).containsExactly("default:invoice-parser");
    }

    @Test
    void failsFastWhenStepLoopFactoryDoesNotImplementStepExecutionClientCreation() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        YamlSkillManifest manifest = manifest("default:root-visible-skill", List.of());
        manifest.setPlanningMode(true);
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest,
                executionConfiguration));
        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);

        ModelInteractionFactory factory = new ModelInteractionFactory() {
            @Override
            public ai.loomspan.internal.model.ModelInteraction create(YamlSkillDefinition definition,
                    ai.loomspan.internal.model.ModelInteractionMode mode) {
                throw new UnsupportedOperationException("step execution unavailable");
            }
        };

        ExecutionCoordinator coordinator = new GenerationBoundCoordinator(registry.generation(catalog),
                factory,
                new DefaultToolSurfaceService((currentSkillName, sessionState, authentication) -> List.of()),
                (session, definition, capabilities, authentication) -> List.of(),
                (session, definition, objective, missionInput, chatClient, visibleTools, planningEnabled, authentication) -> "unused",
                (session, definition, objective, missionInput, chatClient, visibleTools, planningEnabled, authentication) -> "unused",
                fixedStateService(),
                new DefaultAccessGuard(),
                (value, session) -> value,
                new ai.loomspan.internal.security.ScopedAuthentication(null),
                new ai.loomspan.internal.runtime.MissionWorkExecutor(fixedStateService(), java.time.Duration.ofSeconds(5), java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor(), new ai.loomspan.internal.runtime.usage.NoOpSessionUsageService()));

        assertThatThrownBy(() -> coordinator.execute("default:root-visible-skill", "Say hello", ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:root-visible-skill", 3), null))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("step execution unavailable");
    }

    @Test
    void marksTopLevelTraceErroredWhenMissionExecutionThrows() throws Exception {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest("default:root-visible-skill", List.of()),
                executionConfiguration));
        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);

        MissionExecutionEngine failingMissionExecutionEngine = (session, definition, objective, missionInput, chatClient, visibleTools, planningEnabled, authentication) -> {
            throw new IllegalStateException("boom");
        };
        ExecutionCoordinator coordinator = coordinator(
                catalog,
                registry,
                (currentSkillName, sessionState, authentication) -> List.of(),
                new RecordingModelInteractionFactory(new FakeCoordinatorChatClient(null, "unused", null)),
                (value, session) -> value,
                null,
                failingMissionExecutionEngine);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-top-level-failure", "default:root-visible-skill", 3);

        assertThatThrownBy(() -> coordinator.execute("default:root-visible-skill", "Say hello", session, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("boom");

        assertThat(session.getExecutionTrace().errored()).isTrue();
        assertThat(session.getExecutionTrace().completed()).isTrue();
        java.nio.file.Path tracePath = session.getExecutionTrace().tracePath();
        try {
            assertThat(tracePath).isNotNull();
            assertThat(java.nio.file.Files.exists(tracePath)).isTrue();
        }
        finally {
            if (tracePath != null) {
                java.nio.file.Files.deleteIfExists(tracePath);
            }
        }
    }

    @Test
    void recordsTopLevelMissionFrameClosureStatusInTrace() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest("default:root-visible-skill", List.of()),
                executionConfiguration));
        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);

        ExecutionCoordinator coordinator = coordinator(
                catalog,
                registry,
                (currentSkillName, sessionState, authentication) -> List.of(),
                new RecordingModelInteractionFactory(new FakeCoordinatorChatClient(null, "mission complete", null, false)),
                (value, session) -> value,
                null);

        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:root-visible-skill", 3, null, TracePersistencePolicy.ALWAYS);
        String response = coordinator.execute("default:root-visible-skill", "Say hello", session, null);

        assertThat(response).isEqualTo("mission complete");
        TraceRecord rootFrameClosed = readTraceRecords(session).stream()
                .filter(record -> record.recordType() == TraceRecordType.FRAME_CLOSED)
                .filter(record -> record.frameType() == TraceFrameType.ROOT_MISSION)
                .findFirst()
                .orElseThrow();

        assertThat(rootFrameClosed.metadata()).containsEntry("status", "completed");
    }

    @Test
    void preservesInvalidDeclaredAttachmentInputInCanonicalMissionFrame() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                attachmentManifest("default:root-visible-skill"),
                executionConfiguration));
        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);

        ExecutionCoordinator coordinator = coordinator(
                catalog,
                registry,
                (currentSkillName, sessionState, authentication) -> List.of(),
                new RecordingModelInteractionFactory(new FakeCoordinatorChatClient(null, "unused", null, false)),
                (value, session) -> value,
                null);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-attachment-redaction", "default:root-visible-skill", 3);

        assertThatThrownBy(() -> coordinator.execute(
                "default:root-visible-skill",
                "Parse image",
                Map.of("image", "data:image/jpeg;base64,SECRET_IMAGE_BYTES"),
                session,
                null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("/image");

        TraceRecord rootFrameOpened = readTraceRecords(session).stream()
                .filter(record -> record.recordType() == TraceRecordType.FRAME_OPENED)
                .filter(record -> record.frameType() == TraceFrameType.ROOT_MISSION)
                .findFirst()
                .orElseThrow();
        assertThat(String.valueOf(rootFrameOpened.data()))
                .contains("SECRET_IMAGE_BYTES")
                .contains("data:image/jpeg")
                .doesNotContain("\"source\":\"redacted\"");
    }

    @Test
    void recordsAttachmentMapsNullsUnnamedResourcesAndDistinctJsonPointersWithoutChangingInput() {
        var mapper = ai.loomspan.internal.serialization.LoomspanJacksonCodecs.defaults().schemaTree();
        String leaf = "{\"type\":[\"string\",\"null\"],\"x-loomspan-attachment\":{\"media_type\":\"image\",\"allowed_content_types\":[\"image/jpeg\"]}}";
        var schema = mapper.readTree("""
                {"type":"object","required":["image"],"additionalProperties":false,"properties":{
                  "image":LEAF,"a.b":LEAF,"a":{"type":"object","properties":{"b":LEAF}},
                  "files[0]":LEAF,"files":{"type":"array","items":LEAF},
                  "a/b~c":LEAF,"":{"type":"string","x-loomspan-attachment":{"media_type":"image","allowed_content_types":["image/jpeg"]}},
                  "map":{"type":"object","properties":{"count":{"type":"integer"}},"additionalProperties":LEAF},
                  "nestedMap":{"type":"object","additionalProperties":{"type":"object","additionalProperties":LEAF}}
                }}
                """.replace("LEAF", leaf));
        var unnamed = new ByteArrayResource(new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, 1});
        var named = new ByteArrayResource(new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, 2}) {
            @Override public String getFilename() { return "ticket.jpg"; }
        };
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("image", null);
        input.put("a.b", "ref://literal.jpg"); input.put("a", Map.of("b", named));
        input.put("files[0]", unnamed); input.put("files", java.util.Arrays.asList(null, "ref://array.jpg"));
        input.put("a/b~c", named); input.put("", unnamed);
        var map = new LinkedHashMap<String, Object>(); map.put("count", 4); map.put("x/y~z", unnamed); map.put("nil", null);
        input.put("map", map); input.put("nestedMap", Map.of("group", Map.of("item", "ref://nested.jpg")));
        var rendered = new java.util.concurrent.atomic.AtomicReference<ai.loomspan.internal.runtime.attachment.RenderedMissionInput>();
        var coordinator = attachmentCoordinator(schema, (session, definition, objective, missionInput, model, tools, planning, authentication) -> {
            rendered.set(new ai.loomspan.internal.runtime.attachment.DefaultMissionInputMaterializer((value, current) -> named)
                    .materialize(session, definition, objective, missionInput));
            return "materialized";
        });
        var session = TestLoomspanSessions.create("coordinator-attachment-pointers", "default:root-visible-skill", 3, null, TracePersistencePolicy.ALWAYS);
        assertThat(coordinator.execute("default:root-visible-skill", "inspect", input, session, null)).isEqualTo("materialized");
        assertThat(input.get("a.b")).isEqualTo("ref://literal.jpg");
        assertThat(((Map<?, ?>) input.get("a")).get("b")).isSameAs(named);
        assertThat(map).containsEntry("count", 4).containsEntry("nil", null);
        var recorded = missionOpened(session, "default:root-visible-skill").data().path("missionInput");
        assertThat(recorded.path("image").isNull()).isTrue();
        assertThat(recorded.path("files").get(0).isNull()).isTrue();
        assertThat(recorded.path("map").path("nil").isNull()).isTrue();
        assertThat(recorded.path("map").path("count").asInt()).isEqualTo(4);
        assertThat(recorded.path("a.b").path("fieldPath").asText()).isEqualTo("/a.b");
        assertThat(recorded.path("a").path("b").path("fieldPath").asText()).isEqualTo("/a/b");
        assertThat(recorded.path("files[0]").path("fieldPath").asText()).isEqualTo("/files[0]");
        assertThat(recorded.path("files").get(1).path("fieldPath").asText()).isEqualTo("/files/1");
        assertThat(recorded.path("a/b~c").path("fieldPath").asText()).isEqualTo("/a~1b~0c");
        assertThat(recorded.path("").path("fieldPath").asText()).isEqualTo("/");
        assertThat(recorded.path("map").path("x/y~z").path("fieldPath").asText()).isEqualTo("/map/x~1y~0z");
        assertThat(recorded.path("nestedMap").path("group").path("item").path("fieldPath").asText()).isEqualTo("/nestedMap/group/item");
        assertThat(recorded.path("files[0]").path("source").asText()).isEqualTo("resource");
        assertThat(recorded.path("files[0]").path("name").isNull()).isTrue();
        assertThat(recorded.path("a.b").path("source").asText()).isEqualTo("ref://literal.jpg");
        assertThat(recorded.toString()).doesNotContain("ByteArrayResource", "base64", "sha256");
        assertThat(rendered.get().attachments()).extracting(ai.loomspan.internal.runtime.attachment.LoomspanAttachment::fieldPath)
                .containsExactly("/a.b", "/a/b", "/files[0]", "/files/1", "/a~1b~0c", "/", "/map/x~1y~0z", "/nestedMap/group/item");
        assertThat(rendered.get().traceSafeInput()).containsEntry("image", null);
        assertThat(rendered.get().attachments().get(2).resource()).isSameAs(unnamed);
    }

    @Test
    void nullableAttachmentRecordingPreservesPresenceWhileProhibitedNullAndMissingRequiredStillFail() {
        for (boolean nullable : List.of(false, true)) {
            var schema = ai.loomspan.internal.serialization.LoomspanJacksonCodecs.defaults().schemaTree().readTree("""
                    {"type":"object","required":["image"],"additionalProperties":false,"properties":{
                    "image":{"type":TYPE,"x-loomspan-attachment":{"media_type":"image","allowed_content_types":["image/jpeg"]}}}}
                    """.replace("TYPE", nullable ? "[\"string\",\"null\"]" : "\"string\""));
            var rendered = new java.util.concurrent.atomic.AtomicReference<ai.loomspan.internal.runtime.attachment.RenderedMissionInput>();
            var coordinator = attachmentCoordinator(schema, (session, definition, objective, missionInput, model, tools, planning, authentication) -> {
                rendered.set(new ai.loomspan.internal.runtime.attachment.DefaultMissionInputMaterializer((value, current) -> {
                    throw new AssertionError("null/missing must not resolve a resource");
                }).materialize(session, definition, objective, missionInput));
                return "materialized";
            });
            var session = TestLoomspanSessions.create("coordinator-null-" + nullable, "default:root-visible-skill", 3, null, TracePersistencePolicy.ALWAYS);
            var input = new LinkedHashMap<String, Object>(); input.put("image", null);
            if (nullable) {
                assertThat(coordinator.execute("default:root-visible-skill", "inspect", input, session, null)).isEqualTo("materialized");
                assertThat(rendered.get().attachments()).isEmpty();
                assertThat(rendered.get().traceSafeInput()).containsEntry("image", null);
            } else assertThatThrownBy(() -> coordinator.execute("default:root-visible-skill", "inspect", input, session, null))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("/image");
            assertThat(missionOpened(session, "default:root-visible-skill").data().path("missionInput").path("image").isNull()).isTrue();
            assertThat(readTraceRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.FRAME_METADATA_RECORDED);
            var absent = TestLoomspanSessions.create("coordinator-missing-" + nullable, "default:root-visible-skill", 3, null, TracePersistencePolicy.ALWAYS);
            assertThatThrownBy(() -> coordinator.execute("default:root-visible-skill", "inspect", Map.of(), absent, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    private static ExecutionCoordinator attachmentCoordinator(tools.jackson.databind.JsonNode schema, MissionExecutionEngine engine) {
        var configuration = new EffectiveSkillExecutionConfiguration("gpt-5", "test-connection", AiDriver.OPENAI, "openai/gpt-5", "medium");
        var manifest = attachmentManifest("default:root-visible-skill"); manifest.setInputSchema(schema);
        var definition = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, configuration);
        var catalog = new StubYamlSkillCatalog(definition);
        var registry = new TestCapabilityRegistry();
        registry.register("default:root-visible-skill", new CapabilityMetadata("yaml:root", "default:root-visible-skill", "root",
                SkillExecutionDescriptor.from(configuration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> { throw new AssertionError("YAML must enter mission engine"); }, SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                new ai.loomspan.internal.runtime.input.SkillInputContractResolver().resolveYamlCapability(definition), null));
        return coordinator(catalog, registry, (name, session, authentication) -> List.of(),
                new RecordingModelInteractionFactory(new FakeCoordinatorChatClient(null, "unused", null, false)),
                (value, session) -> value, null, engine);
    }

    @Test
    void preservesMissionFailureWhenCleanupAlsoFails() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest("default:root-visible-skill", List.of()),
                executionConfiguration));
        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);

        ExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK) {
            @Override
            public void closeFrame(LoomspanSession session, ExecutionFrame frame, Map<String, Object> metadata) {
                throw new IllegalStateException("cleanup-close");
            }

            @Override
            public void finalizeTrace(LoomspanSession session, TraceCompletion completion) {
                throw new IllegalStateException("cleanup-finalize");
            }
        };
        MissionExecutionEngine failingMissionExecutionEngine = (session, definition, objective, missionInput, chatClient, visibleTools, planningEnabled, authentication) -> {
            throw new IllegalStateException("mission-failed");
        };
        ExecutionCoordinator coordinator = coordinator(
                catalog,
                registry,
                (currentSkillName, sessionState, authentication) -> List.of(),
                new RecordingModelInteractionFactory(new FakeCoordinatorChatClient(null, "unused", null)),
                (value, session) -> value,
                null,
                stateService,
                fixedPlanningService(stateService),
                failingMissionExecutionEngine,
                null);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:root-visible-skill", 3);

        Throwable thrown = catchThrowable(() ->
                coordinator.execute("default:root-visible-skill", "Say hello", session, null));

        assertThat(thrown)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("mission-failed");
        assertThat(thrown.getSuppressed())
                .hasSize(1);
        assertThat(thrown.getSuppressed()[0])
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cleanup-close");
        assertThat(thrown.getSuppressed()[0].getSuppressed())
                .hasSize(1);
        assertThat(thrown.getSuppressed()[0].getSuppressed()[0])
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cleanup-finalize");
        assertThat(readTraceRecords(session)).extracting(TraceRecord::recordType)
                .contains(TraceRecordType.ERROR_RECORDED);
    }

    @Test
    void clearsStalePlanBeforeStartingPlanningDisabledMission() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        YamlSkillManifest manifest = manifest("default:root-visible-skill", List.of("default:allowed-visible-skill"));
        manifest.setPlanningMode(false);
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest,
                executionConfiguration));

        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        CapabilityMetadata childMetadata = new CapabilityMetadata(
                "yaml:child",
                "default:allowed-visible-skill",
                "child",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "child:" + arguments.get("value"), SkillKind.JAVA,
                CapabilityToolDescriptor.generic("default:allowed-visible-skill", "child"), null);

        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);
        registry.register(childMetadata.name(), childMetadata);

        FakeCoordinatorChatClient chatClient = new FakeCoordinatorChatClient(
                new ExecutionPlan(
                        "unused-plan",
                        "default:root-visible-skill",
                        Instant.parse("2026-03-15T12:00:00Z"),
                        List.of(toolTask("task-1", "Use allowedVisibleSkill", "default:allowed-visible-skill"))),
                "mission complete",
                "{\"value\":\"hello\"}",
                false);

        ExecutionCoordinator coordinator = coordinator(
                catalog,
                registry,
                (currentSkillName, sessionState, authentication) -> List.of(childMetadata),
                new RecordingModelInteractionFactory(chatClient),
                (value, session) -> value,
                null,
                true);

        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:root-visible-skill", 3);
        session.replaceRetainedRootState(new ExecutionPlan(
                "stale-plan",
                "default:old-skill",
                Instant.parse("2026-03-14T12:00:00Z"),
                List.of(new PlanTask("old-task", "Old work", PlanTaskStatus.IN_PROGRESS, "stale note"))), null, null);

        String response = coordinator.execute("default:root-visible-skill", "Say hello", session, null);

        assertThat(response).isEqualTo("mission complete");
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot())).isEmpty();
        assertThat(chatClient.systemMessagesSeen).containsExactly("Execute the mission using only the visible YAML tools when needed.");
        assertThat(chatClient.systemMessagesSeen).noneMatch(message -> message.contains("stale-plan"));
    }

    @Test
    void marksMatchingTaskFailedAndJournalsErrorWhenToolInvocationFails() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        YamlSkillManifest manifest = plannedManifest("default:root-visible-skill", List.of("default:allowed-visible-skill"));
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest,
                executionConfiguration));

        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        CapabilityMetadata childMetadata = new CapabilityMetadata(
                "yaml:child",
                "default:allowed-visible-skill",
                "child",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                args -> {
                    throw new IllegalStateException("tool exploded");
                }, SkillKind.JAVA,
                CapabilityToolDescriptor.generic("default:allowed-visible-skill", "child"), null);

        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);
        registry.register(childMetadata.name(), childMetadata);

        FakeCoordinatorChatClient chatClient = new FakeCoordinatorChatClient(
                new ExecutionPlan(
                        "plan-2",
                        "default:root-visible-skill",
                        Instant.parse("2026-03-15T12:00:00Z"),
                        List.of(toolTask("task-1", "Use allowedVisibleSkill", "default:allowed-visible-skill"))),
                "unused",
                "{\"value\":\"ref://artifacts/input.txt\"}");
        RecordingModelInteractionFactory factory = new RecordingModelInteractionFactory(chatClient);
        SkillVisibilityResolver visibilityResolver = (currentSkillName, sessionState, authentication) -> List.of(childMetadata);
        RefResolver refResolver = (value, session) -> value instanceof String text && text.startsWith("ref://")
                ? "resolved-content"
                : value;
        ExecutionCoordinator coordinator = coordinator(
                catalog,
                registry,
                visibilityResolver,
                factory,
                refResolver,
                null,
                true);

        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:root-visible-skill", 3);

        assertThatThrownBy(() -> coordinator.execute("default:root-visible-skill", "Say hello", session, null))
                .isInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("tool exploded");
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot())).isPresent();
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot()).orElseThrow().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.FAILED);
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot()).orElseThrow().status()).isEqualTo(PlanStatus.STALE);
        assertThat(session.getJournalSnapshot()).filteredOn(entry -> entry.type() != JournalEntryType.SKILL_STARTED && entry.type() != JournalEntryType.SKILL_FINISHED).extracting(JournalEntry::type)
                .contains(JournalEntryType.PLAN_CREATED, JournalEntryType.PLAN_UPDATED, JournalEntryType.TOOL_CALL, JournalEntryType.ERROR);
    }

    @Test
    void routesYamlSkillsBackThroughCoordinatorAndRestoresParentPlan() {
        EffectiveSkillExecutionConfiguration rootExecutionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        EffectiveSkillExecutionConfiguration childExecutionConfiguration = new EffectiveSkillExecutionConfiguration(
                "claude-sonnet",
                "test-connection", AiDriver.ANTHROPIC,
                "anthropic/claude-sonnet-4",
                "medium");
        YamlSkillManifest rootManifest = plannedManifest("default:root-visible-skill", List.of("default:child-llm-skill"));
        YamlSkillManifest childManifest = plannedManifest("default:child-llm-skill", List.of("default:mars-analyzer"));
        rootManifest.setPrompt("PARENT_PROMPT_SENTINEL");
        childManifest.setPrompt("CHILD_PROMPT_SENTINEL");
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(
                new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), rootManifest,
                        rootExecutionConfiguration),
                new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), childManifest,
                        childExecutionConfiguration));

        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(rootExecutionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        CapabilityMetadata childMetadata = new CapabilityMetadata(
                "yaml:child-llm",
                "default:child-llm-skill",
                "child llm",
                SkillExecutionDescriptor.from(childExecutionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> {
                    throw new UnsupportedOperationException("should route through coordinator");
                },
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:child-llm-skill", "child llm"),
                null);
        CapabilityMetadata marsAnalyzerMetadata = new CapabilityMetadata(
                "yaml:mars-analyzer",
                "default:mars-analyzer",
                "mars analyzer",
                SkillExecutionDescriptor.from(childExecutionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "analysis:" + arguments.get("topic"), SkillKind.JAVA,
                CapabilityToolDescriptor.generic("default:mars-analyzer", "mars analyzer"), null);

        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);
        registry.register(childMetadata.name(), childMetadata);
        registry.register(marsAnalyzerMetadata.name(), marsAnalyzerMetadata);

        FakeCoordinatorChatClient rootChatClient = new FakeCoordinatorChatClient(
                new ExecutionPlan(
                        "plan-root",
                        "default:root-visible-skill",
                        Instant.parse("2026-03-15T12:00:00Z"),
                        List.of(toolTask("task-1", "Use childLlmSkill", "default:child-llm-skill"))),
                "root mission complete",
                "{\"topic\":\"ref://artifacts/topic.txt\"}");
        FakeCoordinatorChatClient childChatClient = new FakeCoordinatorChatClient(
                new ExecutionPlan(
                        "plan-child",
                        "default:child-llm-skill",
                        Instant.parse("2026-03-15T12:01:00Z"),
                        List.of(toolTask("child-task-1", "Use marsAnalyzer", "default:mars-analyzer"))),
                "child mission complete",
                "{\"topic\":\"mars\"}");
        MultiClientModelInteractionFactory factory = new MultiClientModelInteractionFactory(
                java.util.Map.of(
                        rootExecutionConfiguration.frameworkModel(), rootChatClient,
                        childExecutionConfiguration.frameworkModel(), childChatClient));
        SkillVisibilityResolver visibilityResolver = (currentSkillName, sessionState, authentication) ->
                "default:root-visible-skill".equals(currentSkillName)
                        ? List.of(childMetadata)
                        : "default:child-llm-skill".equals(currentSkillName) ? List.of(marsAnalyzerMetadata) : List.of();
        RefResolver refResolver = (value, session) -> value instanceof String text && text.startsWith("ref://")
                ? "resolved-content"
                : value;

        ExecutionCoordinator rootCoordinator = coordinator(
                catalog,
                registry,
                visibilityResolver,
                factory,
                refResolver,
                null,
                true);
        ExecutionCoordinator coordinator = coordinator(
                catalog,
                registry,
                visibilityResolver,
                factory,
                refResolver,
                rootCoordinator,
                true);

        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:root-visible-skill", 4);
        String response = coordinator.execute("default:root-visible-skill", "Say hello", session, null);

        assertThat(response).isEqualTo("root mission complete");
        assertThat(factory.seenDefinitions).containsExactly(
                catalog.getSkill("default:root-visible-skill"),
                catalog.getSkill("default:child-llm-skill"));
        assertThat(factory.seenDefinitions).extracting(YamlSkillDefinition::executionConfiguration)
                .containsExactly(rootExecutionConfiguration, childExecutionConfiguration);
        assertThat(rootChatClient.lastToolResult).isEqualTo("child mission complete");
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot())).isPresent();
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot()).orElseThrow().planId()).isNotBlank().isNotEqualTo("plan-root");
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot()).orElseThrow().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.COMPLETED);
        assertThat(session.getJournalSnapshot()).filteredOn(entry -> entry.type() != JournalEntryType.SKILL_STARTED && entry.type() != JournalEntryType.SKILL_FINISHED).extracting(JournalEntry::type)
                .containsSubsequence(
                        JournalEntryType.PLAN_CREATED,
                        JournalEntryType.TOOL_CALL,
                        JournalEntryType.PLAN_UPDATED,
                        JournalEntryType.TOOL_RESULT);
        assertThat(childChatClient.userMessagesSeen).hasSize(2);
        assertThat(childChatClient.userMessagesSeen.get(1))
                .contains("ref://")
                .doesNotContain("resolved-content");
        assertThat(rootChatClient.systemMessagesSeen).isNotEmpty();
        assertThat(rootChatClient.systemMessagesSeen).allSatisfy(systemPrompt -> assertThat(systemPrompt)
                .contains("PARENT_PROMPT_SENTINEL")
                .doesNotContain("CHILD_PROMPT_SENTINEL"));
        assertThat(childChatClient.systemMessagesSeen).isNotEmpty();
        assertThat(childChatClient.systemMessagesSeen).allSatisfy(systemPrompt -> assertThat(systemPrompt)
                .contains("CHILD_PROMPT_SENTINEL")
                .doesNotContain("PARENT_PROMPT_SENTINEL"));
        assertThat(ExecutionBindingScope.current()).isEmpty();
    }

    @Test
    void deniesRestrictedToolInvocationAtExecutionTimeWhenAuthenticationLacksRole() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        YamlSkillManifest manifest = plannedManifest("default:root-visible-skill", List.of("default:allowed-visible-skill"));
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest,
                executionConfiguration));

        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        CapabilityMetadata childMetadata = new CapabilityMetadata(
                "yaml:child",
                "default:allowed-visible-skill",
                "child",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of("ALLOWED")),
                arguments -> "child:" + arguments.get("value"), SkillKind.JAVA,
                CapabilityToolDescriptor.generic("default:allowed-visible-skill", "child"), null);

        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);
        registry.register(childMetadata.name(), childMetadata);

        FakeCoordinatorChatClient chatClient = new FakeCoordinatorChatClient(
                new ExecutionPlan(
                        "plan-rbac",
                        "default:root-visible-skill",
                        Instant.parse("2026-03-15T12:00:00Z"),
                        List.of(toolTask("task-1", "Use allowedVisibleSkill", "default:allowed-visible-skill"))),
                "unused",
                "{\"value\":\"hello\"}");

        ExecutionCoordinator coordinator = coordinator(
                catalog,
                registry,
                (currentSkillName, sessionState, authentication) -> List.of(childMetadata),
                new RecordingModelInteractionFactory(chatClient),
                (value, session) -> value,
                null,
                true);

        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:root-visible-skill", 3);

        assertThatThrownBy(() -> coordinator.execute("default:root-visible-skill", "Say hello", session, null))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class)
                .hasMessageContaining("Access denied");
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot())).isPresent();
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot()).orElseThrow().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.FAILED);
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot()).orElseThrow().status()).isEqualTo(PlanStatus.STALE);
    }

    @Test
    void propagatesExplicitAuthenticationToDescendantsWithoutMutatingSession() {
        EffectiveSkillExecutionConfiguration rootExecutionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        EffectiveSkillExecutionConfiguration childExecutionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5-mini",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5-mini",
                "low");
        YamlSkillManifest rootManifest = plannedManifest("default:root-visible-skill", List.of("default:child-llm-skill"));
        YamlSkillManifest childManifest = plannedManifest("default:child-llm-skill", List.of("default:mars-analyzer"));
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(
                new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), rootManifest,
                        rootExecutionConfiguration),
                new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), childManifest,
                        childExecutionConfiguration));

        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(rootExecutionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        CapabilityMetadata childMetadata = new CapabilityMetadata(
                "yaml:child-llm",
                "default:child-llm-skill",
                "child llm",
                SkillExecutionDescriptor.from(childExecutionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of("ALLOWED")),
                arguments -> {
                    throw new UnsupportedOperationException("should route through coordinator");
                },
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:child-llm-skill", "child llm"),
                null);
        CapabilityMetadata marsAnalyzerMetadata = new CapabilityMetadata(
                "yaml:mars-analyzer",
                "default:mars-analyzer",
                "mars analyzer",
                SkillExecutionDescriptor.from(childExecutionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of("ALLOWED")),
                arguments -> "analysis:" + arguments.get("topic"), SkillKind.JAVA,
                CapabilityToolDescriptor.generic("default:mars-analyzer", "mars analyzer"), null);

        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);
        registry.register(childMetadata.name(), childMetadata);
        registry.register(marsAnalyzerMetadata.name(), marsAnalyzerMetadata);

        FakeCoordinatorChatClient rootChatClient = new FakeCoordinatorChatClient(
                new ExecutionPlan(
                        "plan-root",
                        "default:root-visible-skill",
                        Instant.parse("2026-03-15T12:00:00Z"),
                        List.of(toolTask("task-1", "Use childLlmSkill", "default:child-llm-skill"))),
                "root mission complete",
                "{\"topic\":\"mars\"}");
        FakeCoordinatorChatClient childChatClient = new FakeCoordinatorChatClient(
                new ExecutionPlan(
                        "plan-child",
                        "default:child-llm-skill",
                        Instant.parse("2026-03-15T12:01:00Z"),
                        List.of(toolTask("child-task-1", "Use marsAnalyzer", "default:mars-analyzer"))),
                "child mission complete",
                "{\"topic\":\"mars\"}");
        MultiClientModelInteractionFactory factory = new MultiClientModelInteractionFactory(
                java.util.Map.of(
                        rootExecutionConfiguration.frameworkModel(), rootChatClient,
                        childExecutionConfiguration.frameworkModel(), childChatClient));
        SkillVisibilityResolver visibilityResolver = (currentSkillName, sessionState, authentication) ->
                "default:root-visible-skill".equals(currentSkillName)
                        ? List.of(childMetadata)
                        : "default:child-llm-skill".equals(currentSkillName) ? List.of(marsAnalyzerMetadata) : List.of();

        ExecutionStateService stateService = fixedStateService();
        PlanningService planningService = fixedPlanningService(stateService);
        ToolSurfaceService toolSurfaceService = new DefaultToolSurfaceService(visibilityResolver);
        ExecutionCoordinator[] coordinatorHolder = new ExecutionCoordinator[1];
        CapabilityBindingFactory toolCallbackFactory = new DefaultCapabilityInvoker(
                new CapabilityExecutionRouter(
                        coordinatorProvider(() -> coordinatorHolder[0]),
                        new DefaultAccessGuard()),
                planningService,
                stateService);
        MissionExecutionEngine missionExecutionEngine = missionExecutionEngine(planningService, stateService);
        coordinatorHolder[0] = new GenerationBoundCoordinator(registry.generation(catalog),
                factory,
                toolSurfaceService,
                toolCallbackFactory,
                missionExecutionEngine,
                missionExecutionEngine,
                stateService,
                new DefaultAccessGuard(),
                (value, session) -> value,
                new ai.loomspan.internal.security.ScopedAuthentication(null),
                new ai.loomspan.internal.runtime.MissionWorkExecutor(stateService, java.time.Duration.ofSeconds(5), java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor(), new ai.loomspan.internal.runtime.usage.NoOpSessionUsageService()));
        ExecutionCoordinator coordinator = coordinatorHolder[0];

        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:root-visible-skill", 4);
        String response = coordinator.execute(
                "default:root-visible-skill",
                "Say hello",
                session,
                UsernamePasswordAuthenticationToken.authenticated(
                        "user",
                        "pw",
                        AuthorityUtils.createAuthorityList("ROLE_ALLOWED")));

        assertThat(response).isEqualTo("root mission complete");
        assertThat(rootChatClient.lastToolResult).isEqualTo("child mission complete");
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot())).isPresent();
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot()).orElseThrow().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.COMPLETED);
        assertThat(session.getAuthentication()).isEmpty();
    }

    @Test
    void closesMissionFramesWhenMissionExecutionTimesOut() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        YamlSkillManifest manifest = manifest("default:root-visible-skill", List.of());
        manifest.setPlanningMode(false);
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest,
                executionConfiguration));

        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);

        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            ExecutionStateService stateService = fixedStateService();
            PlanningService planningService = fixedPlanningService(stateService);
            MissionExecutionEngine missionExecutionEngine = new DefaultMissionExecutionEngine(
                planningService,
                stateService,
                new ai.loomspan.internal.runtime.MissionWorkExecutor(stateService, Duration.ofMillis(25), missionExecutor, new ai.loomspan.internal.runtime.usage.NoOpSessionUsageService()), new ai.loomspan.internal.runtime.attachment.DefaultMissionInputMaterializer(new ai.loomspan.internal.vfs.DefaultRefResolver(new ai.loomspan.internal.vfs.SessionLocalVirtualFileSystem(java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "loomspan-test-vfs")))));
            ExecutionCoordinator coordinator = coordinator(
                    catalog,
                    registry,
                    (currentSkillName, sessionState, authentication) -> List.of(),
                    (ignored, mode) -> new BlockingCoordinatorChatClient(),
                    (value, session) -> value,
                    null,
                    stateService,
                    planningService,
                    missionExecutionEngine,
                    null);

            LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-timeout", "default:root-visible-skill", 3);

            assertThatThrownBy(() -> coordinator.execute("default:root-visible-skill", "Wait forever", session, null))
                    .isInstanceOf(LoomspanMissionTimeoutException.class)
                    .hasMessageContaining("session-timeout")
                    .hasMessageContaining("default:root-visible-skill");
            assertThat(ExecutionBindingScope.current()).isEmpty();
            assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot())).isEmpty();

            List<TraceRecord> traceRecords = new ArrayList<>();
            session.readTraceRecords(traceRecords::add);
            TraceRecord completion = traceRecords.getLast();
            assertThat(completion.recordType()).isEqualTo(TraceRecordType.TRACE_COMPLETED);
            assertThat(completion.metadata()).containsEntry("outcome", TraceOutcome.ABORTED.name());
            String terminalFailureId = (String) completion.metadata().get("terminalFailureId");
            assertThat(terminalFailureId).isNotBlank();
            assertThat(traceRecords.stream()
                    .filter(record -> record.recordType() == TraceRecordType.ERROR_RECORDED)
                    .map(record -> record.metadata().get("failureId")))
                    .contains(terminalFailureId);
        }
    }

    @Test
    void preservesFrameworkShutdownPrimaryWhenCutoffCancelsDirectMission() throws Exception {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        YamlSkillManifest manifest = manifest("default:root-visible-skill", List.of());
        manifest.setPlanningMode(false);
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]), manifest, executionConfiguration));
        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root", "default:root-visible-skill", "root",
                SkillExecutionDescriptor.from(executionConfiguration),
                ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root", SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"), null);
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);

        var context = new StaticApplicationContext();
        var started = new CountDownLatch(1);
        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor();
             ExecutorService callerExecutor = Executors.newSingleThreadExecutor()) {
            FrameworkExecutionLifecycle frameworkLifecycle = new FrameworkExecutionLifecycle(
                    context, Duration.ofMillis(25), missionExecutor);
            FrameworkExecutionLifecycle.AdmittedRoot admittedRoot = frameworkLifecycle.admitRoot();
            ExecutionStateService stateService = fixedStateService();
            PlanningService planningService = fixedPlanningService(stateService);
            MissionExecutionEngine missionExecutionEngine = new DefaultMissionExecutionEngine(
                    planningService, stateService,
                    new ai.loomspan.internal.runtime.MissionWorkExecutor(
                            stateService, Duration.ofSeconds(5), missionExecutor,
                            new ai.loomspan.internal.runtime.usage.NoOpSessionUsageService()), new ai.loomspan.internal.runtime.attachment.DefaultMissionInputMaterializer(new ai.loomspan.internal.vfs.DefaultRefResolver(new ai.loomspan.internal.vfs.SessionLocalVirtualFileSystem(java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "loomspan-test-vfs")))));
            ExecutionCoordinator coordinator = coordinator(
                    catalog, registry,
                    (currentSkillName, sessionState, authentication) -> List.of(),
                    (ignored, mode) -> request -> {
                        started.countDown();
                        try {
                            new CountDownLatch(1).await();
                            throw new AssertionError("Blocking model unexpectedly resumed");
                        }
                        catch (InterruptedException ex) {
                            throw new IllegalStateException("Blocking model interrupted", ex);
                        }
                    },
                    (value, session) -> value, null, stateService, planningService,
                    missionExecutionEngine, null);
            LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-framework-cutoff", "default:root-visible-skill", 3);
            session.attachAdmittedRoot(admittedRoot);

            var invocation = callerExecutor.submit(
                    () -> coordinator.execute("default:root-visible-skill", "Wait for cutoff", session, null));
            assertThat(started.await(1, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            frameworkLifecycle.closeAdmission();
            frameworkLifecycle.stop();

            Throwable invocationFailure = catchThrowable(invocation::get);
            assertThat(invocationFailure).isInstanceOf(ExecutionException.class);
            Throwable frameworkFailure = invocationFailure.getCause();
            assertThat(frameworkFailure).isInstanceOf(FrameworkShutdownException.class);
            assertThat(frameworkFailure.getSuppressed()).isEmpty();
            List<TraceRecord> records = readTraceRecords(session);
            TraceRecord closedRoot = records.stream()
                    .filter(record -> record.recordType() == TraceRecordType.FRAME_CLOSED)
                    .filter(record -> record.frameType() == TraceFrameType.ROOT_MISSION)
                    .findFirst()
                    .orElseThrow();
            assertThat(closedRoot.metadata()).containsEntry("status", "aborted");
            assertThat(records.getLast().recordType()).isEqualTo(TraceRecordType.TRACE_COMPLETED);
            assertThat(records.getLast().metadata()).containsEntry("outcome", TraceOutcome.ABORTED.name());
            admittedRoot.close();
            frameworkLifecycle.destroy();
        }
    }

    @Test
    void usesJavaSkillToolSchemaInsteadOfGenericMapSchema() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        String methodSchema = "{\"type\":\"object\",\"properties\":{\"value\":{\"type\":\"string\"}}}";
        CapabilityMetadata childMetadata = new CapabilityMetadata(
                "yaml:child",
                "default:allowed-visible-skill",
                "child",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "child:" + arguments.get("value"), SkillKind.JAVA,
                new CapabilityToolDescriptor("default:allowed-visible-skill", "child", methodSchema, null), null);

        ExecutionStateService stateService = fixedStateService();
        PlanningService planningService = fixedPlanningService(stateService);
        ai.loomspan.internal.runtime.tool.BoundCapability callback = toolCallbackFactory((value, session) -> value, null, stateService, planningService)
                .bind(
                        ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:root-visible-skill", 2),
                        new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest("default:root-visible-skill", List.of()), executionConfiguration),
                        List.of(childMetadata),
                        null)
                .getFirst();

        assertThat(callback.inputSchema()).isEqualTo(methodSchema);
    }

    @Test
    void journalsUnplannedExecutionWithoutMutatingAmbiguousTasks() {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        YamlSkillManifest manifest = plannedManifest("default:root-visible-skill", List.of("default:allowed-visible-skill"));
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest,
                executionConfiguration));

        CapabilityMetadata rootMetadata = new CapabilityMetadata(
                "yaml:root",
                "default:root-visible-skill",
                "root",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "root",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:root-visible-skill", "root"),
                null);
        CapabilityMetadata childMetadata = new CapabilityMetadata(
                "yaml:child",
                "default:allowed-visible-skill",
                "child",
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "child:" + arguments.get("value"), SkillKind.JAVA,
                CapabilityToolDescriptor.generic("default:allowed-visible-skill", "child"), null);

        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        registry.register(rootMetadata.name(), rootMetadata);
        registry.register(childMetadata.name(), childMetadata);

        FakeCoordinatorChatClient chatClient = new FakeCoordinatorChatClient(
                new ExecutionPlan(
                        "plan-3",
                        "default:root-visible-skill",
                        Instant.parse("2026-03-15T12:00:00Z"),
                        List.of(
                                toolTask("task-1", "Use allowedVisibleSkill for source A", "default:allowed-visible-skill"),
                                toolTask("task-2", "Use allowedVisibleSkill for source B", "default:allowed-visible-skill"))),
                "mission complete",
                "{\"value\":\"hello\"}");

        ExecutionCoordinator coordinator = coordinator(
                catalog,
                registry,
                (currentSkillName, sessionState, authentication) -> List.of(childMetadata),
                new RecordingModelInteractionFactory(chatClient),
                (value, session) -> value,
                null,
                true);

        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:root-visible-skill", 3);
        String response = coordinator.execute("default:root-visible-skill", "Say hello", session, null);

        assertThat(response).isEqualTo("mission complete");
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot())).isPresent();
        assertThat(java.util.Optional.ofNullable(session.getExecutionPlanSnapshot()).orElseThrow().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.PENDING, PlanTaskStatus.PENDING);
        assertThat(session.getJournalSnapshot()).filteredOn(entry -> entry.type() != JournalEntryType.SKILL_STARTED && entry.type() != JournalEntryType.SKILL_FINISHED).extracting(JournalEntry::type)
                .containsExactly(
                        JournalEntryType.PLAN_CREATED,
                        JournalEntryType.UNPLANNED_TOOL_EXECUTION,
                        JournalEntryType.TOOL_RESULT);
    }

    private static YamlSkillManifest manifest(String name, List<String> allowedSkills) {
        YamlSkillManifest manifest = new YamlSkillManifest();
        manifest.setName(ai.loomspan.internal.core.SkillIdentity.parse(name).localName());
        manifest.setDescription(name);
        manifest.setModel("gpt-5");
        manifest.setAllowedSkills(allowedSkills.stream()
                .map(childName -> new YamlSkillManifest.AllowedSkillManifest(childName, null, null, null))
                .toList());
        return manifest;
    }

    private static YamlSkillManifest plannedManifest(String name, List<String> allowedSkills) {
        YamlSkillManifest manifest = manifest(name, allowedSkills);
        manifest.setPlanningMode(true);
        return manifest;
    }

    private static YamlSkillManifest attachmentManifest(String name) {
        YamlSkillManifest manifest = manifest(name, List.of());
        manifest.setPlanningMode(false);
        manifest.setInputSchema(ai.loomspan.internal.serialization.LoomspanJacksonCodecs.defaults().schemaTree().readTree("""
                {"type":"object","required":["image"],"additionalProperties":false,
                 "properties":{"image":{"type":"string","x-loomspan-attachment":{
                    "media_type":"image","allowed_content_types":["image/jpeg"]}}}}
                """));
        return manifest;
    }

    private static ExecutionCoordinator coordinator(StubYamlSkillCatalog catalog,
                                                    TestCapabilityRegistry registry,
                                                    SkillVisibilityResolver visibilityResolver,
                                                    ModelInteractionFactory factory,
                                                    RefResolver refResolver,
                                                    ExecutionCoordinator routedCoordinator) {
        return coordinator(catalog, registry, visibilityResolver, factory, refResolver, routedCoordinator, (Boolean) null);
    }

    private static ExecutionCoordinator coordinator(StubYamlSkillCatalog catalog,
                                                    TestCapabilityRegistry registry,
                                                    SkillVisibilityResolver visibilityResolver,
                                                    ModelInteractionFactory factory,
                                                    RefResolver refResolver,
                                                    ExecutionCoordinator routedCoordinator,
                                                    @Nullable Boolean dropInvocationAuthenticationForCallbacks) {
        ExecutionStateService stateService = fixedStateService();
        PlanningService planningService = fixedPlanningService(stateService);
        MissionExecutionEngine missionExecutionEngine = missionExecutionEngine(planningService, stateService);
        return coordinator(
                catalog,
                registry,
                visibilityResolver,
                factory,
                refResolver,
                routedCoordinator,
                stateService,
                planningService,
                missionExecutionEngine,
                dropInvocationAuthenticationForCallbacks);
    }

    private static ExecutionCoordinator coordinator(StubYamlSkillCatalog catalog,
                                                    TestCapabilityRegistry registry,
                                                    SkillVisibilityResolver visibilityResolver,
                                                    ModelInteractionFactory factory,
                                                    RefResolver refResolver,
                                                    ExecutionCoordinator routedCoordinator,
                                                    MissionExecutionEngine missionExecutionEngine) {
        ExecutionStateService stateService = fixedStateService();
        PlanningService planningService = fixedPlanningService(stateService);
        return coordinator(
                catalog,
                registry,
                visibilityResolver,
                factory,
                refResolver,
                routedCoordinator,
                stateService,
                planningService,
                missionExecutionEngine,
                null);
    }

    private static ExecutionCoordinator coordinator(StubYamlSkillCatalog catalog,
                                                    TestCapabilityRegistry registry,
                                                    SkillVisibilityResolver visibilityResolver,
                                                    ModelInteractionFactory factory,
                                                    RefResolver refResolver,
                                                    ExecutionCoordinator routedCoordinator,
                                                    ExecutionStateService stateService,
                                                    PlanningService planningService,
                                                    MissionExecutionEngine missionExecutionEngine,
                                                    @Nullable Boolean dropInvocationAuthenticationForCallbacks) {
        ToolSurfaceService toolSurfaceService = new DefaultToolSurfaceService(visibilityResolver);
        ExecutionCoordinator[] holder = new ExecutionCoordinator[1];
        CapabilityBindingFactory delegate = new DefaultCapabilityInvoker(new CapabilityExecutionRouter( coordinatorProvider(() -> routedCoordinator == null ? holder[0] : routedCoordinator),
                new DefaultAccessGuard()), planningService, stateService);
        CapabilityBindingFactory toolCallbackFactory = Boolean.TRUE.equals(dropInvocationAuthenticationForCallbacks)
                ? (session, definition, capabilities, authentication) -> delegate.bind(session, definition, capabilities, null)
                : delegate;
        AccessGuard accessGuard = new DefaultAccessGuard();
        holder[0] = new GenerationBoundCoordinator(registry.generation(catalog),
                factory,
                toolSurfaceService,
                toolCallbackFactory,
                missionExecutionEngine,
                missionExecutionEngine,
                stateService,
                accessGuard,
                refResolver,
                new ai.loomspan.internal.security.ScopedAuthentication(null),
                new ai.loomspan.internal.runtime.MissionWorkExecutor(stateService, java.time.Duration.ofSeconds(5), java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor(), new ai.loomspan.internal.runtime.usage.NoOpSessionUsageService()));
        return holder[0];
    }

    private static final class GenerationBoundCoordinator extends ExecutionCoordinator
    {
        private final ai.loomspan.internal.skill.SkillGeneration generation;

        private GenerationBoundCoordinator(ai.loomspan.internal.skill.SkillGeneration generation,
                ModelInteractionFactory modelInteractionFactory, ToolSurfaceService toolSurfaceService,
                CapabilityBindingFactory capabilityBindingFactory, MissionExecutionEngine missionExecutionEngine,
                MissionExecutionEngine stepLoopMissionExecutionEngine, ExecutionStateService executionStateService,
                AccessGuard accessGuard, RefResolver refResolver,
                ai.loomspan.internal.security.ScopedAuthentication scopedAuthentication,
                ai.loomspan.internal.runtime.MissionWorkExecutor missionWorkExecutor)
        {
            super(modelInteractionFactory, toolSurfaceService, capabilityBindingFactory, missionExecutionEngine,
                    stepLoopMissionExecutionEngine, executionStateService, accessGuard, refResolver,
                    scopedAuthentication, missionWorkExecutor);
            this.generation = generation;
        }

        @Override
        public String execute(String skillName, String objective, LoomspanSession session,
                @Nullable org.springframework.security.core.Authentication authentication)
        {
            if (ExecutionBindingScope.current().isPresent())
                return super.execute(skillName, objective, session, authentication);
            return TestExecutionBindings.callWithGeneration(session, generation,
                    () -> super.execute(skillName, objective, session, authentication));
        }

        @Override
        public String execute(String skillName, String objective, @Nullable Map<String, Object> missionInput,
                LoomspanSession session, @Nullable org.springframework.security.core.Authentication authentication)
        {
            if (ExecutionBindingScope.current().isPresent())
                return super.execute(skillName, objective, missionInput, session, authentication);
            return TestExecutionBindings.callWithGeneration(session, generation,
                    () -> super.execute(skillName, objective, missionInput, session, authentication));
        }
    }

    private static CapabilityBindingFactory toolCallbackFactory(RefResolver refResolver,
                                                           ExecutionCoordinator coordinator,
                                                           ExecutionStateService stateService,
                                                           PlanningService planningService) {
        return toolCallbackFactory(refResolver, coordinator, stateService, planningService, false);
    }

    private static CapabilityBindingFactory toolCallbackFactory(RefResolver refResolver,
                                                           ExecutionCoordinator coordinator,
                                                           ExecutionStateService stateService,
                                                           PlanningService planningService,
                                                           boolean dropInvocationAuthenticationForCallbacks) {
        StaticListableBeanFactory beanFactory = coordinator == null
                ? new StaticListableBeanFactory()
                : new StaticListableBeanFactory(java.util.Map.of("executionCoordinator", coordinator));
        DefaultCapabilityInvoker delegate = new DefaultCapabilityInvoker(
                new CapabilityExecutionRouter(
                        beanFactory.getBeanProvider(ExecutionCoordinator.class),
                        new DefaultAccessGuard()),
                planningService,
                stateService);
        if (!dropInvocationAuthenticationForCallbacks) {
            return delegate;
        }
        return (session, definition, capabilities, authentication) ->
                delegate.bind(session, definition, capabilities, null);
    }

    private static ExecutionStateService fixedStateService() {
        return new DefaultExecutionStateService(FIXED_CLOCK);
    }

    private static PlanningService fixedPlanningService(ExecutionStateService stateService) {
        return new DefaultPlanningService(stateService);
    }

    private static MissionExecutionEngine missionExecutionEngine(PlanningService planningService,
                                                                 ExecutionStateService stateService) {
        return missionExecutionEngine(planningService, stateService, Duration.ofSeconds(5));
    }

    private static MissionExecutionEngine missionExecutionEngine(PlanningService planningService,
                                                                 ExecutionStateService stateService,
                                                                 Duration timeout) {
        return new DefaultMissionExecutionEngine(
                planningService,
                stateService,
                new ai.loomspan.internal.runtime.MissionWorkExecutor(stateService, timeout, ForkJoinPool.commonPool(), new ai.loomspan.internal.runtime.usage.NoOpSessionUsageService()), new ai.loomspan.internal.runtime.attachment.DefaultMissionInputMaterializer(new ai.loomspan.internal.vfs.DefaultRefResolver(new ai.loomspan.internal.vfs.SessionLocalVirtualFileSystem(java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "loomspan-test-vfs")))));
    }

    private static ObjectProvider<ExecutionCoordinator> coordinatorProvider(java.util.function.Supplier<ExecutionCoordinator> supplier) {
        return new ObjectProvider<>() {
            @Override
            public ExecutionCoordinator getObject(Object... args) {
                return supplier.get();
            }

            @Override
            public ExecutionCoordinator getObject() {
                return supplier.get();
            }

            @Override
            public ExecutionCoordinator getIfAvailable() {
                return supplier.get();
            }

            @Override
            public ExecutionCoordinator getIfUnique() {
                return supplier.get();
            }

            @Override
            public Stream<ExecutionCoordinator> stream() {
                return Stream.of(supplier.get());
            }

            @Override
            public Stream<ExecutionCoordinator> orderedStream() {
                return stream();
            }
        };
    }

    private static PlanTask toolTask(String taskId, String title, String capabilityName) {
        return new PlanTask(
                taskId,
                title,
                PlanTaskStatus.PENDING,
                capabilityName,
                title,
                List.of(),
                List.of(),
                null,
                null);
    }

    private static List<TraceRecord> readTraceRecords(LoomspanSession session) {
        java.util.ArrayList<TraceRecord> records = new java.util.ArrayList<>();
        session.readTraceRecords(records::add);
        return records;
    }

    private static final class StubYamlSkillCatalog extends ai.loomspan.internal.skill.YamlSkillCatalog {

        private final java.util.Map<String, YamlSkillDefinition> definitions;

        StubYamlSkillCatalog(YamlSkillDefinition... definitions) {
            super(new ai.loomspan.autoconfigure.LoomspanProperties(),
                    new ai.loomspan.autoconfigure.LoomspanProperties.Skills());
            this.definitions = java.util.Arrays.stream(definitions)
                    .collect(java.util.stream.Collectors.toMap(definition -> definition.identity().toString(), definition -> definition));
        }

        @Override
        public YamlSkillDefinition getSkill(String name) {
            return definitions.get(name);
        }
    }

    private static final class RecordingModelInteractionFactory implements ModelInteractionFactory {

        private final FakeCoordinatorChatClient chatClient;
        private final FakeCoordinatorChatClient stepChatClient;
        private YamlSkillDefinition lastDefinition;
        private boolean stepExecutionRequested;

        private RecordingModelInteractionFactory(FakeCoordinatorChatClient chatClient) {
            this(chatClient, chatClient);
        }

        private RecordingModelInteractionFactory(FakeCoordinatorChatClient chatClient,
                                                FakeCoordinatorChatClient stepChatClient) {
            this.chatClient = chatClient;
            this.stepChatClient = stepChatClient;
        }

        @Override
        public ai.loomspan.internal.model.ModelInteraction create(YamlSkillDefinition definition,
                ai.loomspan.internal.model.ModelInteractionMode mode) {
            this.lastDefinition = definition;
            this.stepExecutionRequested = mode == ai.loomspan.internal.model.ModelInteractionMode.STEP_EXECUTION;
            return stepExecutionRequested ? stepChatClient : chatClient;
        }
    }

    private static final class MultiClientModelInteractionFactory implements ModelInteractionFactory {

        private final java.util.Map<String, FakeCoordinatorChatClient> clientsByModel;
        private final java.util.List<YamlSkillDefinition> seenDefinitions = new java.util.ArrayList<>();

        private MultiClientModelInteractionFactory(java.util.Map<String, FakeCoordinatorChatClient> clientsByModel) {
            this.clientsByModel = clientsByModel;
        }

        @Override
        public ai.loomspan.internal.model.ModelInteraction create(YamlSkillDefinition definition,
                ai.loomspan.internal.model.ModelInteractionMode mode) {
            seenDefinitions.add(definition);
            EffectiveSkillExecutionConfiguration executionConfiguration = definition.executionConfiguration();
            FakeCoordinatorChatClient chatClient = clientsByModel.get(executionConfiguration.frameworkModel());
            if (chatClient == null) {
                throw new IllegalStateException("No chat client configured for " + executionConfiguration.frameworkModel());
            }
            return chatClient;
        }

    }

    private static final class BlockingCoordinatorChatClient extends ai.loomspan.internal.runtime.SimpleChatClient {

        private BlockingCoordinatorChatClient() {
            super(null, "unused");
        }

        @Override
        public ai.loomspan.internal.model.ModelInteractionResult call(
                ai.loomspan.internal.model.ModelInteractionRequest request) {
            try {
                new java.util.concurrent.CountDownLatch(1).await();
                throw new AssertionError("Blocking model unexpectedly resumed");
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Blocking model interrupted", ex);
            }
        }
    }
}
