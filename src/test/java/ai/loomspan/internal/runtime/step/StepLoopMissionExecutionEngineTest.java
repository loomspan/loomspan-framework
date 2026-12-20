package ai.loomspan.internal.runtime.step;

import ai.loomspan.testkit.CorrectionEvidenceFixtures;

import ai.loomspan.internal.serialization.LoomspanJacksonCodecs;

import ai.loomspan.autoconfigure.AiDriver;
import ai.loomspan.internal.core.LoomspanSession;
import ai.loomspan.internal.core.LoomspanStackOverflowException;
import ai.loomspan.internal.core.CapabilityExecutionRouter;
import ai.loomspan.api.SkillKind;
import ai.loomspan.api.PlannerInabilityException;
import ai.loomspan.api.RecoverableSkillException;
import ai.loomspan.internal.core.CapabilityMetadata;
import ai.loomspan.internal.core.CapabilityToolDescriptor;
import ai.loomspan.internal.core.ExecutionPlan;
import ai.loomspan.internal.core.TestLoomspanSessions;
import ai.loomspan.internal.core.MissionContext;
import ai.loomspan.internal.core.ModelTraceContext;
import ai.loomspan.internal.core.PlanStatus;
import ai.loomspan.internal.core.PlanTask;
import ai.loomspan.internal.core.PlanTaskStatus;
import ai.loomspan.internal.core.SkillExecutionDescriptor;
import ai.loomspan.internal.core.TraceRecord;
import ai.loomspan.internal.core.TraceRecordType;
import ai.loomspan.internal.core.TraceFrameType;
import ai.loomspan.internal.core.TraceCompletion;
import ai.loomspan.internal.core.TraceOutcome;
import ai.loomspan.internal.core.ExecutionBinding;
import ai.loomspan.internal.core.ExecutionBindingScope;
import ai.loomspan.internal.core.TestExecutionBindings;
import ai.loomspan.internal.linter.LinterOutcomeStatus;
import ai.loomspan.internal.outputschema.OutputSchemaOutcomeStatus;
import ai.loomspan.internal.runtime.LoomspanMissionTimeoutException;
import ai.loomspan.internal.runtime.evidence.EvidenceContract;
import ai.loomspan.internal.runtime.input.SkillInputContractResolver;
import ai.loomspan.internal.runtime.planning.DefaultPlanningService;
import ai.loomspan.internal.runtime.planning.PlanningService;
import ai.loomspan.internal.runtime.state.DefaultExecutionStateService;
import ai.loomspan.internal.runtime.tool.DefaultCapabilityInvoker;
import ai.loomspan.internal.runtime.tool.BoundCapability;
import ai.loomspan.internal.runtime.input.ChildInputBinding;
import ai.loomspan.internal.runtime.input.ObjectFieldPath;

import ai.loomspan.internal.runtime.usage.ModelUsageExtractor;
import ai.loomspan.internal.runtime.usage.NoOpSessionUsageService;
import ai.loomspan.internal.runtime.usage.SessionUsageSnapshot;
import ai.loomspan.internal.skill.EffectiveSkillExecutionConfiguration;
import ai.loomspan.internal.skill.YamlSkillCatalog;
import ai.loomspan.internal.skill.YamlSkillDefinition;
import ai.loomspan.internal.skill.YamlSkillManifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.content.Media;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.lang.Nullable;
import org.springframework.util.MimeType;

import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StepLoopMissionExecutionEngineTest {

    @Test
    void fullyBoundAssignedTaskSkipsParentDispatchModelInteraction() {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var model = new SequenceChatClient("{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"Finished\"}");
        var binding = new ChildInputBinding(ObjectFieldPath.parse("/value", false),
                ChildInputBinding.SourceKind.INPUT, ObjectFieldPath.parse("/source", true), null);
        var calls = new AtomicInteger();
        var tool = new BoundCapability(toolWithSchema("default:invoice-parser",
                "{\"type\":\"object\",\"properties\":{\"value\":{\"type\":\"string\"}},\"required\":[\"value\"],\"additionalProperties\":false}", "unused").metadata(),
                List.of(binding), (arguments, taskId, sources) -> {
                    assertThat(arguments).isEmpty();
                    assertThat(taskId).isEqualTo("t-1");
                    calls.incrementAndGet();
                    return "exact child result";
                });
        var session = TestLoomspanSessions.withId("direct-dispatch", "default:entry", 3);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(executeMission(engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor),
                    session, definition(), "Review source", Map.of("source", "exact"), model, List.of(tool))).isEqualTo("Finished");
        }
        assertThat(calls).hasValue(1);
        assertThat(model.systemMessagesSeen()).hasSize(1).allSatisfy(prompt -> assertThat(prompt).doesNotContain("--- ASSIGNED TASK ---"));
        assertThat(readRecords(session)).noneMatch(record -> "default:root-visible-skill#step-1-model".equals(record.route())
                || "default:root-visible-skill#step-1".equals(record.route()) && record.recordType() == TraceRecordType.STEP_ACTION_PROPOSED);
        assertThat(readRecords(session).stream().filter(record -> record.recordType() == TraceRecordType.STEP_STARTED))
                .anySatisfy(record -> assertThat(record.metadata()).containsEntry("dispatchOrigin", "framework")
                        .containsEntry("dispatchReason", "eligible").containsEntry("assignedTaskId", "t-1"));
    }

    private static final String BLOCK_UNTIL_INTERRUPTED = "__block_until_interrupted__";

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void directDispatchRechecksCancellationAndInterruptionAfterValidationBeforeInvocation(boolean cancel) {
        var sideEffects = new AtomicInteger();
        var reachedBoundary = new AtomicBoolean();
        var state = new DefaultExecutionStateService(FIXED_CLOCK) {
            @Override public void recordStepEvent(LoomspanSession session, ai.loomspan.internal.core.ExecutionFrame frame,
                    TraceRecordType type, Map<String, Object> metadata, Object payload) {
                super.recordStepEvent(session, frame, type, metadata, payload);
                if (type == TraceRecordType.STEP_ACTION_VALIDATED && "framework".equals(metadata.get("dispatchOrigin"))) {
                    reachedBoundary.set(true);
                    if (cancel) {
                        var binding = ExecutionBindingScope.requireCurrent();
                        var failure = new IllegalStateException("cancel at dispatch boundary");
                        binding.requireMission().lifecycle().beginCancellation(binding, failure,
                                () -> recordFailure(session, failure, Map.of("message", failure.getMessage())), false);
                    } else Thread.currentThread().interrupt();
                }
            }
        };
        var tool = new BoundCapability(directTool("default:invoice-parser", "unused").metadata(), List.of(),
                (arguments, taskId, sources) -> { sideEffects.incrementAndGet(); return "unexpected"; });
        var session = TestLoomspanSessions.withId("direct-boundary-" + cancel, "default:entry", 3);
        var model = new SequenceChatClient();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThatThrownBy(() -> executeMission(engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor),
                    session, definition(), model, List.of(tool))).isInstanceOf(RuntimeException.class);
        }
        assertThat(reachedBoundary).isTrue();
        assertThat(sideEffects).hasValue(0);
        assertThat(model.systemMessagesSeen()).isEmpty();
    }
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-03-15T12:00:00Z"), ZoneOffset.UTC);
    private static final EffectiveSkillExecutionConfiguration EXECUTION_CONFIGURATION =
            new EffectiveSkillExecutionConfiguration("gpt-5", "test-connection", AiDriver.OPENAI, "openai/gpt-5", "medium");

    @Test
    void boundOverrideCorrectionKeepsProjectedGuidanceAndInvokesOnlyAcceptedSiblingAction() {
        String schema = """
                {"type":"object","properties":{"context":{"type":"object",
                 "properties":{"evidence":{},"reasoning":{"type":"string"}},"required":["evidence"],"additionalProperties":true}},
                 "required":["context"],"additionalProperties":false}
                """;
        var binding = new ChildInputBinding(ObjectFieldPath.parse("/context/evidence", false),
                ChildInputBinding.SourceKind.INPUT, ObjectFieldPath.parse("/source", true), null);
        for (String override : List.of("{\"context\":{\"evidence\":\"equal\"}}", "{\"context\":{\"evidence\":null}}",
                "{\"context\":\"scalar\"}", "{\"context\":null}")) {
            String rejected = "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":" + override + "}";
            var client = new SequenceChatClient(rejected,
                    "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{\"context\":{\"reasoning\":\"new\"}}}",
                    "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"Finished\"}");
            var calls = new AtomicInteger();
            var tool = new BoundCapability(toolWithSchema("default:invoice-parser", schema, "unused").metadata(), List.of(binding),
                    (arguments, taskId, sources) -> {
                        assertThat(client.systemMessagesSeen()).hasSize(2);
                        assertThat(arguments).isEqualTo(Map.of("context", Map.of("reasoning", "new")));
                        calls.incrementAndGet();
                        return "accepted";
                    });
            var state = new DefaultExecutionStateService(FIXED_CLOCK);
            var session = ai.loomspan.internal.core.TestLoomspanSessions.withId("binding-correction-" + override.hashCode(), "default:entry", 3);
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                assertThat(executeMission(engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor),
                        session, definition(), "Review source", Map.of("source", "equal"), client, List.of(tool))).isEqualTo("Finished");
            }
            assertThat(calls).hasValue(1);
            for (String request : client.systemMessagesSeen().subList(0, 2))
                assertThat(request).contains("Supply only unbound arguments", "Effective model argument schema: " + tool.inputSchema())
                        .doesNotContain("Required fields: [evidence]", "Required fields: [context]");
            assertThat(client.systemMessagesSeen().get(1)).contains("YOUR PREVIOUS ACTION WAS INVALID");
            assertThat(client.userMessagesSeen().get(1)).contains("Binding override", "/context/evidence");
            assertThat(CorrectionEvidenceFixtures.decodedStepCandidate(client.userMessagesSeen().get(1))).isEqualTo(rejected);
        }
    }

    @Test
    void forwardsSelectedTaskResultWithoutFinalModelCall() {
        DefaultExecutionStateService state = new DefaultExecutionStateService(FIXED_CLOCK);
        PlanningService planning = new InitializingPlanningService(state, singleTaskPlan());
        YamlSkillManifest manifest = definitionWithMaxSteps(1).manifest();
        YamlSkillManifest.OutputFromManifest selector = new YamlSkillManifest.OutputFromManifest();
        selector.setSkill("default:invoice-parser");
        manifest.setOutputFrom(selector);
        YamlSkillDefinition forwarding = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
        SequenceChatClient model = new SequenceChatClient(
                "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}");
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("forward-one", "default:root-visible-skill", 3);
        String exact = "  [\"quoted\", {\"secret\":\"preserved\"}]\n";
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(executeMission(engine(state, planning, executor, forwarding), session, forwarding, model,
                    List.of(tool("default:invoice-parser", exact)))).isEqualTo(exact);
        }
        assertThat(readRecords(session).stream().filter(record -> record.recordType().name().equals("RESULT_FORWARDED")))
                .hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "\"quoted Java String\"", "null", "{\"finalResponse\":\"business value\"}", "[3,2,1]"})
    void forwardingPreservesEveryDirectResultString(String exact) {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var definition = forwardingDefinition(1, false);
        var model = new TaskAddressedModel(Map.of("t-1", "default:invoice-parser"), new AtomicReference<>());
        var session = ai.loomspan.internal.core.TestLoomspanSessions.withId("exact-forward", "default:root-visible-skill", 3);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(executeMission(engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor, definition),
                    session, definition, model, List.of(tool("default:invoice-parser", exact)))).isEqualTo(exact);
        }
        assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.STRUCTURED_OUTPUT_RECORDED
                || record.recordType() == TraceRecordType.LINTER_RECORDED || record.recordType() == TraceRecordType.EVIDENCE_VALIDATION_PASSED);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void forwardingWaitsForWholeSelectedUnitAndLaterWork(boolean concurrent) throws Exception {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var tasks = List.of(
                new PlanTask("t-1", "Answer", PlanTaskStatus.PENDING, "default:invoice-parser", "answer", List.of(), List.of(), "batch", null),
                new PlanTask("t-2", "Required sibling", PlanTaskStatus.PENDING, "default:expense-lookup", "finish", List.of(), List.of(), "batch", null),
                new PlanTask("t-3", "Accepted optional work", PlanTaskStatus.PENDING, "default:optional", "finish", List.of(), List.of(), null, null));
        var plan = new ExecutionPlan("forward-complete", "default:root-visible-skill", Instant.EPOCH, PlanStatus.VALID, tasks);
        var definition = forwardingDefinition(3, concurrent);
        CountDownLatch siblingStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger later = new AtomicInteger();
        AtomicReference<String> unexpectedFinal = new AtomicReference<>();
        var model = new TaskAddressedModel(Map.of("t-1", "default:invoice-parser", "t-2", "default:expense-lookup", "t-3", "default:optional"), unexpectedFinal);
        var selected = directTool("default:invoice-parser", "x".repeat(8000) + " selected");
        var sibling = new BoundCapability(tool("default:expense-lookup", "unused").metadata(), java.util.List.of(), (arguments, taskId, sourceResults) -> {
            siblingStarted.countDown();
            try { assertThat(release.await(3, TimeUnit.SECONDS)).isTrue(); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
            return "sibling";
        });
        var optional = new BoundCapability(directTool("default:optional", "unused").metadata(), java.util.List.of(), (arguments, taskId, sourceResults) -> { later.incrementAndGet(); return "optional"; });
        var session = ai.loomspan.internal.core.TestLoomspanSessions.withId("join-forward", "default:root-visible-skill", 3);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor(); ExecutorService caller = Executors.newSingleThreadExecutor()) {
            Future<String> result = caller.submit(() -> executeMission(engine(state, new InitializingPlanningService(state, plan), executor, definition),
                    session, definition, model, List.of(selected, sibling, optional)));
            try {
                assertThat(siblingStarted.await(3, TimeUnit.SECONDS)).isTrue();
                assertThat(result.isDone()).isFalse();
                assertThat(later).hasValue(0);
                assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.RESULT_FORWARDED);
            } finally { release.countDown(); }
            assertThat(result.get(3, TimeUnit.SECONDS)).isEqualTo("x".repeat(8000) + " selected");
        }
        assertThat(later).hasValue(1);
        assertThat(unexpectedFinal).hasNullValue();
        assertThat(session.getExecutionPlanSnapshot().tasks()).allMatch(task -> task.status() == PlanTaskStatus.COMPLETED);
        assertThat(readRecords(session).stream().filter(record -> record.recordType() == TraceRecordType.STEP_STARTED)).hasSize(3);
        assertThat(readRecords(session).stream().filter(record -> record.recordType() == TraceRecordType.RESULT_FORWARDED)).singleElement()
                .satisfies(record -> {
                    assertThat(record.frameType()).isEqualTo(TraceFrameType.ROOT_MISSION);
                    assertThat(record.metadata()).containsEntry("skillName", "default:root-visible-skill").containsEntry("planId", "forward-complete")
                            .containsEntry("linkedTaskId", "t-1").containsEntry("capabilityName", "default:invoice-parser");
                });
        assertThat(session.getExecutionJournal().getEntriesSnapshot()).anyMatch(entry -> entry.type() == ai.loomspan.internal.core.JournalEntryType.RESULT_FORWARDED);
    }

    @Test
    void forwardingRunsPrerequisiteBeforeSelectedTask() {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var tasks = List.of(
                new PlanTask("prep", "Prepare", PlanTaskStatus.PENDING, "default:prepare", "prepare input", List.of(), List.of(), null, null),
                new PlanTask("t-1", "Answer", PlanTaskStatus.PENDING, "default:invoice-parser", "answer", List.of("prep"), List.of(), null, null));
        var plan = new ExecutionPlan("forward-prerequisite", "default:root-visible-skill", Instant.EPOCH, PlanStatus.VALID, tasks);
        var definition = forwardingDefinition(2, false);
        var delegate = new TaskAddressedModel(Map.of("prep", "default:prepare", "t-1", "default:invoice-parser"), new AtomicReference<>());
        ai.loomspan.internal.model.ModelInteraction model = request -> {
            if (request.systemPrompt().contains("--- ASSIGNED TASK ---\nID: t-1"))
                assertThat(request.systemPrompt()).contains("EXACT_PREREQUISITE_RESULT");
            return delegate.call(request);
        };
        var session = ai.loomspan.internal.core.TestLoomspanSessions.withId("prerequisite-forward", "default:root-visible-skill", 3);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(executeMission(engine(state, new InitializingPlanningService(state, plan), executor, definition),
                    session, definition, model, List.of(tool("default:prepare", "EXACT_PREREQUISITE_RESULT"), tool("default:invoice-parser", "selected-answer"))))
                    .isEqualTo("selected-answer");
        }
    }

    @Test
    void rejectsWholeForwardingUnitWhenAssignmentsDoNotFit() {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var tasks = List.of(
                new PlanTask("t-1", "Answer", PlanTaskStatus.PENDING, "default:invoice-parser", "answer", List.of(), List.of(), "batch", null),
                new PlanTask("t-2", "Sibling", PlanTaskStatus.PENDING, "default:expense-lookup", "finish", List.of(), List.of(), "batch", null));
        var plan = new ExecutionPlan("forward-budget", "default:root-visible-skill", Instant.EPOCH, PlanStatus.VALID, tasks);
        var definition = forwardingDefinition(1, true);
        var session = ai.loomspan.internal.core.TestLoomspanSessions.withId("budget-forward", "default:root-visible-skill", 3);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThatThrownBy(() -> executeMission(engine(state, new InitializingPlanningService(state, plan), executor, definition),
                    session, definition, new SequenceChatClient(), List.of(tool("default:invoice-parser", "answer"), tool("default:expense-lookup", "sibling"))))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("exhausted");
        }
        assertThat(session.getExecutionPlanSnapshot().tasks()).allMatch(task -> task.status() == PlanTaskStatus.PENDING);
        assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.PLAN_UPDATED || record.recordType() == TraceRecordType.RESULT_FORWARDED);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void forwardingFailureNeverProducesParentSuccess(boolean selectedFails) {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var definition = forwardingDefinition(2, false);
        var session = ai.loomspan.internal.core.TestLoomspanSessions.withId("failure-forward", "default:root-visible-skill", 3);
        var model = new TaskAddressedModel(Map.of("t-1", "default:invoice-parser", "t-2", "default:expense-lookup"), new AtomicReference<>());
        var selected = selectedFails ? failingTool("default:invoice-parser") : tool("default:invoice-parser", "retained-selected");
        var later = selectedFails ? tool("default:expense-lookup", "later") : failingTool("default:expense-lookup");
        var binding = TestExecutionBindings.missionBinding(session);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThatThrownBy(() -> ExecutionBindingScope.supplyWith(binding, () -> executeMission(
                    engine(state, new InitializingPlanningService(state, twoTaskPlan()), executor, definition),
                    session, definition, model, List.of(selected, later))))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("parser exploded");
        }
        assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.RESULT_FORWARDED);
        if (!selectedFails) assertThat(binding.requireMission().completedTaskResult("t-1")).isPresent();
    }

    @Test
    void forwardingRejectsAmbiguousOrMissingAcceptedTask() {
        for (var plan : List.of(groupedPlan("ambiguous", false),
                new ExecutionPlan("missing", "default:root-visible-skill", Instant.EPOCH, PlanStatus.VALID, List.of()))) {
            var state = new DefaultExecutionStateService(FIXED_CLOCK);
            var definition = forwardingDefinition(3, true);
            var session = ai.loomspan.internal.core.TestLoomspanSessions.withId("invalid-forward", "default:root-visible-skill", 3);
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                assertThatThrownBy(() -> executeMission(engine(state, new InitializingPlanningService(state, plan), executor, definition),
                        session, definition, new SequenceChatClient(), List.of(tool("default:invoice-parser", "unused"))))
                        .isInstanceOf(IllegalStateException.class).hasMessageContaining("exactly one");
            }
            assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.RESULT_FORWARDED);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "wrong-skill", "stale"})
    void forwardingRejectsInvalidRetainedCompletion(String corruption) {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var completed = singleTaskPlan().updateTask("t-1", task -> new PlanTask(task.taskId(), task.title(),
                PlanTaskStatus.COMPLETED, task.capabilityName(), task.intent(), task.dependsOn(), task.expectedOutputs(), task.parallelGroup(), task.note()));
        if (corruption.equals("stale")) completed = new ExecutionPlan(completed.planId(), completed.capabilityName(), completed.createdAt(), PlanStatus.STALE, completed.tasks());
        var planning = new InitializingPlanningService(state, completed);
        var definition = forwardingDefinition(1, false);
        var session = ai.loomspan.internal.core.TestLoomspanSessions.withId("retained-forward", "default:root-visible-skill", 3);
        var binding = TestExecutionBindings.missionBinding(session);
        if (!corruption.equals("missing")) binding.requireMission().recordCompletedTaskResult("t-1",
                corruption.equals("wrong-skill") ? "other" : "default:invoice-parser", "result");
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThatThrownBy(() -> ExecutionBindingScope.supplyWith(binding, () -> executeMission(engine(state, planning, executor, definition),
                    session, definition, new SequenceChatClient(), List.of(tool("default:invoice-parser", "unused")))))
                    .isInstanceOf(IllegalStateException.class);
        }
        assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.RESULT_FORWARDED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "wrong-skill", "stale"})
    void outputAssemblyRejectsInvalidRetainedCompletion(String corruption) {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var completed = singleTaskPlan().updateTask("t-1", task -> new PlanTask(task.taskId(), task.title(),
                PlanTaskStatus.COMPLETED, task.capabilityName(), task.intent(), task.dependsOn(), task.expectedOutputs(), task.parallelGroup(), task.note()));
        if (corruption.equals("stale")) completed = new ExecutionPlan(completed.planId(), completed.capabilityName(), completed.createdAt(), PlanStatus.STALE, completed.tasks());
        var planning = new InitializingPlanningService(state, completed);
        var definition = outputBindingDefinition(1, false);
        var session = ai.loomspan.internal.core.TestLoomspanSessions.withId("retained-assembly", "default:root-visible-skill", 3);
        var binding = TestExecutionBindings.missionBinding(session);
        if (!corruption.equals("missing")) binding.requireMission().recordCompletedTaskResult("t-1",
                corruption.equals("wrong-skill") ? "other" : "default:invoice-parser", "result");
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThatThrownBy(() -> ExecutionBindingScope.supplyWith(binding, () -> executeMission(engine(state, planning, executor, definition),
                    session, definition, new SequenceChatClient(), List.of(tool("default:invoice-parser", "unused")))))
                    .isInstanceOf(IllegalStateException.class);
        }
        assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.RESULT_ASSEMBLED);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void outputAssemblyJoinsWholeProducerUnitAndUnrelatedWork(boolean concurrent) throws Exception {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var tasks = List.of(
                new PlanTask("t-1", "Bound answer", PlanTaskStatus.PENDING, "default:invoice-parser", "answer", List.of(), List.of(), "batch", null),
                new PlanTask("t-2", "Sibling", PlanTaskStatus.PENDING, "default:expense-lookup", "finish", List.of(), List.of(), "batch", null),
                new PlanTask("t-3", "Later", PlanTaskStatus.PENDING, "default:optional", "finish", List.of(), List.of(), null, null));
        var plan = new ExecutionPlan("assembled-complete", "default:root-visible-skill", Instant.EPOCH, PlanStatus.VALID, tasks);
        var definition = twoProducerOutputBindingDefinition(3, concurrent);
        CountDownLatch held = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger later = new AtomicInteger();
        AtomicReference<String> unexpectedFinal = new AtomicReference<>();
        var model = new TaskAddressedModel(Map.of("t-1", "default:invoice-parser", "t-2", "default:expense-lookup", "t-3", "default:optional"), unexpectedFinal);
        var sibling = new BoundCapability(tool("default:expense-lookup", "unused").metadata(), List.of(), (arguments, taskId, sources) -> {
            held.countDown();
            try { assertThat(release.await(5, TimeUnit.SECONDS)).isTrue(); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
            return "sibling";
        });
        var optional = new BoundCapability(directTool("default:optional", "unused").metadata(), List.of(), (arguments, taskId, sources) -> { later.incrementAndGet(); return "later"; });
        var session = TestLoomspanSessions.withId("join-assembly", "default:root-visible-skill", 3);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor(); ExecutorService caller = Executors.newSingleThreadExecutor()) {
            Future<String> result = caller.submit(() -> executeMission(engine(state, new InitializingPlanningService(state, plan), executor, definition),
                    session, definition, model, List.of(directTool("default:invoice-parser", "exact answer"), sibling, optional)));
            try {
                assertThat(held.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(result.isDone()).isFalse(); assertThat(later).hasValue(0);
                assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.RESULT_ASSEMBLED);
            } finally { release.countDown(); }
            assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo("{\"report\":\"exact answer\",\"other\":\"sibling\"}");
        }
        assertThat(later).hasValue(1); assertThat(unexpectedFinal).hasNullValue();
        assertThat(readRecords(session).stream().filter(record -> record.recordType() == TraceRecordType.RESULT_ASSEMBLED)).singleElement()
                .satisfies(record -> assertThat(record.metadata()).containsEntry("modelContributionRequired", false).containsEntry("planId", "assembled-complete"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void failedProducerOrUnrelatedWorkCannotPublishOutputAssembly(boolean producerFails) {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var definition = outputBindingDefinition(2, false);
        var session = TestLoomspanSessions.withId("failed-assembly", "default:root-visible-skill", 3);
        var model = new TaskAddressedModel(Map.of("t-1", "default:invoice-parser", "t-2", "default:expense-lookup"), new AtomicReference<>());
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThatThrownBy(() -> executeMission(engine(state, new InitializingPlanningService(state, twoTaskPlan()), executor, definition), session,
                    definition, model, List.of(producerFails ? failingTool("default:invoice-parser") : tool("default:invoice-parser", "retained"),
                            producerFails ? tool("default:expense-lookup", "later") : failingTool("default:expense-lookup"))))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("parser exploded");
        }
        assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.RESULT_ASSEMBLED);
    }

    @Test
    void outputBindingDoesNotGrantAccessToAnInvisibleProducer() {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var definition = outputBindingDefinition(1, false);
        var session = TestLoomspanSessions.withId("invisible-output-producer", "default:root-visible-skill", 3);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThatThrownBy(() -> executeMission(engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor, definition),
                    session, definition, new SequenceChatClient(), List.of())).isInstanceOf(IllegalStateException.class).hasMessageContaining("not eligible");
        }
        assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.MODEL_REQUEST_SENT
                || record.recordType() == TraceRecordType.RESULT_ASSEMBLED);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void assembledOutputPoliciesValidateExactBoundDecimals(boolean mixed) {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var manifest = outputBindingDefinition(mixed ? 2 : 1, false).manifest();
        var number = LoomspanJacksonCodecs.defaults().schemaTree().createObjectNode(); number.put("type", "number");
        var properties = new LinkedHashMap<String, tools.jackson.databind.node.ObjectNode>();
        properties.put("report", number);
        if (mixed) {
            var summary = LoomspanJacksonCodecs.defaults().schemaTree().createObjectNode(); summary.put("type", "string");
            properties.put("summary", summary);
        }
        setOutputSchemaField(manifest, "properties", LoomspanJacksonCodecs.defaults().schemaTree().valueToTree(properties));
        setOutputSchemaField(manifest, "required", LoomspanJacksonCodecs.defaults().schemaTree().valueToTree(mixed ? List.of("report", "summary") : List.of("report")));
        String decimal = "0.12345678901234567890123456789";
        var linter = new YamlSkillManifest.LinterManifest(); linter.setType("regex"); linter.setMaxRetries(0);
        var regex = new YamlSkillManifest.RegexManifest();
        regex.setPattern(".*" + java.util.regex.Pattern.quote("\"report\":" + decimal) + ".*");
        linter.setRegex(regex); manifest.setLinter(linter);
        var definition = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
        var model = new SequenceChatClient(mixed ? new String[] {
                "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}",
                "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":{\"summary\":\"reasoned\"}}"} : new String[] {
                "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}"});
        var session = TestLoomspanSessions.withId("decimal-assembly", "default:root-visible-skill", 3);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(executeMission(engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor, definition),
                    session, definition, model, List.of(tool("default:invoice-parser", decimal))))
                    .contains("\"report\":" + decimal);
        }
        assertThat(session.getLastLinterOutcome().orElseThrow().status()).isEqualTo(ai.loomspan.internal.linter.LinterOutcomeStatus.PASSED);
    }

    @Test
    void preservesIndependentPlanningValidatorCountersAndShortCircuitOrder() {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var base = definitionWithOutputSchemaAndEvidenceContract();
        var regex = new YamlSkillManifest.RegexManifest(); regex.setPattern(".*GOOD.*"); regex.setMessage("Use GOOD");
        var linter = new YamlSkillManifest.LinterManifest(); linter.setType("regex"); linter.setMaxRetries(1); linter.setRegex(regex);
        var manifest = base.manifest(); manifest.setLinter(linter);
        var definition = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", base.resource(), manifest, EXECUTION_CONFIGURATION, base.evidenceContract());
        var client = new SequenceChatClient(
                "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}",
                finalObjectEnvelope("{\"result\":3}"), finalObjectEnvelope("{\"result\":\"BAD\",\"reasoning\":\"unsupported\"}"),
                finalObjectEnvelope("{\"result\":\"BAD\"}"), finalObjectEnvelope("{\"result\":\"GOOD\"}"));
        var calls = new AtomicInteger();
        var producer = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), List.of(),
                (arguments, taskId, sourceResults) -> { calls.incrementAndGet(); return "AUTHORITATIVE_RESULT"; });
        var session = TestLoomspanSessions.withId("combined-validation", "default:root-visible-skill", 3);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(executeMission(engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor, definition),
                    session, definition, client, List.of(producer))).isEqualTo("{\"result\":\"GOOD\"}");
        }
        assertThat(calls).hasValue(1);
        var records = readRecords(session);
        assertThat(records.stream().filter(r -> r.recordType() == TraceRecordType.STRUCTURED_OUTPUT_RECORDED)
                .map(r -> r.data().path("attempt").asInt())).containsExactly(1, 2, 2, 2);
        assertThat(records.stream().filter(r -> r.recordType() == TraceRecordType.EVIDENCE_VALIDATION_FAILED || r.recordType() == TraceRecordType.EVIDENCE_VALIDATION_PASSED)
                .map(r -> r.metadata().get("attempt"))).containsExactly(1, 2, 2);
        assertThat(records.stream().filter(r -> r.recordType() == TraceRecordType.LINTER_RECORDED)
                .map(r -> r.data().path("attempt").asInt())).containsExactly(1, 2);
        assertThat(records.stream().filter(r -> r.recordType() == TraceRecordType.STEP_ACTION_REJECTED)
                .map(r -> r.metadata().get("stepNumber"))).containsExactly(2, 2, 2);
        assertThat(client.userMessagesSeen().get(4) + client.systemMessagesSeen().get(4)).contains("AUTHORITATIVE_RESULT", "Use GOOD").doesNotContain("unsupported");
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 2})
    void fullBoundLinterFailureRecordsConfiguredBudgetButNeverCorrects(int budget) {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var manifest = outputBindingDefinition(1, false).manifest();
        var regex = new YamlSkillManifest.RegexManifest(); regex.setPattern("^NEVER$");
        var linter = new YamlSkillManifest.LinterManifest(); linter.setType("regex"); linter.setMaxRetries(budget); linter.setRegex(regex); manifest.setLinter(linter);
        var definition = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
        var model = new SequenceChatClient("{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}");
        var session = TestLoomspanSessions.withId("bound-lint-terminal", "default:root-visible-skill", 3);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThatThrownBy(() -> executeMission(engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor, definition),
                    session, definition, model, List.of(tool("default:invoice-parser", "\"exact\""))))
                    .hasMessageContaining("binding_output_contract");
        }
        var outcome = session.getLastLinterOutcome().orElseThrow();
        assertThat(outcome.attempt()).isEqualTo(1); assertThat(outcome.retryCount()).isZero();
        assertThat(outcome.maxRetries()).isEqualTo(budget);
        assertThat(outcome.status()).isEqualTo(budget == 0 ? ai.loomspan.internal.linter.LinterOutcomeStatus.EXHAUSTED : ai.loomspan.internal.linter.LinterOutcomeStatus.RETRYING);
        assertThat(outcome.detail()).isEqualTo("Final response did not match the configured regex linter.");
        assertThat(model.userMessagesSeen()).hasSize(1);
        assertThat(readRecords(session)).noneMatch(r -> r.recordType() == TraceRecordType.RESULT_ASSEMBLED);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"schema,0,false", "schema,2,false", "schema,2,true", "evidence,0,false", "evidence,2,false", "evidence,2,true", "linter,0,false", "linter,2,false", "linter,2,true"})
    void preservesPlanningTerminalBudgets(String validator, int budget, boolean terminalPass) {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var base = definitionWithOutputSchemaAndEvidenceContract();
        var manifest = base.manifest(); manifest.setOutputSchemaMaxRetries(budget);
        var regex = new YamlSkillManifest.RegexManifest(); regex.setPattern(".*GOOD.*"); regex.setMessage(" ");
        var linter = new YamlSkillManifest.LinterManifest(); linter.setType("regex"); linter.setMaxRetries(budget); linter.setRegex(regex); manifest.setLinter(linter);
        var definition = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", base.resource(), manifest, EXECUTION_CONFIGURATION, base.evidenceContract());
        String invalid = switch (validator) {
            case "schema" -> "{\"result\":3}";
            case "evidence" -> "{\"result\":\"GOOD\",\"reasoning\":\"unsupported\"}";
            default -> "{\"result\":\"BAD\"}";
        };
        var responses = new ArrayList<String>();
        responses.add("{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}");
        for (int attempt = 0; attempt <= budget; attempt++) responses.add(finalObjectEnvelope(terminalPass && attempt == budget ? "{\"result\":\"GOOD\"}" : invalid));
        var model = new SequenceChatClient(responses.toArray(String[]::new));
        var session = TestLoomspanSessions.withId("terminal-" + validator, "default:root-visible-skill", 3);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var engine = engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor, definition);
            if (terminalPass) assertThat(executeMission(engine, session, definition, model, List.of(tool("default:invoice-parser", "accepted"))))
                    .isEqualTo("{\"result\":\"GOOD\"}");
            else assertThatThrownBy(() -> executeMission(engine, session, definition, model, List.of(tool("default:invoice-parser", "accepted"))))
                    .hasMessageContaining("Final response validation exhausted at step 2");
        }
        assertThat(model.userMessagesSeen()).hasSize(budget + 2);
        var records = readRecords(session);
        var policyRecords = records.stream().filter(r -> switch (validator) {
            case "schema" -> r.recordType() == TraceRecordType.STRUCTURED_OUTPUT_RECORDED;
            case "evidence" -> r.recordType() == TraceRecordType.EVIDENCE_VALIDATION_FAILED || r.recordType() == TraceRecordType.EVIDENCE_VALIDATION_PASSED;
            default -> r.recordType() == TraceRecordType.LINTER_RECORDED;
        }).toList();
        assertThat(policyRecords).hasSize(budget + 1);
        if (!terminalPass) {
            assertThat(records).noneMatch(r -> r.recordType() == TraceRecordType.STEP_COMPLETED && "FINAL_RESPONSE".equals(r.metadata().get("stepAction")));
            assertThat(records.stream().filter(r -> r.recordType() == TraceRecordType.STEP_ACTION_REJECTED)).hasSize(budget + 1);
            assertThat(records.stream().filter(r -> r.recordType() == TraceRecordType.STEP_FAILED)).hasSize(1);
        }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void contributionFailureUsesSchemaBudgetAndCompleteAssemblyPolicies(boolean corrected) {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var manifest = outputBindingDefinition(2, false).manifest(); manifest.setOutputSchemaMaxRetries(1);
        var scalar = LoomspanJacksonCodecs.defaults().schemaTree().createObjectNode(); scalar.put("type", "string");
        setOutputSchemaField(manifest, "properties", LoomspanJacksonCodecs.defaults().schemaTree().valueToTree(Map.of("report", scalar, "summary", scalar, "reasoning", scalar)));
        setOutputSchemaField(manifest, "required", LoomspanJacksonCodecs.defaults().schemaTree().valueToTree(List.of("report", "summary")));
        var regex = new YamlSkillManifest.RegexManifest(); regex.setPattern("(?s)(?=.*AUTHORITATIVE)(?=.*GOOD).*"); regex.setMessage("Use GOOD");
        var linter = new YamlSkillManifest.LinterManifest(); linter.setType("regex"); linter.setMaxRetries(1); linter.setRegex(regex); manifest.setLinter(linter);
        var definition = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION,
                ai.loomspan.internal.runtime.evidence.TestEvidenceContracts.compiled(Map.of("report", "default:invoice-parser", "reasoning", "default:expense-lookup")));
        var responses = new ArrayList<String>();
        responses.add("{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}");
        responses.add(finalObjectEnvelope("{\"report\":null,\"summary\":\"BAD\"}"));
        if (corrected) {
            responses.add(finalObjectEnvelope("{\"summary\":\"BAD\",\"reasoning\":\"unsupported\"}"));
            responses.add(finalObjectEnvelope("{\"summary\":\"BAD\"}"));
            responses.add(finalObjectEnvelope("{\"summary\":\"GOOD\"}"));
        } else responses.add(finalObjectEnvelope("{\"report\":\"AUTHORITATIVE\",\"summary\":\"BAD\"}"));
        var model = new SequenceChatClient(responses.toArray(String[]::new));
        var calls = new AtomicInteger();
        var producer = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), List.of(),
                (arguments, taskId, sources) -> { calls.incrementAndGet(); return "\"AUTHORITATIVE\""; });
        var session = TestLoomspanSessions.withId("mixed-policy", "default:root-visible-skill", 3);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var engine = engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor, definition);
            if (corrected) assertThat(executeMission(engine, session, definition, model, List.of(producer))).contains("AUTHORITATIVE", "GOOD").doesNotContain("unsupported");
            else assertThatThrownBy(() -> executeMission(engine, session, definition, model, List.of(producer)))
                    .hasMessageContaining("Final response validation exhausted");
        }
        assertThat(calls).hasValue(1);
        assertThat(model.userMessagesSeen()).hasSize(corrected ? 5 : 3);
        assertThat(model.userMessagesSeen().get(2)).contains("Final model contribution violates output bindings");
        var records = readRecords(session);
        assertThat(records.stream().filter(r -> r.recordType() == TraceRecordType.RESULT_ASSEMBLED)).hasSize(corrected ? 1 : 0);
        var schemas = records.stream().filter(r -> r.recordType() == TraceRecordType.STRUCTURED_OUTPUT_RECORDED).toList();
        assertThat(schemas.stream().map(r -> r.data().path("attempt").asInt())).containsExactlyElementsOf(corrected ? List.of(1, 2, 2, 2) : List.of(1, 2));
        assertThat(schemas.getFirst().data().path("issues").get(0).path("code").asText()).isEqualTo("binding_model_override");
        if (!corrected) assertThat(records).noneMatch(r -> r.recordType() == TraceRecordType.LINTER_RECORDED || r.recordType() == TraceRecordType.EVIDENCE_VALIDATION_FAILED || r.recordType() == TraceRecordType.EVIDENCE_VALIDATION_PASSED);
    }

    private static void setOutputSchemaField(YamlSkillManifest manifest, String field, tools.jackson.databind.JsonNode value) {
        var tree = (tools.jackson.databind.node.ObjectNode) manifest.getOutputSchema();
        tree.set(field, value); manifest.setOutputSchema(tree);
    }

    private static YamlSkillDefinition outputBindingDefinition(int maxSteps, boolean concurrent) {
        var manifest = definitionWithMaxSteps(maxSteps).manifest();
        manifest.setConcurrency(concurrent);
        var descriptor = new YamlSkillManifest.InputBindingManifest();
        descriptor.setFrom("child_result"); descriptor.setSkill("default:invoice-parser"); descriptor.setPath("");
        manifest.setOutputBindings(Map.of("/report", descriptor));
        var schema = LoomspanJacksonCodecs.defaults().schemaTree().createObjectNode(); schema.put("type", "object"); schema.put("additionalProperties", false);
        var report = LoomspanJacksonCodecs.defaults().schemaTree().createObjectNode(); report.put("type", "string");
        schema.set("properties", LoomspanJacksonCodecs.defaults().schemaTree().valueToTree(Map.of("report", report))); schema.set("required", LoomspanJacksonCodecs.defaults().schemaTree().valueToTree(List.of("report"))); manifest.setOutputSchema(schema);
        return new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
    }

    private static YamlSkillDefinition twoProducerOutputBindingDefinition(int maxSteps, boolean concurrent) {
        var manifest = outputBindingDefinition(maxSteps, concurrent).manifest();
        var descriptor = new YamlSkillManifest.InputBindingManifest();
        descriptor.setFrom("child_result"); descriptor.setSkill("default:expense-lookup"); descriptor.setPath("");
        var bindings = new LinkedHashMap<>(manifest.getOutputBindings()); bindings.put("/other",descriptor); manifest.setOutputBindings(bindings);
        var fields = new LinkedHashMap<>(LoomspanJacksonCodecs.defaults().schemaTree().convertValue(manifest.getOutputSchema().get("properties"), java.util.LinkedHashMap.class));
        var other = LoomspanJacksonCodecs.defaults().schemaTree().createObjectNode(); other.put("type", "string"); fields.put("other",other);
        setOutputSchemaField(manifest, "properties", LoomspanJacksonCodecs.defaults().schemaTree().valueToTree(fields)); setOutputSchemaField(manifest, "required", LoomspanJacksonCodecs.defaults().schemaTree().valueToTree(List.of("report","other")));
        return new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]),manifest,EXECUTION_CONFIGURATION);
    }

    private static YamlSkillDefinition forwardingDefinition(int maxSteps, boolean concurrent) {
        var manifest = definitionWithMaxSteps(maxSteps).manifest();
        manifest.setConcurrency(concurrent);
        var selector = new YamlSkillManifest.OutputFromManifest();
        selector.setSkill("default:invoice-parser");
        manifest.setOutputFrom(selector);
        return new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
    }

    @Test
    void capturesExactBindingAndRestoresReusedWorkerAfterSuccess() throws Exception {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan completedPlan = new ExecutionPlan(
                "completed", "default:root-visible-skill", Instant.parse("2026-03-15T12:00:00Z"), List.of());
        PlanningService planningService = new InitializingPlanningService(stateService, completedPlan);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-binding-success", "default:test-entry", 3);
        ExecutionBinding binding = TestExecutionBindings.missionBinding(session);
        ai.loomspan.internal.model.ModelInteraction model = request -> {
            assertThat(ExecutionBindingScope.requireCurrent()).isSameAs(binding);
            return new ai.loomspan.internal.model.ModelInteractionResult(
                    "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"done\"}",
                    Map.of(ai.loomspan.internal.core.ModelTraceContext.RESPONSE_ATTEMPT_CONTEXT_KEY,
                            request.traceContext().nextAttempt()));
        };

        try (ExecutorService missionExecutor = Executors.newSingleThreadExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);
            String response = ExecutionBindingScope.supplyWith(binding, () -> engine.executeMission(
                    session, definition(), "objective", null, model, List.of(), true, null));

            assertThat(response).isEqualTo("done");
            assertThat(missionExecutor.submit(ExecutionBindingScope::current).get(2, TimeUnit.SECONDS)).isEmpty();
        }
    }

    @Test
    void restoresReusedWorkerAfterStepModelFailure() throws Exception {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        PlanningService planningService = new InitializingPlanningService(stateService, singleTaskPlan());
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-binding-failure", "default:test-entry", 3);
        ExecutionBinding binding = TestExecutionBindings.missionBinding(session);
        ai.loomspan.internal.model.ModelInteraction model = request -> {
            ExecutionBinding workerBinding = ExecutionBindingScope.requireCurrent();
            assertThat(workerBinding).isNotSameAs(binding);
            assertThat(workerBinding.session()).isSameAs(binding.session());
            assertThat(workerBinding.mission()).isSameAs(binding.mission());
            assertThat(workerBinding.branch()).isNotSameAs(binding.branch());
            throw new IllegalStateException("step boom");
        };

        try (ExecutorService missionExecutor = Executors.newSingleThreadExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);
            assertThatThrownBy(() -> ExecutionBindingScope.runWith(binding, () -> engine.executeMission(
                    session, definition(), "objective", null, model,
                    List.of(tool("default:invoice-parser", "{}")), true, null)))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("step boom");
            assertThat(missionExecutor.submit(ExecutionBindingScope::current).get(2, TimeUnit.SECONDS)).isEmpty();
        }
    }

    @Test
    void rejectedStepLoopSubmissionLeavesSubmittingBindingUnchanged() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        PlanningService planningService = new InitializingPlanningService(stateService, singleTaskPlan());
        ExecutorService missionExecutor = mock(ExecutorService.class);
        RejectedExecutionException rejection = new RejectedExecutionException("rejected");
        when(missionExecutor.submit(any(Callable.class))).thenThrow(rejection);
        StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-binding-rejected", "default:test-entry", 3);
        ExecutionBinding binding = TestExecutionBindings.missionBinding(session);

        ExecutionBindingScope.runWith(binding, () -> {
            assertThatThrownBy(() -> engine.executeMission(
                    session, definition(), "objective", null, new SequenceChatClient(), List.of(), true, null))
                    .isSameAs(rejection);
            assertThat(ExecutionBindingScope.requireCurrent()).isSameAs(binding);
        });
        assertThat(binding.requireMission().lifecycle().state())
                .isEqualTo(ai.loomspan.internal.core.MissionLifecycle.State.CLOSED);
        assertThat(binding.requireMission().lifecycle().primaryCancellation().orElseThrow().cause()).isSameAs(rejection);
        assertThat(ExecutionBindingScope.current()).isEmpty();
    }

    @Test
    void stepLoopCallerInterruptionRestoresWorkerAndCallerBindings() throws Exception {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        PlanningService planningService = new InitializingPlanningService(stateService, singleTaskPlan());
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch exited = new CountDownLatch(1);
        AtomicReference<Throwable> callerFailure = new AtomicReference<>();
        AtomicReference<Optional<ExecutionBinding>> callerBindingAfter = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean callerInterruptedAfter = new java.util.concurrent.atomic.AtomicBoolean();
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-binding-caller-interrupt", "default:test-entry", 3);
        ExecutionBinding binding = TestExecutionBindings.missionBinding(session);
        ai.loomspan.internal.model.ModelInteraction model = request -> {
            ExecutionBinding workerBinding = ExecutionBindingScope.requireCurrent();
            assertThat(workerBinding.session()).isSameAs(binding.session());
            assertThat(workerBinding.mission()).isSameAs(binding.mission());
            assertThat(workerBinding.branch()).isNotSameAs(binding.branch());
            started.countDown();
            try {
                new CountDownLatch(1).await();
                throw new AssertionError("blocking step model returned");
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("step worker interrupted", ex);
            }
            finally {
                exited.countDown();
            }
        };

        try (ExecutorService missionExecutor = Executors.newSingleThreadExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(
                    stateService, planningService, missionExecutor, definition(), Duration.ofSeconds(30));
            Thread caller = Thread.ofPlatform().start(() -> {
                try {
                    ExecutionBindingScope.runWith(binding, () -> engine.executeMission(
                            session, definition(), "objective", null, model,
                            List.of(tool("default:invoice-parser", "{}")), true, null));
                }
                catch (Throwable failure) {
                    callerFailure.set(failure);
                    callerInterruptedAfter.set(Thread.currentThread().isInterrupted());
                }
                finally {
                    callerBindingAfter.set(ExecutionBindingScope.current());
                }
            });

            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            caller.interrupt();
            caller.join(TimeUnit.SECONDS.toMillis(2));
            assertThat(caller.isAlive()).isFalse();
            assertThat(exited.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(callerFailure.get()).isInstanceOf(LoomspanMissionTimeoutException.class);
            assertThat(callerInterruptedAfter).isTrue();
            assertThat(callerBindingAfter.get()).isEmpty();
            assertThat(missionExecutor.submit(ExecutionBindingScope::current).get(2, TimeUnit.SECONDS)).isEmpty();
        }
    }

    @Test
    void recordsStepModelFailureBeforeItsModelFrameCloses() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        PlanningService planningService = new InitializingPlanningService(stateService, singleTaskPlan());
        SequenceChatClient chatClient = new SequenceChatClient();
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-model-failure", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);
            assertThatThrownBy(() -> executeMission(engine, session, definition(), chatClient,
                    List.of(tool("default:invoice-parser", "unused"))))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("No more queued chat responses");
        }

        List<TraceRecord> records = readRecords(session);
        TraceRecord error = records.stream()
                .filter(record -> record.recordType() == TraceRecordType.ERROR_RECORDED)
                .findFirst()
                .orElseThrow();
        TraceRecord modelClose = records.stream()
                .filter(record -> record.recordType() == TraceRecordType.FRAME_CLOSED)
                .filter(record -> record.frameType() == TraceFrameType.MODEL_CALL)
                .findFirst()
                .orElseThrow();
        assertThat(error.frameType()).isEqualTo(TraceFrameType.MODEL_CALL);
        assertThat(error.frameId()).isEqualTo(modelClose.frameId());
        assertThat(error.sequence()).isLessThan(modelClose.sequence());
        assertThat(error.data().path("diagnostics")).hasSize(1);
    }

    @Test
    void assignedInabilityStopsBeforeInvokingOrAdmittingLaterTasks() {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var plan = twoTaskPlan();
        var session = TestLoomspanSessions.withId("assigned-inability", "default:entry", 3);
        String response = "{\"stepAction\":\"CANNOT_COMPLETE\",\"reason\":\"  Required input is unavailable.  \"}";
        var model = new SequenceChatClient(response, response);
        var calls = new AtomicInteger();
        var capability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), List.of(),
                (arguments, taskId, sources) -> { calls.incrementAndGet(); return "unexpected"; });

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThatThrownBy(() -> executeMission(engine(state, new InitializingPlanningService(state, plan), executor),
                    session, definition(), model, List.of(capability, tool("default:expense-lookup", "unused"))))
                    .isInstanceOf(PlannerInabilityException.class)
                    .hasMessage("  Required input is unavailable.  ");
        }

        assertThat(calls).hasValue(0);
        assertThat(model.systemMessagesSeen()).hasSize(1);
        assertThat(session.getExecutionPlanSnapshot().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.FAILED, PlanTaskStatus.PENDING);
        assertThat(readRecords(session).stream().filter(record -> record.recordType() == TraceRecordType.STEP_STARTED))
                .singleElement().satisfies(record -> assertThat(record.metadata()).containsEntry("assignedTaskId", "t-1"));
        TraceRecord failure = assertStepInabilityTrace(readRecords(session), response, "  Required input is unavailable.  ", 1);
        assertThat(failure.data().path("assignedTaskId").asString()).isEqualTo("t-1");
        assertThat(failure.data().path("capabilityName").asString()).isEqualTo("default:invoice-parser");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void malformedInabilityUsesOnlyExistingActionCorrection(boolean synthesis) {
        String reason = " \tA missing result.\r\n雪 ";
        String corrected = " \r\n" + "```" + "json\r\n"
                + inabilityAction(reason) + "\r\n" + "```" + "\r\n ";
        for (String rejected : List.of(
                "{\"stepAction\":\"CANNOT_COMPLETE\"}",
                "{\"stepAction\":\"CANNOT_COMPLETE\",\"reason\":null}",
                "{\"stepAction\":\"CANNOT_COMPLETE\",\"reason\":5}",
                "{\"stepAction\":\"CANNOT_COMPLETE\",\"reason\":{}}",
                "{\"stepAction\":\"CANNOT_COMPLETE\",\"reason\":\" \\t\\n\"}",
                "{\"stepAction\":\"CANNOT_COMPLETE\",\"reason\":\"why\",\"taskId\":null}",
                "{\"stepAction\":\"CANNOT_COMPLETE\",\"reason\":\"why\",\"toolName\":null}",
                "{\"stepAction\":\"CANNOT_COMPLETE\",\"reason\":\"why\",\"toolArguments\":null}",
                "{\"stepAction\":\"CANNOT_COMPLETE\",\"reason\":\"why\",\"finalResponse\":null}",
                "{\"stepAction\":\"CANNOT_COMPLETE\",\"reason\":\"why\",\"extra\":null}",
                "{\"stepAction\":\"CANNOT_COMPLETE\",\"reason\":\"first\",\"reason\":\"second\"}",
                "{\"stepAction\":\"CANNOT_COMPLETE\",\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"success\"}",
                "{\"stepAction\":\" CANNOT_COMPLETE \",\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"success\"}",
                "{\"stepAction\":2,\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"success\"}",
                "{\"stepAction\":\"2\",\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"success\"}",
                "{\"stepAction\":\"cannot_complete\",\"reason\":\"why\"}",
                "{\"stepAction\":\" CANNOT_COMPLETE \",\"reason\":\"why\"}",
                "{\"stepAction\":2,\"reason\":\"why\"}",
                "[{\"stepAction\":\"CANNOT_COMPLETE\",\"reason\":\"why\"}]",
                "{\"stepAction\":\"CANNOT_COMPLETE\",\"reason\":\"why\"} {}",
                "{\"stepAction\":\"CANNOT_COMPLETE\",\"reason\":\"why\"")) {
            for (boolean correct : List.of(false, true)) {
                var state = new DefaultExecutionStateService(FIXED_CLOCK);
                var plan = synthesis ? singleTaskPlan().updateTask("t-1", task -> task.complete("prior")) : singleTaskPlan();
                var session = TestLoomspanSessions.create(3, "default:root-visible-skill");
                var model = new SequenceChatClient(rejected, correct ? corrected : rejected);
                var calls = new AtomicInteger();
                var capability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), List.of(),
                        (arguments, taskId, sources) -> { calls.incrementAndGet(); return "unexpected"; });
                try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                    var failure = assertThatThrownBy(() -> executeMission(
                            engine(state, new InitializingPlanningService(state, plan), executor),
                            session, definition(), model, List.of(capability)));
                    if (correct) failure.isExactlyInstanceOf(PlannerInabilityException.class).hasMessage(reason);
                    else failure.isExactlyInstanceOf(IllegalStateException.class).hasMessageContaining("after 2 attempts");
                }
                assertThat(calls).hasValue(0);
                assertThat(model.systemMessagesSeen()).hasSize(2);
                assertThat(model.systemMessagesSeen().getLast()).contains("YOUR PREVIOUS ACTION WAS INVALID",
                        synthesis ? "FINAL_RESPONSE envelope" : "CALL_TOOL envelope", "CANNOT_COMPLETE");
                assertThat(CorrectionEvidenceFixtures.decodedStepCandidate(model.userMessagesSeen().getLast()))
                        .isEqualTo(rejected);
                var records = readRecords(session);
                assertThat(records).filteredOn(record -> record.recordType() == TraceRecordType.STEP_ACTION_REJECTED)
                        .hasSize(correct ? 1 : 2);
                assertThat(records).noneMatch(record -> record.recordType() == TraceRecordType.STEP_COMPLETED);
                if (correct) assertStepInabilityTrace(records, corrected, reason, 1);
                else assertThat(records).filteredOn(record -> record.recordType() == TraceRecordType.ERROR_RECORDED)
                        .singleElement().satisfies(failure -> {
                            assertThat(failure.data().path("classification").asString()).isEqualTo("TERMINAL");
                            assertThat(failure.data().has("kind")).isFalse();
                            assertThat(failure.data().path("diagnostics")).hasSize(1);
                        });
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ordinaryActionsKeepToleratingUnrelatedReasonProperties(boolean bare) {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var session = TestLoomspanSessions.create(3, "default:root-visible-skill");
        var model = new SequenceChatClient(
                "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"reason\":{\"other\":7}}",
                bare ? "{\"reason\":{\"other\":7}}"
                        : "{\"stepAction\":\"FINAL_RESPONSE\",\"reason\":{\"other\":7},\"finalResponse\":\"done\"}");
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(executeMission(engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor),
                    session, definition(), model, List.of(tool("default:invoice-parser", "success"))))
                    .isEqualTo(bare ? "{\"reason\":{\"other\":7}}" : "done");
        }
        assertThat(model.systemMessagesSeen()).hasSize(2);
        assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.ERROR_RECORDED);
    }

    @Test
    void synthesisInabilityPreservesCompletedWorkAndBypassesOutputAcceptance() {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var manifest = outputBindingDefinition(2, false).manifest();
        var scalar = LoomspanJacksonCodecs.defaults().schemaTree().createObjectNode(); scalar.put("type", "string");
        setOutputSchemaField(manifest, "properties", LoomspanJacksonCodecs.defaults().schemaTree().valueToTree(Map.of("report", scalar, "summary", scalar)));
        setOutputSchemaField(manifest, "required", LoomspanJacksonCodecs.defaults().schemaTree().valueToTree(List.of("report", "summary")));
        var regex = new YamlSkillManifest.RegexManifest(); regex.setPattern(".*GOOD.*");
        var linter = new YamlSkillManifest.LinterManifest(); linter.setType("regex"); linter.setMaxRetries(1); linter.setRegex(regex);
        manifest.setLinter(linter);
        var definition = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]),
                manifest, EXECUTION_CONFIGURATION,
                ai.loomspan.internal.runtime.evidence.TestEvidenceContracts.compiled(Map.of("report", "default:invoice-parser")));
        var session = TestLoomspanSessions.create(3, "default:root-visible-skill");
        var binding = TestExecutionBindings.missionBinding(session);
        String reason = "The source does not support the requested summary.";
        String response = inabilityAction(reason);
        var model = new SequenceChatClient(response);
        var calls = new AtomicInteger();
        var producer = new BoundCapability(directTool("default:invoice-parser", "unused").metadata(), List.of(),
                (arguments, taskId, sources) -> { calls.incrementAndGet(); return "retained"; });

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var engine = engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor, definition);
            assertThatThrownBy(() -> ExecutionBindingScope.supplyWith(binding,
                    () -> executeMission(engine, session, definition, model, List.of(producer))))
                    .isExactlyInstanceOf(PlannerInabilityException.class).hasMessage(reason);
        }

        assertThat(calls).hasValue(1);
        assertThat(model.systemMessagesSeen()).singleElement().satisfies(prompt -> assertThat(prompt).contains(
                "retained", "CANNOT_COMPLETE",
                "For FINAL_RESPONSE, apply these output binding rules inside finalResponse.\n"
                        + "Framework supplies these output destinations"));
        assertThat(binding.requireMission().completedTaskResults()).containsExactly(
                new MissionContext.CompletedTaskResult("t-1", "default:invoice-parser", "retained"));
        var records = readRecords(session);
        assertThat(records).filteredOn(record -> record.recordType() == TraceRecordType.STEP_STARTED).hasSize(2);
        assertThat(records).filteredOn(record -> record.recordType() == TraceRecordType.STEP_COMPLETED)
                .singleElement().satisfies(record -> assertThat(record.metadata()).containsEntry("assignedTaskId", "t-1"));
        assertThat(records).noneMatch(record -> Set.of(TraceRecordType.RESULT_ASSEMBLED, TraceRecordType.STRUCTURED_OUTPUT_RECORDED,
                TraceRecordType.LINTER_RECORDED, TraceRecordType.EVIDENCE_VALIDATION_PASSED,
                TraceRecordType.EVIDENCE_VALIDATION_FAILED, TraceRecordType.STEP_ACTION_REJECTED).contains(record.recordType()));
        assertThat(assertStepInabilityTrace(records, response, reason, 2).data().has("assignedTaskId")).isFalse();
    }

    @Test
    void inabilitySignalCaptureKeepsBoundedUtf8PrefixAndCompleteReason() {
        String prefix = "{\"stepAction\":\"CANNOT_COMPLETE\",\"reason\":\"";
        String reason = "雪".repeat(400_000);
        String response = prefix + reason + "\"}";
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var session = TestLoomspanSessions.create(3, "default:root-visible-skill");
        var model = new SequenceChatClient(response);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThatThrownBy(() -> executeMission(engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor),
                    session, definition(), model, List.of(tool("default:invoice-parser", "unused"))))
                    .isExactlyInstanceOf(PlannerInabilityException.class).hasMessage(reason);
        }
        var failure = readRecords(session).stream().filter(record -> record.recordType() == TraceRecordType.ERROR_RECORDED)
                .findFirst().orElseThrow();
        assertThat(failure.data().path("exceptionMessage").asString()).isEqualTo(reason);
        var signal = failure.data().path("diagnostics").get(1);
        int limit = 1024 * 1024;
        assertThat(signal.path("captureLimitBytes").asInt()).isEqualTo(limit);
        assertThat(signal.path("truncated").asBoolean()).isTrue();
        assertThat(signal.path("text").asString()).isEqualTo(prefix + "雪".repeat((limit - prefix.length()) / 3));
    }

    @Test
    void executesNewlyUnblockedTasksAcrossMultipleSteps() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = twoTaskPlan();
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{"rawText":"INV-1"}}
                """,
                """
                {"stepAction":"CALL_TOOL","taskId":"t-2","toolName":"default:expense-lookup","toolArguments":{"invoiceId":"INV-1"}}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Mission complete"}
                """);

        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-1", "default:test-entry", 3);
        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);

            String response = executeMission(
                    engine,
                    session,
                    definition(),
                    chatClient,
                    List.of(tool("default:invoice-parser", "{\"vendor\":\"Acme\"}"), tool("default:expense-lookup", "{\"matches\":[]}")));

            assertThat(response).isEqualTo("Mission complete");
        }

        ExecutionPlan finalPlan = session.getExecutionPlanSnapshot();
        assertThat(finalPlan.tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.COMPLETED, PlanTaskStatus.COMPLETED);
        assertThat(chatClient.systemMessagesSeen()).hasSize(3);
        assertThat(chatClient.systemMessagesSeen().get(1)).contains("ASSIGNED TASK", "ID: t-2");
        assertThat(chatClient.systemMessagesSeen().get(1)).doesNotContain("t-2: Look up expenses (waiting on: t-1)");
        List<TraceRecord> records = readRecords(session);
        assertThat(records.stream().filter(record -> record.recordType() == TraceRecordType.STEP_STARTED)).hasSize(3);
        assertThat(records.stream().filter(record -> record.recordType() == TraceRecordType.STEP_COMPLETED)).hasSize(3);
        assertThat(records).noneMatch(record -> record.recordType() == TraceRecordType.STEP_FAILED);
    }

    @Test
    void retriesInvalidActionBeforeProceeding() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = singleTaskPlan();
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Too early"}
                """,
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{"rawText":"INV-1"}}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Finished"}
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-retry", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            YamlSkillDefinition definition = definitionWithPrompt();
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor, definition);

            String response = executeMission(
                    engine,
                    session,
                    definition,
                    chatClient,
                    List.of(tool("default:invoice-parser", "{\"vendor\":\"Acme\"}")));

            assertThat(response).isEqualTo("Finished");
        }

        List<TraceRecord> records = readRecords(session);
        assertThat(records).anyMatch(record -> record.recordType() == TraceRecordType.STEP_ACTION_REJECTED);
        assertThat(chatClient.systemMessagesSeen()).hasSize(3);
        assertThat(chatClient.systemMessagesSeen().get(1))
                .contains("YOUR PREVIOUS ACTION WAS INVALID")
                .containsOnlyOnce("STEP_PROMPT_SENTINEL");
        assertThat(chatClient.userMessagesSeen().get(1))
                .contains("Step-action validation failed", "Task 't-1' is assigned", "Too early")
                .doesNotContain("Parser reason", "JSON parsing failed");
    }

    @Test
    void syntheticTrailingBraceRecoveryReplaysShortAndLongCandidatesWithoutRejectedToolCalls()
    {
        // Self-contained synthetic fixtures reproduce the captured defect shape; they are not live captures.
        for (int payloadSize : List.of(5, 16_000))
        {
            String payload = payloadSize > 8192 ? CorrectionEvidenceFixtures.equipmentComparison("TAIL_SENTINEL")
                    : "short \ud83d\ude80TAIL_SENTINEL";
            String valid = LoomspanJacksonCodecs.defaults().planningJson().writeValueAsString(Map.of(
                    "stepAction", "CALL_TOOL", "taskId", "t-1", "toolName", "default:invoice-parser",
                    "toolArguments", Map.of("rawText", payload)));
            String rejected = valid + "}";
            DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
            PlanningService planningService = new InitializingPlanningService(stateService, singleTaskPlan());
            SequenceChatClient chatClient = new SequenceChatClient(rejected, valid,
                    "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"Finished\"}");
            AtomicInteger calls = new AtomicInteger();
            BoundCapability countedTool = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                    (arguments, taskId, sourceResults) -> {
                        assertThat(chatClient.systemMessagesSeen()).hasSize(2);
                        calls.incrementAndGet();
                        assertThat(arguments).containsEntry("rawText", payload);
                        return "parsed";
                    });
            LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                    "synthetic-brace-" + payloadSize, "default:test-entry", 3);
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor())
            {
                StepLoopMissionExecutionEngine engine = engine(stateService, planningService, executor, definitionWithPrompt());
                assertThat(executeMission(engine, session, definitionWithPrompt(), chatClient, List.of(countedTool)))
                        .isEqualTo("Finished");
            }
            assertThat(calls).hasValue(1);
            assertThat(chatClient.systemMessagesSeen().get(1))
                    .contains("one complete corrected action", "CALL_TOOL envelope", "STEP_PROMPT_SENTINEL")
                    .doesNotContain("Do NOT call any tool");
            String evidence = chatClient.userMessagesSeen().get(1);
            assertThat(evidence).startsWith(chatClient.userMessagesSeen().getFirst())
                    .contains("TAIL_SENTINEL", "Unexpected close marker", "Parser reason")
                    .doesNotContain("at ai.loomspan", "java.lang", "configuration");
            assertThat(CorrectionEvidenceFixtures.decodedStepCandidate(evidence)).isEqualTo(rejected);
        }
    }

    @Test
    void repeatedSyntheticMalformedActionsExhaustOneRetryWithoutToolExecution()
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        PlanningService planningService = new InitializingPlanningService(stateService, singleTaskPlan());
        String malformed = CorrectionEvidenceFixtures.equipmentComparison("MALFORMED") + "}";
        SequenceChatClient chatClient = new SequenceChatClient(malformed, malformed);
        AtomicInteger calls = new AtomicInteger();
        BoundCapability countedTool = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> { calls.incrementAndGet(); return "unexpected"; });
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("brace-exhaustion", "default:test-entry", 3);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, executor, definition());
            assertThatThrownBy(() -> executeMission(engine, session, definition(), chatClient, List.of(countedTool)))
                    .hasMessageContaining("failed to produce a valid step action after 2 attempts");
        }
        assertThat(calls).hasValue(0);
        assertThat(chatClient.systemMessagesSeen()).hasSize(2);
        assertThat(CorrectionEvidenceFixtures.decodedStepCandidate(chatClient.userMessagesSeen().get(1))).isEqualTo(malformed);
        assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.STEP_COMPLETED);
    }

    @Test
    void invalidCorrectedToolIdentityStillExhaustsWithoutExecution() {
        for (String invalidField : List.of("taskId", "toolName")) {
            DefaultExecutionStateService state = new DefaultExecutionStateService(FIXED_CLOCK);
            PlanningService planning = new InitializingPlanningService(state, singleTaskPlan());
            String rejected = CorrectionEvidenceFixtures.equipmentComparison("IDENTITY_REJECTED") + "}";
            Map<String, Object> action = new java.util.LinkedHashMap<>(Map.of("stepAction", "CALL_TOOL",
                    "taskId", "t-1", "toolName", "default:invoice-parser", "toolArguments", Map.of("rawText", "INV-1")));
            action.put(invalidField, invalidField.equals("toolName") ? "default:unassigned" : "unassigned");
            SequenceChatClient client = new SequenceChatClient(rejected,
                    LoomspanJacksonCodecs.defaults().planningJson().writeValueAsString(action));
            AtomicInteger toolCalls = new AtomicInteger();
            BoundCapability countedTool = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                    (arguments, taskId, sourceResults) -> { toolCalls.incrementAndGet(); return "unexpected"; });
            LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("invalid-corrected-" + invalidField, "default:test-entry", 3);
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                StepLoopMissionExecutionEngine engine = engine(state, planning, executor, definition());
                assertThatThrownBy(() -> executeMission(engine, session, definition(), client, List.of(countedTool)))
                        .hasMessageContaining("Step action validation exhausted");
            }
            assertThat(toolCalls).hasValue(0);
            assertThat(client.userMessagesSeen()).hasSize(2);
            assertThat(CorrectionEvidenceFixtures.decodedStepCandidate(client.userMessagesSeen().get(1))).isEqualTo(rejected);
            assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.STEP_COMPLETED);
        }
    }

    @Test
    void stepLoopIncludesSkillPromptInStepAndFinalResponsePrompts() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = singleTaskPlan();
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{"rawText":"INV-1"}}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Finished"}
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-prompt", "default:test-entry", 3);
        YamlSkillDefinition definition = definitionWithPrompt();

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor, definition);

            String response = executeMission(
                    engine,
                    session,
                    definition,
                    chatClient,
                    List.of(tool("default:invoice-parser", "{\"vendor\":\"Acme\"}")));

            assertThat(response).isEqualTo("Finished");
        }

        assertThat(chatClient.systemMessagesSeen()).hasSize(2);
        assertThat(chatClient.systemMessagesSeen()).allSatisfy(prompt -> assertThat(prompt)
                .startsWith("STEP_PROMPT_SENTINEL"));
        assertThat(chatClient.systemMessagesSeen().getFirst())
                .contains("You are executing one coordinator-assigned task");
        assertThat(chatClient.systemMessagesSeen().getLast())
                .contains("You are executing a planned mission step by step.");

    }

    @Test
    void retriesMissingActionFieldBeforeProceeding() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = singleTaskPlan();
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{"rawText":"INV-1"}}
                """,
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{"rawText":"INV-1"}}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Finished"}
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-missing-action", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);

            String response = executeMission(
                    engine,
                    session,
                    definition(),
                    chatClient,
                    List.of(tool("default:invoice-parser", "{\"vendor\":\"Acme\"}")));

            assertThat(response).isEqualTo("Finished");
        }

        List<TraceRecord> records = readRecords(session);
        assertThat(records).anyMatch(record -> record.recordType() == TraceRecordType.STEP_ACTION_REJECTED
                && String.valueOf(record.metadata().get("reason")).contains("Step action type"));
        assertThat(chatClient.systemMessagesSeen()).hasSize(3);
    }

    @Test
    void surfacesToolFailureAsExplicitTerminalFailure() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = new ExecutionPlan(
                "plan-failure",
                "default:root-visible-skill",
                Instant.parse("2026-03-15T12:00:00Z"),
                PlanStatus.VALID,
                List.of(
                        new PlanTask("t-1", "Parse invoice", PlanTaskStatus.PENDING,
                                "default:invoice-parser", "Parse invoice", List.of(), List.of("parsed"), "batch", null),
                        new PlanTask("t-2", "Parse another invoice", PlanTaskStatus.PENDING,
                                "default:invoice-parser", "Parse another invoice", List.of(), List.of("parsed"), "batch", null)));
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{"rawText":"INV-1"}}
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-failure", "default:test-entry", 3);
        IllegalStateException expectedFailure = new IllegalStateException("parser exploded");
        BoundCapability failingCapability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> {
                    throw expectedFailure;
                });

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);

            assertThatThrownBy(() -> executeMission(
                    engine,
                    session,
                    definitionWithConcurrency(false),
                    chatClient,
                    List.of(failingCapability)))
                    .isSameAs(expectedFailure);
        }

        List<TraceRecord> records = readRecords(session);
        assertThat(session.getExecutionPlanSnapshot().status()).isEqualTo(PlanStatus.STALE);
        assertThat(session.getExecutionPlanSnapshot().findTask("t-1").orElseThrow().status())
                .isEqualTo(PlanTaskStatus.FAILED);
        assertThat(session.getExecutionPlanSnapshot().findTask("t-2").orElseThrow().status())
                .isEqualTo(PlanTaskStatus.PENDING);
        assertThat(records.stream().filter(record -> record.recordType() == TraceRecordType.STEP_FAILED))
                .singleElement()
                .satisfies(record -> assertThat(record.metadata().get("failureId")).isNotNull());
        assertThat(records).noneMatch(record -> record.recordType() == TraceRecordType.STEP_COMPLETED);
        assertThat(records).noneMatch(record -> record.recordType() == TraceRecordType.ERROR_RECORDED
                && String.valueOf(record.data()).contains("deadlock"));
    }

    @Test
    void surfacesModelFailureAsExplicitTerminalFailure() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        PlanningService planningService = new InitializingPlanningService(stateService, singleTaskPlan());
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-model-failure", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);
            assertThatThrownBy(() -> executeMission(engine, session, definition(), new SequenceChatClient(),
                    List.of(tool("default:invoice-parser", "unused"))))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("No more queued chat responses");
        }

        List<TraceRecord> records = readRecords(session);
        assertThat(records.stream().filter(record -> record.recordType() == TraceRecordType.STEP_FAILED)).hasSize(1);
        assertThat(records).noneMatch(record -> record.recordType() == TraceRecordType.STEP_COMPLETED);
        assertThat(records.stream().filter(record -> record.recordType() == TraceRecordType.FRAME_CLOSED)
                .filter(record -> record.frameType() == TraceFrameType.STEP_EXECUTION))
                .allSatisfy(record -> assertThat(record.metadata()).containsEntry("status", "failed"));
    }

    @Test
    void retriesFinalResponseUntilOutputSchemaPasses() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = singleTaskPlan().updateTask("t-1", task -> task.complete("parsed"));
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"plain text"}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"{\\\"result\\\":\\\"Finished\\\"}"}
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-schema", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(
                    stateService,
                    planningService,
                    missionExecutor,
                    definitionWithOutputSchema());

            String response = executeMission(
                    engine,
                    session,
                    definitionWithOutputSchema(),
                    chatClient,
                    List.of(tool("default:invoice-parser", "{\"vendor\":\"Acme\"}")));

            assertThat(response).isEqualTo("{\"result\":\"Finished\"}");
        }

        assertThat(session.getLastOutputSchemaOutcome()).isPresent();
        assertThat(session.getLastOutputSchemaOutcome().orElseThrow().status()).isEqualTo(OutputSchemaOutcomeStatus.PASSED);
        assertThat(chatClient.systemMessagesSeen()).hasSize(2);
        assertThat(chatClient.systemMessagesSeen().get(1) + chatClient.userMessagesSeen().get(1)).contains("Final response violates output_schema");
    }

    @Test
    void largeFinalSchemaRetriesReplaceCandidateAndRetainCompletedEvidence() {
        for (boolean pass : List.of(true, false)) {
            DefaultExecutionStateService state = new DefaultExecutionStateService(FIXED_CLOCK);
            ExecutionPlan plan = singleTaskPlan();
            PlanningService planning = new InitializingPlanningService(state, plan);
            YamlSkillDefinition baseDefinition = definitionWithOutputSchema();
            YamlSkillManifest manifest = baseDefinition.manifest();
            manifest.setOutputSchemaMaxRetries(2);
            YamlSkillDefinition definition = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", baseDefinition.resource(), manifest, baseDefinition.executionConfiguration());
            String first = finalEnvelope(CorrectionEvidenceFixtures.equipmentComparison("FINAL_ONE"));
            String second = finalEnvelope(CorrectionEvidenceFixtures.equipmentComparison("FINAL_TWO"));
            String terminal = finalEnvelope(pass ? "{\"result\":\"Finished\"}"
                    : CorrectionEvidenceFixtures.equipmentComparison("FINAL_TERMINAL"));
            SequenceChatClient client = new SequenceChatClient(
                    "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{\"rawText\":\"INV-1\"}}",
                    first, second, terminal);
            AtomicInteger toolCalls = new AtomicInteger();
            BoundCapability tool = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                    (arguments, taskId, sourceResults) -> { toolCalls.incrementAndGet(); return "AUTHORITATIVE_RESULT"; });
            LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("large-final-" + pass, "default:test-entry", 3);
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                StepLoopMissionExecutionEngine engine = engine(state, planning, executor, definition);
                if (pass) assertThat(executeMission(engine, session, definition, client, List.of(tool))).isEqualTo("{\"result\":\"Finished\"}");
                else assertThatThrownBy(() -> executeMission(engine, session, definition, client, List.of(tool)))
                        .hasMessageContaining("Final response validation exhausted");
            }
            assertThat(toolCalls).hasValue(1);
            assertThat(client.userMessagesSeen()).hasSize(4);
            assertThat(CorrectionEvidenceFixtures.decodedStepCandidate(client.userMessagesSeen().get(2))).isEqualTo(first);
            assertThat(CorrectionEvidenceFixtures.decodedStepCandidate(client.userMessagesSeen().get(3))).isEqualTo(second);
            assertThat(client.userMessagesSeen().get(3) + client.systemMessagesSeen().get(3))
                    .contains("AUTHORITATIVE_RESULT", "FINAL_RESPONSE envelope", "Final response violates output_schema")
                    .doesNotContain("FINAL_ONE");
            assertThat(session.getLastOutputSchemaOutcome().orElseThrow().status())
                    .isEqualTo(pass ? OutputSchemaOutcomeStatus.PASSED : OutputSchemaOutcomeStatus.EXHAUSTED);
            if (!pass) assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.STEP_COMPLETED
                    && "FINAL_RESPONSE".equals(record.metadata().get("stepAction")));
        }
    }

    @Test
    void completeStepCorrectionPropagatesContextLimitWithoutToolExecutionOrFallback() {
        DefaultExecutionStateService state = new DefaultExecutionStateService(FIXED_CLOCK);
        PlanningService planning = new InitializingPlanningService(state, singleTaskPlan());
        String rejected = CorrectionEvidenceFixtures.equipmentComparison("CONTEXT_LIMIT") + "}";
        IllegalStateException contextFailure = new IllegalStateException("context_length_exceeded: complete correction exceeds provider capacity");
        SequenceChatClient client = new SequenceChatClient(rejected);
        client.failureAfterResponses = contextFailure;
        AtomicInteger toolCalls = new AtomicInteger();
        BoundCapability tool = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> { toolCalls.incrementAndGet(); return "unexpected"; });
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-context-limit", "default:test-entry", 3);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(state, planning, executor, definitionWithPrompt());
            assertThatThrownBy(() -> executeMission(engine, session, definitionWithPrompt(), client, List.of(tool)))
                    .isSameAs(contextFailure);
        }
        assertThat(client.userMessagesSeen()).hasSize(2);
        assertThat(CorrectionEvidenceFixtures.decodedStepCandidate(client.userMessagesSeen().get(1))).isEqualTo(rejected);
        assertThat(toolCalls).hasValue(0);
        assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.STEP_COMPLETED);
        assertThat(readRecords(session)).anyMatch(record -> record.recordType() == TraceRecordType.STEP_FAILED);
    }

    private static String finalObjectEnvelope(String response) {
        return "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":" + response + "}";
    }

    private static String finalEnvelope(String response) {
        return LoomspanJacksonCodecs.defaults().planningJson().writeValueAsString(Map.of(
                "stepAction", "FINAL_RESPONSE", "finalResponse", response));
    }

    @Test
    void evidenceRetriesDoNotConsumeOutputSchemaRetryBudget() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = singleTaskPlan().updateTask("t-1", task -> task.complete("parsed"));
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":{"result":"Finished","reasoning":"unsupported"}}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":{"result":"Finished"}}
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-evidence", "default:test-entry", 3);
        ExecutionBinding binding = TestExecutionBindings.missionBinding(session);
        binding.requireMission().recordSuccessfulDirectSkill("default:invoice-parser");

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(
                    stateService,
                    planningService,
                    missionExecutor,
                    definitionWithOutputSchemaAndEvidenceContract());

            String response = ExecutionBindingScope.supplyWith(binding, () -> executeMission(
                    engine, session, definitionWithOutputSchemaAndEvidenceContract(), chatClient,
                    List.of(tool("default:invoice-parser", "{\"vendor\":\"Acme\"}"))));

            assertThat(response).isEqualTo("{\"result\":\"Finished\"}");
        }

        assertThat(session.getLastOutputSchemaOutcome()).isPresent();
        assertThat(session.getLastOutputSchemaOutcome().orElseThrow().attempt()).isEqualTo(1);
        assertThat(session.getLastOutputSchemaOutcome().orElseThrow().status()).isEqualTo(OutputSchemaOutcomeStatus.PASSED);
        assertThat(chatClient.systemMessagesSeen()).hasSize(2);
        assertThat(chatClient.systemMessagesSeen().get(1) + chatClient.userMessagesSeen().get(1))
                .contains("unsupported by gathered evidence")
                .contains("requires successful completion of 'default:expense-lookup'")
                .contains("successfully completed direct skills: [default:invoice-parser]");
        List<TraceRecord> evidenceRecords = new ArrayList<>();
        session.readTraceRecords(evidenceRecords::add);
        assertThat(evidenceRecords).filteredOn(record -> record.recordType() == TraceRecordType.EVIDENCE_VALIDATION_FAILED)
                .singleElement()
                .satisfies(record ->
                {
                    assertThat(record.data().path("requiredExpressions").path("reasoning").asText()).isEqualTo("default:expense-lookup");
                    assertThat(record.data().path("satisfiedSkills")).hasSize(1);
                    assertThat(record.data().path("issues").get(0).path("unsatisfiedRequirements")).hasSize(1);
                    assertThat(record.data().has("missingEvidence")).isFalse();
                });
    }

    @Test
    void finalOnlyModeWrapsBarePayloadAsFinalResponseEnvelope() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = singleTaskPlan().updateTask("t-1", task -> task.complete("parsed"));
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {
                  "result": "Finished"
                }
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-bare-final-payload", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(
                    stateService,
                    planningService,
                    missionExecutor,
                    definitionWithOutputSchema());

            String response = executeMission(
                    engine,
                    session,
                    definitionWithOutputSchema(),
                    chatClient,
                    List.of(tool("default:invoice-parser", "{\"vendor\":\"Acme\"}")));

            assertThat(response).isEqualTo("{\"result\":\"Finished\"}");
        }

        assertThat(readRecords(session)).anyMatch(record -> record.recordType() == TraceRecordType.STEP_ACTION_VALIDATED
                && "FINAL_RESPONSE".equals(String.valueOf(record.metadata().get("stepAction"))));
    }

    @Test
    void completedPlanRepairsInvalidCallToolByConstrainingPromptToFinalResponse() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = singleTaskPlan().updateTask("t-1", task -> task.complete("parsed"));
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{"rawText":"INV-1"}}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Finished"}
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-complete-plan-repair", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);

            String response = executeMission(
                    engine,
                    session,
                    definition(),
                    chatClient,
                    List.of(tool("default:invoice-parser", "{\"vendor\":\"Acme\"}")));

            assertThat(response).isEqualTo("Finished");
        }

        assertThat(chatClient.systemMessagesSeen()).hasSize(2);
        assertThat(chatClient.systemMessagesSeen().get(0) + chatClient.userMessagesSeen().get(0)).contains("All required plan tasks are already COMPLETE");
        assertThat(chatClient.systemMessagesSeen().get(1) + chatClient.userMessagesSeen().get(1))
                .contains("All required plan tasks are already completed. Return FINAL_RESPONSE or CANNOT_COMPLETE.")
                .contains("Return FINAL_RESPONSE if you can fulfill the objective");
        assertThat(readRecords(session)).anyMatch(record -> record.recordType() == TraceRecordType.STEP_ACTION_REJECTED
                && String.valueOf(record.metadata().get("reason")).contains("Return FINAL_RESPONSE or CANNOT_COMPLETE"));
    }

    @Test
    void retriesWhenConcreteToolSchemaRequiresMissingArguments() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = singleTaskPlan();
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{}}
                """,
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{"rawText":"INV-1"}}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Finished"}
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-schema-aware-tool-args", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);

            String response = executeMission(
                    engine,
                    session,
                    definition(),
                    chatClient,
                    List.of(toolWithSchema("default:invoice-parser", """
                            {
                              "type": "object",
                              "properties": {
                                "rawText": { "type": "string" }
                              },
                              "required": ["rawText"],
                              "additionalProperties": false
                            }
                            """, "{\"vendor\":\"Acme\"}")));

            assertThat(response).isEqualTo("Finished");
        }

        assertThat(chatClient.systemMessagesSeen()).hasSize(3);
        assertThat(chatClient.systemMessagesSeen().get(1) + chatClient.userMessagesSeen().get(1))
                .contains("required")
                .contains("rawText")
                .contains("YOUR PREVIOUS ACTION WAS INVALID");
    }

    @Test
    void retriesWhenToolArgumentsContainPlaceholderSentinelValues() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = singleTaskPlan();
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{"payload":"<canonical mission input>"}}
                """,
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{"payload":"INV-1"}}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Finished"}
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-placeholder-tool-args", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);

            String response = executeMission(
                    engine,
                    session,
                    definition(),
                    chatClient,
                    List.of(toolWithSchema("default:invoice-parser", """
                            {
                              "type": "object",
                              "properties": {
                                "payload": { "type": "string" }
                              },
                              "required": ["payload"],
                              "additionalProperties": false
                            }
                            """, "{\"vendor\":\"Acme\"}")));

            assertThat(response).isEqualTo("Finished");
        }

        assertThat(chatClient.systemMessagesSeen()).hasSize(3);
        assertThat(chatClient.systemMessagesSeen().get(1) + chatClient.userMessagesSeen().get(1))
                .contains("unresolved placeholder values")
                .contains("payload")
                .contains("YOUR PREVIOUS ACTION WAS INVALID");
    }

    @Test
    void retriesToolArgumentValidationWithVerboseGuidanceAfterFirstFailure() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = singleTaskPlan();
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{}}
                """,
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{"rawText":"INV-1"}}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Finished"}
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-verbose-retry", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);

            String response = executeMission(
                    engine,
                    session,
                    definition(),
                    chatClient,
                    List.of(toolWithContract("default:invoice-parser", """
                            {
                              "type": "object",
                              "properties": {},
                              "additionalProperties": true
                            }
                            """, """
                            {
                              "type": "object",
                              "properties": {
                                "rawText": { "type": "string" }
                              },
                              "required": ["rawText"],
                              "additionalProperties": false
                            }
                            """, "{\"vendor\":\"Acme\"}")));

            assertThat(response).isEqualTo("Finished");
        }

        assertThat(chatClient.systemMessagesSeen()).hasSize(3);
        assertThat(chatClient.systemMessagesSeen().get(0)).contains("At `$` (top level): Required fields: [rawText]");
        assertThat(chatClient.systemMessagesSeen().get(1))
                .contains("YOUR PREVIOUS ACTION WAS INVALID")
                .contains("At `$` (top level): Required fields: [rawText]")
                .contains("`$.rawText` must be a string");
        for (String assigned : chatClient.systemMessagesSeen().subList(0, 2)) {
            assertThat(assigned).contains("required unbound arguments at the top level: [\"rawText\"]",
                    "empty argument object is incomplete", "\"taskId\": \"t-1\"", "\"toolName\": \"default:invoice-parser\"")
                    .doesNotContain("The empty toolArguments object is illustrative only", "toolArguments: {} is valid");
        }
    }

    @Test
    void sendsAuthoredDescriptionsInCompactVerboseAndCorrectiveModelRequests() {
        for (boolean complex : List.of(false, true)) {
            String schema = complex ? """
                    {"type":"object","description":"Root meaning","properties":{
                      "optional":{"type":"object","description":"Optional container","properties":{
                        "rows":{"type":"array","description":"Rows","items":{"type":"object","description":"Each record",
                          "properties":{"literal.dot":{"type":"string","description":"Line one\\nLine two; `units`"}},
                          "required":["literal.dot"],"additionalProperties":{"type":"string","description":"Additional value"}}}},
                        "required":["rows"],"additionalProperties":false},
                      "count":{"type":"integer","description":"Number of records"}},
                     "required":["count"],"additionalProperties":false}
                    """ : """
                    {"type":"object","description":"Root meaning","properties":{
                      "count":{"type":"integer","description":"Number of records"}},
                     "required":["count"],"additionalProperties":false}
                    """;
            var validArguments = Map.<String, Object>of("count", 2);
            SequenceChatClient client = new SequenceChatClient(
                    "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}",
                    "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{\"count\":2}}",
                    "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"Finished\"}");
            AtomicInteger calls = new AtomicInteger();
            BoundCapability tool = new BoundCapability(toolWithSchema("default:invoice-parser", schema, "unused").metadata(), java.util.List.of(),
                    (arguments, taskId, sourceResults) -> {
                        assertThat(client.systemMessagesSeen()).hasSize(2);
                        assertThat(arguments).isEqualTo(validArguments);
                        calls.incrementAndGet();
                        return "accepted";
                    });
            var state = new DefaultExecutionStateService(FIXED_CLOCK);
            var planning = new InitializingPlanningService(state, singleTaskPlan());
            var session = ai.loomspan.internal.core.TestLoomspanSessions.withId("description-correction-" + complex, "default:test-entry", 3);
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                assertThat(executeMission(engine(state, planning, executor), session, definition(), "Supply records", null, client, List.of(tool)))
                        .isEqualTo("Finished");
            }
            assertThat(calls).hasValue(1);
            for (String system : client.systemMessagesSeen().subList(0, 2)) {
                assertThat(system).contains("Description at \"$\": \"Root meaning\"",
                        "Description at \"$.count\": \"Number of records\"", "Required fields: [count]");
                if (complex) assertThat(system).contains(
                        "Description at \"$.optional\": \"Optional container\"",
                        "Description at \"$.optional.rows\": \"Rows\"",
                        "Description at \"$.optional.rows[]\": \"Each record\"",
                        "Description at \"$.optional.rows[].*\": \"Additional value\"",
                        "Description at \"$.optional.rows[][\\\"literal.dot\\\"]\": \"Line one\\nLine two; `units`\"",
                        "Required child fields do not require an optional parent");
            }
            if (complex) assertThat(client.systemMessagesSeen().getFirst()).contains("`$.count` must be a integer");
            else assertThat(client.systemMessagesSeen().getFirst()).doesNotContain("`$.count` must be a integer");
            assertThat(client.systemMessagesSeen().get(1)).contains("YOUR PREVIOUS ACTION WAS INVALID", "`$.count` must be a integer");
            assertThat(client.systemMessagesSeen().getLast()).doesNotContain("Description at");
        }
    }

    @Test
    void preservesScopedGuidanceAndEvidenceThroughObjectBoundaryCorrection() {
        String schema = """
                {"type":"object","properties":{
                  "shipmentId":{"type":"string"},
                  "details":{"type":"object","properties":{"routingEvidence":{}},
                    "required":["routingEvidence"],"additionalProperties":true},
                  "closed":{"type":"object","additionalProperties":false}},
                 "required":["shipmentId","details"],"additionalProperties":false}
                """;
        var evidence = new java.util.LinkedHashMap<String, Object>();
        evidence.put("text", "unchanged evidence α");
        evidence.put("nullable", null);
        evidence.put("list", List.of("east", Map.of("quote", 73)));
        for (String invalidLocation : List.of("root", "closed")) {
            var validArguments = Map.<String, Object>of("shipmentId", "S-42",
                    "details", Map.of("routingEvidence", evidence, "unlisted", evidence));
            var invalidArguments = new java.util.LinkedHashMap<>(validArguments);
            if (invalidLocation.equals("root")) invalidArguments.put("forbidden", evidence);
            else invalidArguments.put("closed", Map.of("forbidden", evidence));
            String rejected = LoomspanJacksonCodecs.defaults().planningJson().writeValueAsString(Map.of(
                    "stepAction", "CALL_TOOL", "taskId", "t-1", "toolName", "default:invoice-parser", "toolArguments", invalidArguments));
            String valid = LoomspanJacksonCodecs.defaults().planningJson().writeValueAsString(Map.of(
                    "stepAction", "CALL_TOOL", "taskId", "t-1", "toolName", "default:invoice-parser", "toolArguments", validArguments));
            SequenceChatClient client = new SequenceChatClient(rejected, valid,
                    "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"Finished\"}");
            AtomicInteger calls = new AtomicInteger();
            BoundCapability tool = new BoundCapability(toolWithSchema("default:invoice-parser", schema, "unused").metadata(), java.util.List.of(),
                    (arguments, taskId, sourceResults) -> {
                        assertThat(client.systemMessagesSeen()).hasSize(2);
                        assertThat(arguments).isEqualTo(validArguments);
                        calls.incrementAndGet();
                        return "parsed";
                    });
            var state = new DefaultExecutionStateService(FIXED_CLOCK);
            var planning = new InitializingPlanningService(state, singleTaskPlan());
            var session = ai.loomspan.internal.core.TestLoomspanSessions.withId("scope-correction-" + invalidLocation, "default:test-entry", 3);
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                assertThat(executeMission(engine(state, planning, executor), session, definition(), "Route shipment", Map.of("evidence", evidence), client, List.of(tool)))
                        .isEqualTo("Finished");
            }
            assertThat(calls).hasValue(1);
            for (String system : client.systemMessagesSeen().subList(0, 2)) {
                assertThat(system).contains("At `$` (top level)", "Only these fields are allowed: [closed, details, shipmentId]",
                        "At `$.details`: Required fields: [routingEvidence]", "Additional fields are allowed with any JSON value",
                        "At `$.closed`", "Only these fields are allowed: []");
            }
            assertThat(CorrectionEvidenceFixtures.decodedStepCandidate(client.userMessagesSeen().get(1))).isEqualTo(rejected);
            assertThat(client.userMessagesSeen().get(1)).startsWith(client.userMessagesSeen().getFirst()).contains("unchanged evidence α", "nullable", "quote");
        }
    }

    @Test
    void usesCanonicalMissionInputForPlanningAndStepUserMessages() {
        String objective = "Execute YAML skill 'default:root-visible-skill' using the provided mission input object."
                + " Compare rootVisibleSkillArchive and retain the audit explanation.";
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = singleTaskPlan();
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{"rawText":"INV-7"}}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Finished"}
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-mission-input", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);

            String response = executeMission(
                    engine,
                    session,
                    definition(),
                    objective,
                    Map.of("invoiceId", "INV-7"),
                    chatClient,
                    List.of(tool("default:invoice-parser", "{\"vendor\":\"Acme\"}")));

            assertThat(response).isEqualTo("Finished");
        }

        assertThat(chatClient.userMessagesSeen()).isNotEmpty();
        assertThat(chatClient.userMessagesSeen().getFirst())
                .contains("Canonical mission input")
                .contains("\"invoiceId\" : \"INV-7\"");
        assertThat(chatClient.userMessagesSeen()).hasSize(2).allSatisfy(message -> {
            assertThat(message).contains(objective, "\"invoiceId\" : \"INV-7\"");
            assertThat(message.split("Canonical mission input:", -1)).hasSize(2);
        });
        assertThat(chatClient.systemMessagesSeen()).hasSize(2).allSatisfy(message ->
                assertThat(message).contains(objective).doesNotContain("Canonical mission input:"));
        assertThat(chatClient.systemMessagesSeen().getFirst()).contains("Do not call the parent mission skill");
        assertThat(chatClient.systemMessagesSeen().getLast()).contains("Do NOT call any tool");
    }

    @Test
    void stepLoopSendsAttachmentMediaOnExecutionSteps(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = singleTaskPlan();
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{"rawText":"INV-7"}}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Finished"}
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-attachment", "default:root-visible-skill", 3);
        var binding = TestExecutionBindings.missionBinding(session);
        var vfs = new ai.loomspan.internal.vfs.SessionLocalVirtualFileSystem(directory);
        var resource = ExecutionBindingScope.callWith(binding, () ->
                vfs.register(session, imageResource("ticket.jpg", "SECRET_IMAGE_BYTES"), "/image"));
        var worker = new AtomicReference<ai.loomspan.internal.core.MissionContext>();
        var originalTool = tool("default:invoice-parser", "{\"vendor\":\"Acme\"}");
        var observingTool = new BoundCapability(originalTool.metadata(), List.of(), (arguments, taskId, sources) -> {
            var parent = ExecutionBindingScope.requireCurrent();
            var child = new ai.loomspan.internal.core.MissionContext(session, "default:invoice-parser", taskId, parent.requireMission());
            worker.set(child);
            try (var childExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
                var work = new ai.loomspan.internal.runtime.MissionWorkExecutor(stateService, Duration.ofSeconds(5),
                        childExecutor, new NoOpSessionUsageService());
                return ExecutionBindingScope.supplyWith(parent.withMission(child), () ->
                        work.execute(session, "default:invoice-parser", () -> "{\"vendor\":\"Acme\"}"));
            }
        });

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = new StepLoopMissionExecutionEngine(planningService, stateService,
                    Duration.ofSeconds(5), missionExecutor, new NoOpSessionUsageService(),
                    new ai.loomspan.internal.runtime.attachment.DefaultMissionInputMaterializer(new ai.loomspan.internal.vfs.DefaultRefResolver(vfs)));

            String response = ExecutionBindingScope.supplyWith(binding, () -> executeMission(
                    engine,
                    session,
                    attachmentDefinition(),
                    "Extract ticket",
                    Map.of("image", resource),
                    chatClient,
                    List.of(observingTool)));

            assertThat(response).isEqualTo("Finished");
        }

        assertThat(chatClient.userMediaSeen()).hasSize(2);
        assertThat(worker.get()).isNotSameAs(binding.requireMission());
        assertThat(worker.get().lifecycle().resourcesEligible()).isFalse();
        assertStepAttachmentRecord(session, "/image", resource.getDescription());
        assertThat(chatClient.userMediaSeen()).allSatisfy(media -> assertThat(media.mimeType().toString()).isEqualTo("image/jpeg"));
        assertThat(chatClient.userMessagesSeen()).hasSize(2);
        assertThat(chatClient.userMessagesSeen()).allSatisfy(message -> assertThat(message)
                .contains("\"attachment\" : true", "\"contentType\" : \"image/jpeg\"")
                .doesNotContain("SECRET_IMAGE_BYTES")
                .doesNotContain("ByteArrayResource"));
    }

    @Test
    void stepAttachmentsAreRecordedBeforePlanningAndSurviveItsFailure() {
        for (boolean reference : List.of(false, true)) {
            var state = new DefaultExecutionStateService(FIXED_CLOCK);
            var planning = mock(PlanningService.class);
            var session = TestLoomspanSessions.withId("step-attachments-planning-" + reference, "default:root-visible-skill", 3);
            var resource = imageResource(null, "SECRET_IMAGE_BYTES");
            var modelCalls = new AtomicInteger();
            ai.loomspan.internal.model.ModelInteraction model = request -> { modelCalls.incrementAndGet(); throw new AssertionError("model called"); };
            var failure = new IllegalStateException("planning failed after attachment read");
            when(planning.initializePlan(eq(session), any(), any(), any(), eq(model), any())).thenAnswer(invocation -> {
                var record = assertStepAttachmentRecord(session, "/image", reference ? "ref://ticket.jpg" : "resource");
                assertThat(record.data().path("attachments").get(0).path("name").isNull()).isTrue();
                throw failure;
            });
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var materializer = new ai.loomspan.internal.runtime.attachment.DefaultMissionInputMaterializer((value, current) -> resource);
                var engine = new StepLoopMissionExecutionEngine(planning, state, Duration.ofSeconds(5), executor,
                        new NoOpSessionUsageService(), materializer);
                assertThatThrownBy(() -> executeMission(engine, session, attachmentDefinition(), "inspect",
                        Map.of("image", reference ? "ref://ticket.jpg" : resource), model, List.of())).isSameAs(failure);
            }
            assertStepAttachmentRecord(session, "/image", reference ? "ref://ticket.jpg" : "resource");
            assertThat(modelCalls).hasValue(0);
        }
    }

    @Test
    void stepMaterializationFailureDoesNotRecordDescriptorsOrInvokePlanningOrModel() {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var planning = mock(PlanningService.class);
        var session = TestLoomspanSessions.withId("step-attachments-invalid", "default:root-visible-skill", 3);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var engine = engine(state, planning, executor, attachmentDefinition());
            assertThatThrownBy(() -> executeMission(engine, session, attachmentDefinition(), "inspect",
                    Map.of("image", new org.springframework.core.io.InputStreamResource(new java.io.ByteArrayInputStream(new byte[]{1, 2, 3}))),
                    request -> { throw new AssertionError("invalid attachment must not invoke model"); }, List.of()))
                    .isInstanceOf(ai.loomspan.api.SkillInputValidationException.class);
        }
        assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.FRAME_METADATA_RECORDED);
        org.mockito.Mockito.verifyNoInteractions(planning);
    }

    @Test
    void stepUnreadableAndOversizedDocumentsPreventPlanningModelAndSuccessfulDescriptors() {
        for (boolean unreadable : List.of(true, false)) for (boolean reference : List.of(true, false)) {
            var state = new DefaultExecutionStateService(FIXED_CLOCK);
            var planning = mock(PlanningService.class);
            var session = TestLoomspanSessions.withId("step-document-read-failure-" + unreadable + reference, "default:root-visible-skill", 3);
            var manifest = attachmentDefinition().manifest();
            manifest.setInputSchema(LoomspanJacksonCodecs.defaults().schemaTree().readTree("""
                    {"type":"object","properties":{"document":{"type":"string","x-loomspan-attachment":true}},"required":["document"]}
                    """));
            var definition = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
            var readFailure = new java.io.IOException("document stream cannot open");
            var bytesRead = new AtomicInteger(); var opens = new AtomicInteger(); var closed = new AtomicBoolean();
            var resource = new org.springframework.core.io.AbstractResource() {
                @Override public String getDescription() { return "repeatable document"; }
                @Override public String getFilename() { return "document.pdf"; }
                @Override public java.io.InputStream getInputStream() throws java.io.IOException {
                    opens.incrementAndGet();
                    if (unreadable) throw readFailure;
                    return new java.io.ByteArrayInputStream(new byte[65536]) {
                        @Override public synchronized int read(byte[] bytes, int offset, int length) {
                            int count = super.read(bytes, offset, length);
                            if (count > 0) bytesRead.addAndGet(count);
                            return count;
                        }
                        @Override public void close() { closed.set(true); }
                    };
                }
            };
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var materializer = new ai.loomspan.internal.runtime.attachment.DefaultMissionInputMaterializer((value, current) -> resource,
                        new SkillInputContractResolver(), org.springframework.util.unit.DataSize.ofBytes(16));
                var engine = new StepLoopMissionExecutionEngine(planning, state, Duration.ofSeconds(5), executor,
                        new NoOpSessionUsageService(), materializer);
                var failure = org.assertj.core.api.Assertions.catchThrowable(() -> executeMission(engine, session, definition, "inspect",
                        Map.of("document", reference ? "ref://document.pdf" : resource),
                        request -> { throw new AssertionError("failed materialization must prevent model invocation"); }, List.of()));
                assertThat(failure).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("/document");
                if (unreadable) assertThat(failure.getCause()).isSameAs(readFailure);
                else {
                    assertThat(failure).hasMessageContaining("configured limit of 16 bytes");
                    assertThat(bytesRead).hasValue(17);
                    assertThat(closed).isTrue();
                }
                assertThat(opens).hasValue(1);
            }
            org.mockito.Mockito.verifyNoInteractions(planning);
            assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.FRAME_METADATA_RECORDED);
        }
    }

    @Test
    void stepPreservesMultipleNestedReferenceAndDirectAttachmentAssociations() {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var manifest = attachmentDefinition().manifest();
        manifest.setInputSchema(LoomspanJacksonCodecs.defaults().schemaTree().readTree("""
                {"type":"object","properties":{"files":{"type":"object","additionalProperties":{
                  "type":"array","items":{"type":"string","x-loomspan-attachment":true}}}}}
                """));
        var definition = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
        var direct = imageResource(null, "direct bytes");
        var resolved = imageResource("ref.jpg", "reference bytes");
        var session = TestLoomspanSessions.withId("step-attachments-multiple", "default:root-visible-skill", 3);
        var complete = singleTaskPlan().updateTask("t-1", task -> task.complete("done"));
        var calls = new AtomicInteger();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var engine = new StepLoopMissionExecutionEngine(new InitializingPlanningService(state, complete), state,
                    Duration.ofSeconds(5), executor, new NoOpSessionUsageService(),
                    new ai.loomspan.internal.runtime.attachment.DefaultMissionInputMaterializer((value, current) -> resolved));
            var result = executeMission(engine, session, definition, "inspect",
                    Map.of("files", Map.of("a/b~c", List.of("ref://ref.jpg", direct))), request -> {
                        calls.incrementAndGet();
                        assertThat(request.input().attachments()).extracting(ai.loomspan.internal.runtime.attachment.LoomspanAttachment::resource)
                                .containsExactly(resolved, direct);
                        assertThat(request.input().attachments()).extracting(ai.loomspan.internal.runtime.attachment.LoomspanAttachment::fieldPath)
                                .containsExactly("/files/a~1b~0c/0", "/files/a~1b~0c/1");
                        var records = readRecords(session).stream().filter(record -> record.recordType() == TraceRecordType.FRAME_METADATA_RECORDED).toList();
                        assertThat(records).hasSize(1);
                        assertThat(records.getFirst().data().path("attachments").size()).isEqualTo(2);
                        assertThat(records.getFirst().data().path("attachments").get(0).path("source").asText()).isEqualTo("ref://ref.jpg");
                        assertThat(records.getFirst().data().path("attachments").get(1).path("name").isNull()).isTrue();
                        return ai.loomspan.internal.model.ModelInteractionResult.content("{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"Finished\"}");
                    }, List.of());
            assertThat(result).isEqualTo("Finished");
        }
        assertThat(calls).hasValue(1);
        assertThat(readRecords(session).stream().filter(record -> record.recordType() == TraceRecordType.FRAME_METADATA_RECORDED)).hasSize(1);
    }

    @Test
    void stepAttachmentsAreRecordedBeforeAllBoundNoModelCompletion() {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var manifest = attachmentDefinition().manifest();
        manifest.setOutputSchema(LoomspanJacksonCodecs.defaults().schemaTree().readTree("""
                {"type":"object","properties":{"report":{"type":"string"}},"required":["report"],"additionalProperties":false}
                """));
        var output = new YamlSkillManifest.InputBindingManifest();
        output.setFrom("child_result"); output.setSkill("default:invoice-parser"); output.setPath("");
        manifest.setOutputBindings(Map.of("/report", output));
        var definition = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
        var plan = singleTaskPlan().updateTask("t-1", task -> task.complete("\"exact report\""));
        var session = TestLoomspanSessions.withId("step-attachments-no-model", "default:root-visible-skill", 3);
        var binding = TestExecutionBindings.missionBinding(session);
        binding.requireMission().recordCompletedTaskResult("t-1", "default:invoice-parser", "\"exact report\"");
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var engine = engine(state, new InitializingPlanningService(state, plan), executor, definition);
            var result = ExecutionBindingScope.supplyWith(binding, () -> executeMission(engine, session, definition,
                    "compose", Map.of("image", imageResource(null, "SECRET_IMAGE_BYTES")),
                    request -> { throw new AssertionError("all-bound completion must not call a model"); }, List.of()));
            assertThat(result).isEqualTo("{\"report\":\"exact report\"}");
        }
        var metadata = assertStepAttachmentRecord(session, "/image", "resource");
        assertThat(metadata.frameId()).isEqualTo(binding.requireMission().missionFrameId());
        var records = readRecords(session);
        var assembled = records.stream().filter(record -> record.recordType() == TraceRecordType.RESULT_ASSEMBLED).findFirst().orElseThrow();
        assertThat(records.indexOf(metadata)).isLessThan(records.indexOf(assembled));
    }

    private static TraceRecord assertStepAttachmentRecord(LoomspanSession session, String path, String source) {
        var metadata = readRecords(session).stream().filter(record -> record.recordType() == TraceRecordType.FRAME_METADATA_RECORDED).toList();
        assertThat(metadata).hasSize(1);
        var record = metadata.getFirst();
        assertThat(record.frameType()).isEqualTo(TraceFrameType.ROOT_MISSION);
        assertThat(record.route()).isEqualTo("default:root-visible-skill");
        assertThat(record.data().path("attachments").size()).isEqualTo(1);
        var attachment = record.data().path("attachments").get(0);
        assertThat(attachment.path("fieldPath").asText()).isEqualTo(path);
        assertThat(attachment.path("source").asText()).isEqualTo(source);
        assertThat(attachment.has("sizeBytes")).isTrue();
        assertThat(attachment.path("sha256").asText()).hasSize(64);
        assertThat(record.data().toString()).doesNotContain("SECRET_IMAGE_BYTES", "ByteArrayResource", "base64");
        return record;
    }

    @Test
    void retriesWhenModelUsesParentSkillNameInsteadOfBoundReadyTaskTool() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = twoTaskPlan()
                .updateTask("t-1", task -> task.complete("parsed"));
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"CALL_TOOL","taskId":"t-2","toolName":"default:duplicate-invoice-checker","toolArguments":{"payload":"INV-1"}}
                """,
                """
                {"stepAction":"CALL_TOOL","taskId":"t-2","toolName":"default:expense-lookup","toolArguments":{"invoiceId":"INV-1"}}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Finished"}
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-parent-skill-tool-confusion", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);

            String response = executeMission(
                    engine,
                    session,
                    definition("default:duplicate-invoice-checker"),
                    chatClient,
                    List.of(tool("default:invoice-parser", "{\"vendor\":\"Acme\"}"), tool("default:expense-lookup", "{\"matches\":[]}")));

            assertThat(response).isEqualTo("Finished");
        }

        assertThat(chatClient.systemMessagesSeen()).hasSize(3);
        assertThat(chatClient.systemMessagesSeen().get(0) + chatClient.userMessagesSeen().get(0))
                .contains("ASSIGNED TASK")
                .contains("Exact capability/tool: default:expense-lookup")
                .doesNotContain("Skill: default:duplicate-invoice-checker");
        assertThat(chatClient.userMessagesSeen()).isNotEmpty();
        assertThat(chatClient.userMessagesSeen().get(0)).doesNotContain("default:duplicate-invoice-checker");
        assertThat(chatClient.systemMessagesSeen().get(1) + chatClient.userMessagesSeen().get(1))
                .contains("Tool 'default:duplicate-invoice-checker' is not in the available tools")
                .contains("Exact capability/tool: default:expense-lookup")
                .contains("Do not call the parent mission skill");
        assertThat(readRecords(session)).anyMatch(record -> record.recordType() == TraceRecordType.STEP_ACTION_REJECTED
                && String.valueOf(record.metadata().get("reason"))
                .contains("Tool 'default:duplicate-invoice-checker' is not in the available tools"));
    }

    @Test
    void retriesFinalResponseUntilRegexLinterPasses() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = singleTaskPlan().updateTask("t-1", task -> task.complete("parsed"));
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Finished"}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"APPROVED: Finished"}
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-linter", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(
                    stateService,
                    planningService,
                    missionExecutor,
                    definitionWithRegexLinter());

            String response = executeMission(
                    engine,
                    session,
                    definitionWithRegexLinter(),
                    chatClient,
                    List.of(tool("default:invoice-parser", "{\"vendor\":\"Acme\"}")));

            assertThat(response).isEqualTo("APPROVED: Finished");
        }

        assertThat(session.getLastLinterOutcome()).isPresent();
        assertThat(session.getLastLinterOutcome().orElseThrow().status()).isEqualTo(LinterOutcomeStatus.PASSED);
        assertThat(chatClient.systemMessagesSeen()).hasSize(2);
        assertThat(chatClient.systemMessagesSeen().get(1) + chatClient.userMessagesSeen().get(1)).contains("Must start with APPROVED:");
    }

    @Test
    void honorsConfiguredRegexLinterRetriesAcrossMultipleFinalResponses() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = singleTaskPlan().updateTask("t-1", task -> task.complete("parsed"));
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Finished"}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Still wrong"}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"APPROVED: Finished"}
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-linter-retries", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(
                    stateService,
                    planningService,
                    missionExecutor,
                    definitionWithRegexLinter(2));

            String response = executeMission(
                    engine,
                    session,
                    definitionWithRegexLinter(2),
                    chatClient,
                    List.of(tool("default:invoice-parser", "{\"vendor\":\"Acme\"}")));

            assertThat(response).isEqualTo("APPROVED: Finished");
        }

        assertThat(session.getLastLinterOutcome()).isPresent();
        assertThat(session.getLastLinterOutcome().orElseThrow().attempt()).isEqualTo(3);
        assertThat(session.getLastLinterOutcome().orElseThrow().maxRetries()).isEqualTo(2);
        assertThat(chatClient.systemMessagesSeen()).hasSize(3);
    }

    @Test
    void recordsTerminalFailureWhenInvalidActionRetriesAreExhausted() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = singleTaskPlan();
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Too early"}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Still too early"}
                """);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-invalid-exhausted", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);

            assertThatThrownBy(() -> executeMission(
                    engine,
                    session,
                    definition(),
                    chatClient,
                    List.of(tool("default:invoice-parser", "{\"vendor\":\"Acme\"}"))))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Step action validation exhausted");
        }

        List<TraceRecord> records = readRecords(session);
        assertThat(records.stream().filter(record -> record.recordType() == TraceRecordType.ERROR_RECORDED
                && String.valueOf(record.data()).contains("Step action validation exhausted"))).hasSize(1);
        assertThat(records.stream().filter(record -> record.recordType() == TraceRecordType.STEP_FAILED)).hasSize(1);
        assertThat(records).noneMatch(record -> record.recordType() == TraceRecordType.STEP_COMPLETED);
    }

    @Test
    void timeoutRecordsOnlyCallerFailureAndRestoresReusedWorker() throws Exception {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        PlanningService planningService = new InitializingPlanningService(stateService, singleTaskPlan());
        SequenceChatClient chatClient = new SequenceChatClient(BLOCK_UNTIL_INTERRUPTED);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-timeout", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newSingleThreadExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(
                    stateService, planningService, missionExecutor, definition(), Duration.ofMillis(100));

            assertThatThrownBy(() -> executeMission(engine, session, definition(), chatClient,
                    List.of(tool("default:invoice-parser", "unused"))))
                    .isInstanceOf(LoomspanMissionTimeoutException.class)
                    .hasMessageContaining("step-loop-timeout");
            assertThat(missionExecutor.submit(ExecutionBindingScope::current).get(2, TimeUnit.SECONDS)).isEmpty();
        }

        List<TraceRecord> records = readRecords(session);
        assertThat(records.stream()
                .filter(record -> record.recordType() == TraceRecordType.ERROR_RECORDED))
                .hasSize(1)
                .allSatisfy(record -> assertThat(String.valueOf(record.data()))
                        .contains(LoomspanMissionTimeoutException.class.getName()));
        assertThat(records.stream()
                .filter(record -> record.recordType() == TraceRecordType.FRAME_CLOSED))
                .allSatisfy(record -> assertThat(record.metadata()).containsEntry("status", "aborted"));
        assertThat(records).noneMatch(record -> record.recordType() == TraceRecordType.STEP_FAILED
                || record.recordType() == TraceRecordType.STEP_COMPLETED);
    }

    @Test
    void cleanupFailureIsSuppressedWithoutReplacingTimeoutAndLogicalPlanCleanupCompletes()
    {
        IllegalStateException cleanupFailure = new IllegalStateException("cleanup trace unavailable");
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK)
        {
            @Override
            public void storeAndLogPlanForCleanup(LoomspanSession session, ExecutionPlan plan,
                    ai.loomspan.internal.core.ExecutionTraceRecorder.PlanExecutionTransition transition,
                    ai.loomspan.internal.core.MissionLifecycle.Cutoff cutoff)
            {
                super.storeAndLogPlanForCleanup(session, plan, transition, cutoff);
                throw cleanupFailure;
            }
        };
        PlanningService planningService = new InitializingPlanningService(stateService, singleTaskPlan());
        SequenceChatClient chatClient = new SequenceChatClient(BLOCK_UNTIL_INTERRUPTED);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-cleanup-failure", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newSingleThreadExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(
                    stateService, planningService, missionExecutor, definition(), Duration.ofMillis(100));

            assertThatThrownBy(() -> executeMission(engine, session, definition(), chatClient,
                    List.of(tool("default:invoice-parser", "unused"))))
                    .isInstanceOf(LoomspanMissionTimeoutException.class)
                    .satisfies(failure -> assertThat(failure.getSuppressed()).contains(cleanupFailure));
        }

        assertThat(session.getExecutionPlanSnapshot().status()).isEqualTo(PlanStatus.STALE);
        assertThat(session.getExecutionPlanSnapshot().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.FAILED);
    }

    @Test
    void failedAdmissionTraceDoesNotCommitPlanOrLifecycleEntries()
    {
        IllegalStateException traceFailure = new IllegalStateException("plan trace unavailable");
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK)
        {
            @Override
            public void logPlanUpdated(LoomspanSession session, ExecutionPlan plan,
                    ai.loomspan.internal.core.ExecutionTraceRecorder.PlanExecutionTransition transition)
            {
                if (plan.tasks().stream().anyMatch(task -> task.status() == PlanTaskStatus.IN_PROGRESS))
                {
                    throw traceFailure;
                }
                super.logPlanUpdated(session, plan, transition);
            }
        };
        PlanningService planningService = new InitializingPlanningService(stateService, singleTaskPlan());
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-admission-trace-failure", "default:test-entry", 3);
        ExecutionBinding binding = TestExecutionBindings.missionBinding(session);

        try (ExecutorService missionExecutor = Executors.newSingleThreadExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);
            assertThatThrownBy(() -> ExecutionBindingScope.supplyWith(binding,
                    () -> executeMission(engine, session, definition(), new SequenceChatClient(
                            "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}"),
                            List.of(tool("default:invoice-parser", "unused")))))
                    .isSameAs(traceFailure);
        }

        assertThat(binding.requireMission().currentPlan()).get().satisfies(plan ->
                assertThat(plan.tasks()).extracting(PlanTask::status).containsExactly(PlanTaskStatus.PENDING));
        assertThat(binding.requireMission().lifecycle().closeNow().tasks()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void timeoutCutoffSuppressesLateWorkerWritesAfterCallerReturns(boolean forwarding) throws Exception
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan original = groupedPlan("plan-timeout-cutoff", true);
        ExecutionPlan plan = forwarding ? new ExecutionPlan(original.planId(), original.capabilityName(), original.createdAt(), original.status(),
                original.tasks().stream().map(task -> new PlanTask(task.taskId(), task.title(), task.status(),
                        task.taskId().equals("t-1") ? "default:invoice-parser" : "default:expense-lookup", task.intent(), task.dependsOn(), task.expectedOutputs(),
                        task.parallelGroup(), task.note())).toList()) : original;
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        CountDownLatch lateWorkerStarted = new CountDownLatch(1);
        CountDownLatch releaseLateWorker = new CountDownLatch(1);
        CountDownLatch lateWorkerReturned = new CountDownLatch(1);
        AtomicReference<MissionContext> retainedMission = new AtomicReference<>();
        AtomicInteger externalSideEffects = new AtomicInteger();
        TaskAddressedModel model = new TaskAddressedModel(Map.of(
                "t-1", "default:invoice-parser",
                "t-2", forwarding ? "default:expense-lookup" : "default:invoice-parser"), new AtomicReference<>());
        BoundCapability capability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> {
                    retainedMission.set(ExecutionBindingScope.requireCurrent().requireMission());
                    if (!"t-2".equals(taskId)) return "early-" + taskId;
                    lateWorkerStarted.countDown();
                    boolean interrupted = false;
                    while (releaseLateWorker.getCount() > 0)
                    {
                        try
                        {
                            releaseLateWorker.await();
                        }
                        catch (InterruptedException ex)
                        {
                            interrupted = true;
                        }
                    }
                    if (interrupted) Thread.currentThread().interrupt();
                    externalSideEffects.incrementAndGet();
                    lateWorkerReturned.countDown();
                    return "late-t-2";
                });
        YamlSkillDefinition definition = forwarding ? forwardingDefinition(3, true) : definitionWithConcurrency(true);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-timeout-cutoff", forwarding ? "default:root-visible-skill" : "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(
                    stateService, planningService, missionExecutor, definition, Duration.ofMillis(100));

            assertThatThrownBy(() -> executeMission(engine, session, definition, model, forwarding ? List.of(capability, new BoundCapability(tool("default:expense-lookup", "unused").metadata(), java.util.List.of(),
                            (arguments, taskId, sourceResults) -> capability.invoke(arguments, taskId))) : List.of(capability)))
                    .isInstanceOf(LoomspanMissionTimeoutException.class);
            assertThat(lateWorkerStarted.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(retainedMission.get().completedTaskResults()).containsExactly(
                    new MissionContext.CompletedTaskResult("t-1", "default:invoice-parser", "early-t-1"));
            List<TraceRecord> afterCutoff = readRecords(session);
            assertThat(session.getExecutionPlanSnapshot().status()).isEqualTo(PlanStatus.STALE);
            assertThat(session.getExecutionPlanSnapshot().tasks()).extracting(PlanTask::status)
                    .containsExactly(PlanTaskStatus.COMPLETED, PlanTaskStatus.FAILED, PlanTaskStatus.PENDING);
            assertThat(afterCutoff.stream().filter(record -> record.recordType() == TraceRecordType.PLAN_UPDATED))
                    .hasSize(2);
            String terminalFailureId = afterCutoff.stream()
                    .filter(record -> record.recordType() == TraceRecordType.ERROR_RECORDED)
                    .map(record -> String.valueOf(record.metadata().get("failureId")))
                    .findFirst().orElseThrow();
            session.finalizeTrace(new TraceCompletion(
                    TraceOutcome.ABORTED, SessionUsageSnapshot.empty(), terminalFailureId, Map.of()));
            List<TraceRecord> finalized = readRecords(session);
            assertThat(finalized).noneMatch(record -> record.recordType() == TraceRecordType.RESULT_FORWARDED);
            assertThat(finalized.stream().filter(record -> record.recordType() == TraceRecordType.TRACE_COMPLETED))
                    .hasSize(1);

            releaseLateWorker.countDown();
            assertThat(lateWorkerReturned.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(externalSideEffects).hasValue(1);
            assertThat(readRecords(session)).containsExactlyElementsOf(finalized);
        }
        // Executor close waits for physical branch return, beyond the capability's release signal.
        assertThat(retainedMission.get().completedTaskResults()).containsExactly(
                new MissionContext.CompletedTaskResult("t-1", "default:invoice-parser", "early-t-1"));
    }

    @Test
    void timeoutDuringSerializedGroupedMemberFoldsCompletedFailedAndPendingTasks() throws Exception
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        PlanningService planningService = new InitializingPlanningService(
                stateService, groupedPlan("plan-serialized-timeout", true));
        CountDownLatch lateMemberStarted = new CountDownLatch(1);
        CountDownLatch releaseLateMember = new CountDownLatch(1);
        TaskAddressedModel model = new TaskAddressedModel(Map.of(
                "t-1", "default:invoice-parser",
                "t-2", "default:invoice-parser"), new AtomicReference<>());
        BoundCapability capability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> {
                    if ("t-1".equals(taskId)) return "first-complete";
                    lateMemberStarted.countDown();
                    while (releaseLateMember.getCount() > 0)
                    {
                        try { releaseLateMember.await(); }
                        catch (InterruptedException ignored) { }
                    }
                    return "late-result";
                });
        YamlSkillDefinition definition = definitionWithConcurrency(false);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-serialized-timeout", "default:test-entry", 3);

        try (ExecutorService missionExecutor = new SerializedMemberTimeoutExecutor(lateMemberStarted))
        {
            StepLoopMissionExecutionEngine engine = engine(
                    stateService, planningService, missionExecutor, definition, Duration.ofMillis(100));
            assertThatThrownBy(() -> executeMission(engine, session, definition, model, List.of(capability)))
                    .isInstanceOf(LoomspanMissionTimeoutException.class);
            assertThat(lateMemberStarted.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(session.getExecutionPlanSnapshot().status()).isEqualTo(PlanStatus.STALE);
            assertThat(session.getExecutionPlanSnapshot().tasks()).extracting(PlanTask::status)
                    .containsExactly(PlanTaskStatus.COMPLETED, PlanTaskStatus.FAILED, PlanTaskStatus.PENDING);
            List<TraceRecord> updates = readRecords(session).stream()
                    .filter(record -> record.recordType() == TraceRecordType.PLAN_UPDATED)
                    .toList();
            assertThat(updates).hasSize(4);
            assertTransition(updates.get(0), "ADMISSION", List.of("t-1"), "batch", false, null);
            assertTransition(updates.get(1), "JOIN", List.of("t-1"), "batch", null, "COMPLETED");
            assertTransition(updates.get(2), "ADMISSION", List.of("t-2"), "batch", false, null);
            assertTransition(updates.get(3), "JOIN", List.of("t-2"), "batch", null, "FAILED");
            releaseLateMember.countDown();
        }
    }

    @Test
    void timeoutDuringFinalSynthesisPreservesCompletedTaskAndMarksPlanStale()
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        PlanningService planningService = new InitializingPlanningService(stateService, singleTaskPlan());
        SequenceChatClient model = new SequenceChatClient(
                "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}",
                BLOCK_UNTIL_INTERRUPTED);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-final-synthesis-timeout", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newSingleThreadExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(
                    stateService, planningService, missionExecutor, definition(), Duration.ofMillis(100));
            assertThatThrownBy(() -> executeMission(engine, session, definition(), model,
                    List.of(tool("default:invoice-parser", "complete-before-final"))))
                    .isInstanceOf(LoomspanMissionTimeoutException.class);
        }

        assertThat(session.getExecutionPlanSnapshot().status()).isEqualTo(PlanStatus.STALE);
        assertThat(session.getExecutionPlanSnapshot().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.COMPLETED);
    }

    @Test
    void taskReturningAfterTimeoutDoesNotStartFinalSynthesis() throws Exception
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        PlanningService planningService = new InitializingPlanningService(stateService, singleTaskPlan());
        SequenceChatClient model = new SequenceChatClient(
                "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}");
        CountDownLatch capabilityStarted = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        BoundCapability capability = new BoundCapability(directTool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> {
                    capabilityStarted.countDown();
                    try
                    {
                        new CountDownLatch(1).await();
                        throw new AssertionError("capability unexpectedly returned without interruption");
                    }
                    catch (InterruptedException ex)
                    {
                        interrupted.set(true);
                        return "completed-after-timeout";
                    }
                });
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-final-gate", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newSingleThreadExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(
                    stateService, planningService, missionExecutor, definition(), Duration.ofMillis(100));
            assertThatThrownBy(() -> executeMission(engine, session, definition(), model, List.of(capability)))
                    .isInstanceOf(LoomspanMissionTimeoutException.class);
        }

        assertThat(capabilityStarted.getCount()).isZero();
        assertThat(interrupted).isTrue();
        assertThat(model.systemMessagesSeen()).isEmpty();
    }

    @Test
    void taskReturningAfterTimeoutDoesNotPreflightAnotherUnitOrRecordAnotherFailure()
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        PlanningService planningService = new InitializingPlanningService(stateService, twoTaskPlan());
        SequenceChatClient model = new SequenceChatClient(
                "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}");
        AtomicBoolean interrupted = new AtomicBoolean();
        BoundCapability capability = new BoundCapability(directTool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> {
                    try
                    {
                        new CountDownLatch(1).await();
                        throw new AssertionError("capability unexpectedly returned without interruption");
                    }
                    catch (InterruptedException ex)
                    {
                        interrupted.set(true);
                        return "completed-after-timeout";
                    }
                });
        YamlSkillDefinition definition = definitionWithMaxSteps(2);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-next-unit-gate", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newSingleThreadExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(
                    stateService, planningService, missionExecutor, definition, Duration.ofMillis(100));
            assertThatThrownBy(() -> executeMission(engine, session, definition, model, List.of(capability)))
                    .isInstanceOf(LoomspanMissionTimeoutException.class);
        }

        assertThat(interrupted).isTrue();
        assertThat(model.systemMessagesSeen()).isEmpty();
        assertThat(readRecords(session).stream()
                .filter(record -> record.recordType() == TraceRecordType.ERROR_RECORDED))
                .singleElement()
                .satisfies(record -> assertThat(String.valueOf(record.data())).doesNotContain("exhausted 2 steps"));
    }

    @Test
    void timeoutStopsSubmittingRemainingAdmittedGroupMembers()
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        PlanningService planningService = new InitializingPlanningService(
                stateService, groupedPlan("plan-stop-submission", false));
        TaskAddressedModel model = new TaskAddressedModel(Map.of(
                "t-1", "default:invoice-parser",
                "t-2", "default:invoice-parser"), new AtomicReference<>());
        YamlSkillDefinition definition = definitionWithConcurrency(true);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-stop-submission", "default:test-entry", 3);

        try (PauseAfterFirstGroupSubmissionExecutor missionExecutor = new PauseAfterFirstGroupSubmissionExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(
                    stateService, planningService, missionExecutor, definition, Duration.ofMillis(250));
            assertThatThrownBy(() -> executeMission(engine, session, definition, model,
                    List.of(directTool("default:invoice-parser", "unused"))))
                    .isInstanceOf(LoomspanMissionTimeoutException.class);
            assertThat(missionExecutor.firstGroupMemberSubmitted()).isTrue();
            assertThat(missionExecutor.submissions()).isEqualTo(2);
        }
    }

    @Test
    void partialGroupSubmissionRejectionFoldsAvailableOutcomeAndKeepsExactCause()
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        PlanningService planningService = new InitializingPlanningService(
                stateService, groupedPlan("plan-partial-rejection", true));
        RejectedExecutionException rejection = new RejectedExecutionException("reject second group member");
        YamlSkillDefinition definition = definitionWithConcurrency(true);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-partial-rejection", "default:test-entry", 3);
        ExecutionBinding binding = TestExecutionBindings.missionBinding(session);
        TaskAddressedModel model = new TaskAddressedModel(Map.of(
                "t-1", "default:invoice-parser",
                "t-2", "default:invoice-parser",
                "t-3", "default:invoice-parser"), new AtomicReference<>());

        try (RejectThirdSubmissionExecutor missionExecutor = new RejectThirdSubmissionExecutor(rejection))
        {
            StepLoopMissionExecutionEngine engine = engine(
                    stateService, planningService, missionExecutor, definition, Duration.ofSeconds(5));

            assertThatThrownBy(() -> ExecutionBindingScope.supplyWith(binding,
                    () -> executeMission(engine, session, definition, model,
                            List.of(directTool("default:invoice-parser", "completed-before-rejection")))))
                    .isSameAs(rejection);
            assertThat(missionExecutor.submissions()).isEqualTo(3);
        }

        assertThat(session.getExecutionPlanSnapshot().status()).isEqualTo(PlanStatus.STALE);
        assertThat(session.getExecutionPlanSnapshot().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.COMPLETED, PlanTaskStatus.FAILED, PlanTaskStatus.PENDING);
        assertThat(binding.requireMission().completedTaskResults()).extracting(MissionContext.CompletedTaskResult::result).contains("completed-before-rejection");
        assertThat(readRecords(session).stream()
                .filter(record -> record.recordType() == TraceRecordType.ERROR_RECORDED)
                .filter(record -> String.valueOf(record.data()).contains("reject second group member")))
                .hasSize(1);
        List<TraceRecord> records = readRecords(session);
        List<TraceRecord> updates = records.stream()
                .filter(record -> record.recordType() == TraceRecordType.PLAN_UPDATED)
                .toList();
        assertThat(updates).hasSize(2);
        assertTransition(updates.get(0), "ADMISSION", List.of("t-1", "t-2"), "batch", true, null);
        assertTransition(updates.get(1), "JOIN", List.of("t-1", "t-2"), "batch", null, "FAILED");
        assertThat(records.stream()
                .filter(record -> record.recordType() == TraceRecordType.STEP_STARTED)
                .filter(record -> record.metadata().containsKey("assignedTaskId")))
                .singleElement()
                .satisfies(record -> assertThat(record.metadata()).containsEntry("assignedTaskId", "t-1"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(booleans = true)
    void enabledGroupedTasksOverlapOnlyAfterAtomicAdmission(@Nullable Boolean configuredConcurrency) throws Exception
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = new ExecutionPlan(
                "plan-concurrent-admission",
                "default:root-visible-skill",
                Instant.parse("2026-03-15T12:00:00Z"),
                PlanStatus.VALID,
                List.of(
                        new PlanTask("t-1", "First", PlanTaskStatus.PENDING,
                                "default:invoice-parser", "first", List.of(), List.of(), "batch", null),
                        new PlanTask("t-2", "Second", PlanTaskStatus.PENDING,
                                "default:invoice-parser", "second", List.of(), List.of(), "batch", null)));
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        CountDownLatch bothStarted = new CountDownLatch(2);
        AtomicInteger invocations = new AtomicInteger();
        Set<Object> workerBranches = ConcurrentHashMap.newKeySet();
        BoundCapability capability = new BoundCapability(directTool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> {
                    invocations.incrementAndGet();
                    workerBranches.add(ExecutionBindingScope.requireCurrent().branch());
                    ExecutionPlan admitted = stateService.currentPlan().orElseThrow();
                    assertThat(admitted.tasks()).extracting(PlanTask::status)
                            .containsExactly(PlanTaskStatus.IN_PROGRESS, PlanTaskStatus.IN_PROGRESS);
                    bothStarted.countDown();
                    try
                    {
                        assertThat(bothStarted.await(3, TimeUnit.SECONDS))
                                .as("both grouped callbacks must start before either returns")
                                .isTrue();
                    }
                    catch (InterruptedException ex)
                    {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("concurrent group probe interrupted", ex);
                    }
                    return "result-" + taskId;
                });
        ai.loomspan.internal.model.ModelInteraction model = request -> {
            String prompt = request.systemPrompt();
            String response;
            if (prompt.contains("--- ASSIGNED TASK ---\nID: t-1"))
            {
                response = "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}";
            }
            else if (prompt.contains("--- ASSIGNED TASK ---\nID: t-2"))
            {
                response = "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-2\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}";
            }
            else
            {
                response = "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"done\"}";
            }
            return new ai.loomspan.internal.model.ModelInteractionResult(response, Map.of(
                    ai.loomspan.internal.core.ModelTraceContext.RESPONSE_ATTEMPT_CONTEXT_KEY,
                    request.traceContext().nextAttempt()));
        };
        YamlSkillDefinition definition = configuredConcurrency == null
                ? definition()
                : definitionWithConcurrency(configuredConcurrency);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-concurrent-admission", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newFixedThreadPool(3))
        {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor, definition);
            assertThat(executeMission(engine, session, definition, model, List.of(capability))).isEqualTo("done");
            assertExecutorBindingsCleared(missionExecutor, 3);
        }

        assertThat(invocations).hasValue(2);
        assertThat(workerBranches).hasSize(2);
        List<TraceRecord> updates = readRecords(session).stream()
                .filter(record -> record.recordType() == TraceRecordType.PLAN_UPDATED)
                .toList();
        assertThat(updates).hasSize(2);
        assertTransition(updates.get(0), "ADMISSION", List.of("t-1", "t-2"), "batch", true, null);
        assertTransition(updates.get(1), "JOIN", List.of("t-1", "t-2"), "batch", null, "COMPLETED");
    }

    @Test
    void ungroupedReadyTasksRemainSequentialWhenConcurrencyIsEnabled()
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = new ExecutionPlan(
                "plan-ungrouped-sequential",
                "default:root-visible-skill",
                Instant.parse("2026-03-15T12:00:00Z"),
                PlanStatus.VALID,
                List.of(
                        new PlanTask("t-1", "First", PlanTaskStatus.PENDING,
                                "default:invoice-parser", "first", List.of(), List.of(), null, null),
                        new PlanTask("t-2", "Second", PlanTaskStatus.PENDING,
                                "default:invoice-parser", "second", List.of(), List.of(), null, null)));
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        Set<Thread> callbackThreads = ConcurrentHashMap.newKeySet();
        List<String> taskOrder = java.util.Collections.synchronizedList(new ArrayList<>());
        TaskAddressedModel model = new TaskAddressedModel(Map.of(
                "t-1", "default:invoice-parser",
                "t-2", "default:invoice-parser"), new AtomicReference<>());
        BoundCapability capability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> {
                    callbackThreads.add(Thread.currentThread());
                    taskOrder.add(taskId);
                    return "result-" + taskId;
                });
        YamlSkillDefinition definition = definitionWithConcurrency(true);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-ungrouped-sequential", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor, definition);
            assertThat(executeMission(engine, session, definition, model, List.of(capability))).isEqualTo("done");
        }

        assertThat(taskOrder).containsExactly("t-1", "t-2");
        assertThat(callbackThreads)
                .as("ungrouped assignments must stay on the single coordinator task")
                .hasSize(1);
        List<TraceRecord> records = readRecords(session);
        assertThat(records.stream()
                .filter(record -> record.recordType() == TraceRecordType.STEP_STARTED)
                .filter(record -> record.metadata().containsKey("assignedTaskId")))
                .allSatisfy(record -> assertThat(record.metadata())
                        .containsEntry("effectiveConcurrency", false)
                        .doesNotContainKey("parallelGroup"));
        List<TraceRecord> updates = records.stream()
                .filter(record -> record.recordType() == TraceRecordType.PLAN_UPDATED)
                .toList();
        assertThat(updates).hasSize(4);
        assertTransition(updates.get(0), "ADMISSION", List.of("t-1"), null, false, null);
        assertTransition(updates.get(1), "JOIN", List.of("t-1"), null, null, "COMPLETED");
        assertTransition(updates.get(2), "ADMISSION", List.of("t-2"), null, false, null);
        assertTransition(updates.get(3), "JOIN", List.of("t-2"), null, null, "COMPLETED");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void groupMembersUseOnlyPreUnitEvidenceInEitherConcurrencyMode(boolean concurrent)
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan grouped = groupedPlan("snapshot-plan", true);
        List<PlanTask> tasks = new ArrayList<>();
        tasks.add(new PlanTask("prep", "Prepare", PlanTaskStatus.PENDING, "default:invoice-parser", "default:prepare",
                List.of(), List.of(), null, null));
        tasks.addAll(grouped.tasks());
        ExecutionPlan plan = new ExecutionPlan("snapshot-plan", "default:root-visible-skill", Instant.EPOCH, PlanStatus.VALID, tasks);
        var finalPrompt = new AtomicReference<String>();
        var delegate = new TaskAddressedModel(Map.of("prep", "default:invoice-parser", "t-1", "default:invoice-parser",
                "t-2", "default:invoice-parser", "t-3", "default:invoice-parser"), finalPrompt);
        Map<String, List<String>> prompts = new java.util.concurrent.ConcurrentHashMap<>();
        AtomicInteger secondAttempts = new AtomicInteger();
        ai.loomspan.internal.model.ModelInteraction model = request -> {
            String prompt = request.systemPrompt();
            for (String id : List.of("prep", "t-1", "t-2", "t-3")) {
                if (prompt.contains("--- ASSIGNED TASK ---\nID: " + id)) {
                    prompts.computeIfAbsent(id, ignored -> java.util.Collections.synchronizedList(new ArrayList<>())).add(prompt);
                    if (id.equals("t-2") && secondAttempts.getAndIncrement() == 0)
                        return new ai.loomspan.internal.model.ModelInteractionResult(
                                "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"wrong\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}",
                                Map.of(ModelTraceContext.RESPONSE_ATTEMPT_CONTEXT_KEY, request.traceContext().nextAttempt()));
                }
            }
            return delegate.call(request);
        };
        String padding = "x".repeat(1800);
        BoundCapability capability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> padding + "COMPLETE_" + taskId);
        var definition = definitionWithConcurrency(concurrent);
        var session = ai.loomspan.internal.core.TestLoomspanSessions.withId("snapshot-" + concurrent, "default:test-entry", 3);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(executeMission(engine(stateService, new InitializingPlanningService(stateService, plan), executor, definition),
                    session, definition, model, List.of(capability))).isEqualTo("done");
        }
        for (String id : List.of("t-1", "t-2"))
            assertThat(prompts.get(id)).allSatisfy(prompt -> assertThat(prompt).contains(padding + "COMPLETE_prep")
                    .doesNotContain("COMPLETE_t-1", "COMPLETE_t-2"));
        assertThat(prompts.get("t-2")).hasSize(2);
        assertThat(prompts.get("t-3").getFirst()).contains(padding + "COMPLETE_t-1", padding + "COMPLETE_t-2");
        assertThat(finalPrompt.get()).contains(padding + "COMPLETE_prep", padding + "COMPLETE_t-1", padding + "COMPLETE_t-2");
    }

    @Test
    void reverseCompletionFoldsParentStateInTaskOrderAndPublishesOnce()
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = groupedPlan("plan-reverse-fold", false);
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        CountDownLatch laterFinished = new CountDownLatch(1);
        AtomicReference<String> finalPrompt = new AtomicReference<>();
        TaskAddressedModel model = new TaskAddressedModel(Map.of(
                "t-1", "default:invoice-parser",
                "t-2", "default:invoice-parser"), finalPrompt);
        BoundCapability capability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> {
                    if ("t-1".equals(taskId))
                    {
                        try
                        {
                            assertThat(laterFinished.await(3, TimeUnit.SECONDS)).isTrue();
                        }
                        catch (InterruptedException ex)
                        {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("reverse completion probe interrupted", ex);
                        }
                        var mission = ExecutionBindingScope.requireCurrent().requireMission();
                        assertThat(mission.completedTaskResults()).isEmpty();
                        assertThat(mission.executionSummary()).isEmpty();
                        assertThat(stateService.currentPlan().orElseThrow().tasks()).extracting(PlanTask::status)
                                .containsExactly(PlanTaskStatus.IN_PROGRESS, PlanTaskStatus.IN_PROGRESS);
                    }
                    else
                    {
                        laterFinished.countDown();
                    }
                    return "result-" + taskId;
                });
        YamlSkillDefinition definition = definitionWithConcurrency(true);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-reverse-fold", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor, definition);
            assertThat(executeMission(engine, session, definition, model, List.of(capability))).isEqualTo("done");
        }

        assertThat(finalPrompt.get())
                .contains("Step 1: Called default:invoice-parser for task t-1 -> result-t-1")
                .contains("Step 2: Called default:invoice-parser for task t-2 -> result-t-2")
                .contains("COMPLETED TASK EVIDENCE", "\"taskId\":\"t-1\"", "\"taskId\":\"t-2\"");
        List<TraceRecord> records = readRecords(session);
        assertThat(records.stream().filter(record -> record.recordType() == TraceRecordType.PLAN_UPDATED)).hasSize(2);
        List<TraceRecord> updates = records.stream()
                .filter(record -> record.recordType() == TraceRecordType.PLAN_UPDATED)
                .toList();
        assertTransition(updates.get(0), "ADMISSION", List.of("t-1", "t-2"), "batch", true, null);
        assertTransition(updates.get(1), "JOIN", List.of("t-1", "t-2"), "batch", null, "COMPLETED");
        assertThat(records.stream()
                .filter(record -> record.recordType() == TraceRecordType.STEP_STARTED)
                .filter(record -> record.metadata().containsKey("assignedTaskId")))
                .hasSize(2)
                .allSatisfy(record -> assertThat(record.metadata())
                        .containsEntry("parallelGroup", "batch")
                        .containsEntry("effectiveConcurrency", true));
        assertThat(records.stream()
                .filter(record -> record.recordType() == TraceRecordType.STEP_STARTED)
                .filter(record -> !record.metadata().containsKey("assignedTaskId")))
                .singleElement()
                .satisfies(record -> assertThat(record.metadata())
                        .doesNotContainKeys("parallelGroup", "effectiveConcurrency"));
    }

    @Test
    void ordinaryFailureDoesNotCancelSiblingAndFoldsEveryOutcome() throws Exception
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = groupedPlan("plan-ordinary-failure", true);
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        IllegalStateException expectedFailure = new IllegalStateException("first failed");
        CountDownLatch firstMayFail = new CountDownLatch(1);
        CountDownLatch siblingFinished = new CountDownLatch(1);
        AtomicInteger laterUnitCalls = new AtomicInteger();
        TaskAddressedModel model = new TaskAddressedModel(Map.of(
                "t-1", "default:invoice-parser",
                "t-2", "default:invoice-parser",
                "t-3", "default:invoice-parser"), new AtomicReference<>());
        BoundCapability capability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> {
                    if ("t-1".equals(taskId))
                    {
                        try
                        {
                            assertThat(firstMayFail.await(3, TimeUnit.SECONDS)).isTrue();
                        }
                        catch (InterruptedException ex)
                        {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("failure probe interrupted", ex);
                        }
                        throw expectedFailure;
                    }
                    if ("t-2".equals(taskId))
                    {
                        firstMayFail.countDown();
                        siblingFinished.countDown();
                        return "sibling-result";
                    }
                    laterUnitCalls.incrementAndGet();
                    return "later-result";
                });
        YamlSkillDefinition definition = definitionWithConcurrency(true);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-ordinary-failure", "default:test-entry", 3);
        ExecutionBinding binding = TestExecutionBindings.missionBinding(session);

        try (ExecutorService missionExecutor = Executors.newFixedThreadPool(3))
        {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor, definition);
            assertThatThrownBy(() -> ExecutionBindingScope.supplyWith(binding,
                    () -> executeMission(engine, session, definition, model, List.of(capability))))
                    .isSameAs(expectedFailure);
            assertExecutorBindingsCleared(missionExecutor, 3);
        }

        assertThat(siblingFinished.getCount()).isZero();
        assertThat(laterUnitCalls).hasValue(0);
        assertThat(binding.requireMission().completedTaskResults()).extracting(MissionContext.CompletedTaskResult::result).contains("sibling-result");
        assertThat(binding.requireMission().executionSummary())
                .hasValueSatisfying(summary -> assertThat(summary).contains("task t-2 -> sibling-result"));
        assertThat(session.getExecutionPlanSnapshot().status()).isEqualTo(PlanStatus.STALE);
        assertThat(session.getExecutionPlanSnapshot().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.FAILED, PlanTaskStatus.COMPLETED, PlanTaskStatus.PENDING);
        assertThat(readRecords(session).stream().filter(record -> record.recordType() == TraceRecordType.PLAN_UPDATED))
                .hasSize(2);
    }

    @Test
    void inabilityLetsQueuedAdmittedSiblingRunBeforePropagating() {
        var queued = new CountDownLatch(1);
        var firstFailed = new AtomicBoolean();
        var state = new DefaultExecutionStateService(FIXED_CLOCK) {
            @Override public void recordStepEvent(LoomspanSession session, ai.loomspan.internal.core.ExecutionFrame frame,
                    TraceRecordType type, Map<String, Object> metadata, Object payload) {
                super.recordStepEvent(session, frame, type, metadata, payload);
                if (type == TraceRecordType.STEP_FAILED && "t-1".equals(metadata.get("assignedTaskId"))) firstFailed.set(true);
            }
        };
        var plan = groupedPlan("queued-after-inability", true);
        var session = TestLoomspanSessions.create(3, "default:root-visible-skill");
        var binding = TestExecutionBindings.missionBinding(session);
        String reason = "First task cannot continue";
        var calls = new AtomicInteger();
        var model = new TaskAddressedModel(Map.of("t-2", "default:invoice-parser"), new AtomicReference<>());
        ai.loomspan.internal.model.ModelInteraction interaction = request -> {
            if (request.systemPrompt().contains("--- ASSIGNED TASK ---\nID: t-1")) {
                awaitProbe(queued);
                return new ai.loomspan.internal.model.ModelInteractionResult(inabilityAction(reason), Map.of());
            }
            assertThat(firstFailed).isTrue();
            assertThat(request.systemPrompt()).contains("--- ASSIGNED TASK ---\nID: t-2");
            return model.call(request);
        };
        var capability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), List.of(),
                (arguments, taskId, sources) -> {
                    assertThat(taskId).isEqualTo("t-2");
                    assertThat(Thread.currentThread().isInterrupted()).isFalse();
                    calls.incrementAndGet();
                    return "queued result";
                });
        var definition = definitionWithConcurrency(true);
        try (var executor = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>()) {
            @Override public void execute(Runnable command) {
                super.execute(command);
                if (getQueue().contains(command)) queued.countDown();
            }
        }) {
            var engine = engine(state, new InitializingPlanningService(state, plan), executor, definition);
            assertThatThrownBy(() -> ExecutionBindingScope.supplyWith(binding,
                    () -> executeMission(engine, session, definition, interaction, List.of(capability))))
                    .isExactlyInstanceOf(PlannerInabilityException.class).hasMessage(reason);
        }
        assertThat(queued.getCount()).isZero();
        assertThat(calls).hasValue(1);
        assertThat(binding.requireMission().completedTaskResults()).containsExactly(
                new MissionContext.CompletedTaskResult("t-2", "default:invoice-parser", "queued result"));
        assertThat(session.getExecutionPlanSnapshot().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.FAILED, PlanTaskStatus.COMPLETED, PlanTaskStatus.PENDING);
        assertThat(readRecords(session)).filteredOn(record -> record.recordType() == TraceRecordType.STEP_STARTED)
                .extracting(record -> record.metadata().get("assignedTaskId")).containsExactly("t-1", "t-2");
    }

    @ParameterizedTest
    @ValueSource(strings = {"inability-then-terminal", "recoverable-then-terminal", "both-inability"})
    void parallelFailureSelectionUsesClassificationThenAcceptedOrder(String outcome) {
        var secondReturned = new CountDownLatch(1);
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var plan = groupedPlan("ordered-failure", true);
        var session = TestLoomspanSessions.create(3, "default:root-visible-skill");
        var definition = definitionWithConcurrency(true);
        boolean secondDeclares = outcome.equals("both-inability");
        boolean firstDeclares = !outcome.equals("recoverable-then-terminal");
        String firstReason = "first task reason";
        String secondReason = "second task reason";
        var terminal = new IllegalStateException(secondReason);
        var model = new TaskAddressedModel(Map.of("t-1", "default:invoice-parser", "t-2", "default:invoice-parser"), new AtomicReference<>());
        ai.loomspan.internal.model.ModelInteraction interaction = request -> {
            if (request.systemPrompt().contains("--- ASSIGNED TASK ---\nID: t-1")) {
                awaitProbe(secondReturned);
                if (firstDeclares) return new ai.loomspan.internal.model.ModelInteractionResult(inabilityAction(firstReason), Map.of());
            } else {
                assertThat(request.systemPrompt()).contains("--- ASSIGNED TASK ---\nID: t-2");
                if (secondDeclares) return new ai.loomspan.internal.model.ModelInteractionResult(inabilityAction(secondReason), Map.of());
            }
            return model.call(request);
        };
        var capability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), List.of(),
                (arguments, taskId, sources) -> {
                    if (taskId.equals("t-1")) throw new RecoverableSkillException(firstReason);
                    throw terminal;
                });
        try (var executor = new ThreadPoolExecutor(3, 3, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>()) {
            @Override protected void afterExecute(Runnable task, Throwable failure) {
                // The first member is waiting and the coordinator cannot return until it joins both members.
                secondReturned.countDown();
            }
        }) {
            var engine = engine(state, new InitializingPlanningService(state, plan), executor, definition);
            var failure = assertThatThrownBy(() -> executeMission(engine, session, definition, interaction, List.of(capability)));
            if (secondDeclares) failure.isExactlyInstanceOf(PlannerInabilityException.class).hasMessage(firstReason).hasNoCause();
            else failure.isSameAs(terminal);
        }
        var records = readRecords(session);
        var failures = records.stream().filter(record -> record.recordType() == TraceRecordType.ERROR_RECORDED).toList();
        assertThat(failures).extracting(record -> record.data().path("exceptionMessage").asString())
                .containsExactly(secondReason, firstReason);
        assertThat(failures).extracting(record -> record.data().path("classification").asString())
                .containsExactly(secondDeclares ? "RECOVERABLE" : "TERMINAL", "RECOVERABLE");
        assertThat(failures).extracting(record -> record.metadata().get("failureId")).doesNotHaveDuplicates();
        assertThat(failures).allSatisfy(record -> assertThat(record.metadata()).doesNotContainKey("causedByFailureId"));
        assertThat(records).filteredOn(record -> record.recordType() == TraceRecordType.STEP_FAILED)
                .extracting(record -> record.metadata().get("failureId"))
                .containsExactlyElementsOf(failures.stream().map(record -> record.metadata().get("failureId")).toList());
        assertThat(session.getExecutionPlanSnapshot().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.FAILED, PlanTaskStatus.FAILED, PlanTaskStatus.PENDING);
    }

    @ParameterizedTest
    @ValueSource(strings = {"schema", "wrapped", "unrelated"})
    void parallelContractDiagnosisUsesAcceptedOrderAndCausalWrapper(String mode) {
        var secondReturned = new CountDownLatch(1);
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var session = TestLoomspanSessions.create(3, "default:root-visible-skill");
        var definition = definitionWithConcurrency(true);
        var plan = groupedPlan("diagnosis-order", false);
        var model = new TaskAddressedModel(Map.of("t-1", "default:invoice-parser", "t-2", "default:invoice-parser"), new AtomicReference<>());
        var capability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), List.of(),
                (arguments, taskId, sources) -> {
                    if (taskId.equals("t-1")) awaitProbe(secondReturned);
                    if (taskId.equals("t-1") && mode.equals("unrelated")) throw new IllegalStateException("ordinary terminal failure");
                    var diagnosis = new ai.loomspan.api.SkillFailureDiagnosis("default:" + taskId,
                            ai.loomspan.api.SkillContractStage.OUTPUT_SCHEMA, "Invalid " + taskId,
                            List.of(new ai.loomspan.api.SkillContractIssue("/" + taskId, "type", "Expected number")));
                    var failure = new ai.loomspan.internal.core.ContractFailures.Terminal(session.getSessionId(), taskId, diagnosis);
                    if (taskId.equals("t-1") && mode.equals("wrapped")) {
                        state.recordFailure(session, failure, Map.of("message", "origin"));
                        throw new IllegalStateException("causal wrapper", failure);
                    }
                    throw failure;
                });
        Throwable selected;
        try (var executor = new ThreadPoolExecutor(3, 3, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>()) {
            @Override protected void afterExecute(Runnable task, Throwable failure) { secondReturned.countDown(); }
        }) {
            selected = org.assertj.core.api.Assertions.catchThrowable(() -> executeMission(
                    engine(state, new InitializingPlanningService(state, plan), executor, definition),
                    session, definition, model, List.of(capability)));
        }
        assertThat(selected).isNotNull();
        var errors = readRecords(session).stream().filter(record -> record.recordType() == TraceRecordType.ERROR_RECORDED).toList();
        assertThat(errors.getFirst().data().path("exceptionMessage").asString()).isEqualTo("t-2");
        String terminalId = session.recordFailure(selected, Map.of("message", "terminal"), null);
        session.finalizeTrace(new ai.loomspan.internal.core.TraceCompletion(ai.loomspan.internal.core.TraceOutcome.FAILED,
                ai.loomspan.internal.runtime.usage.SessionUsageSnapshot.empty(), terminalId, Map.of()));
        if (mode.equals("unrelated")) assertThat(session.terminalDiagnosis()).isEmpty();
        else assertThat(session.terminalDiagnosis()).hasValueSatisfying(diagnosis -> {
            assertThat(diagnosis.skillName()).isEqualTo("default:t-1");
            assertThat(diagnosis.issues().getFirst().path()).isEqualTo("/t-1");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"exhaust", "correct", "unrelated"})
    void assignedChildSchemaDiagnosisBelongsOnlyToTheTerminalVerdict(String mode) {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var session = TestLoomspanSessions.create(3, "default:root-visible-skill");
        var calls = new AtomicInteger();
        String schema = "{\"type\":\"object\",\"properties\":{\"value\":{\"type\":\"number\"}},\"required\":[\"value\"],\"additionalProperties\":false}";
        var callback = new BoundCapability(toolWithSchema("default:invoice-parser", schema, "unused").metadata(), List.of(),
                (args, task, results) -> { calls.incrementAndGet(); return "done"; });
        String invalid = "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{\"value\":null}}";
        String next = mode.equals("correct") ? invalid.replace("null", "1") : mode.equals("unrelated") ? "{broken" : invalid;
        var sequence = new SequenceChatClient(invalid, next, next, next,
                "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"done\"}");
        if (mode.equals("correct")) sequence = new SequenceChatClient(invalid, next,
                "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"done\"}");
        var model = sequence;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var engine = engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor);
            if (mode.equals("correct")) assertThat(executeMission(engine, session, definition(), model, List.of(callback))).isEqualTo("done");
            else {
                Throwable failure = org.assertj.core.api.Assertions.catchThrowable(() -> executeMission(engine, session, definition(), model, List.of(callback)));
                assertThat(failure).isNotNull();
                if (mode.equals("exhaust")) {
                    assertThat(failure).isInstanceOf(ai.loomspan.internal.core.ContractFailures.Owned.class);
                    var diagnosis = ((ai.loomspan.internal.core.ContractFailures.Owned) failure).diagnosis();
                    assertThat(diagnosis.skillName()).isEqualTo("default:invoice-parser");
                    assertThat(diagnosis.stage()).isEqualTo(ai.loomspan.api.SkillContractStage.INPUT_SCHEMA);
                    assertThat(diagnosis.issues().getFirst().path()).isEqualTo("/value");
                } else assertThat(failure).isNotInstanceOf(ai.loomspan.internal.core.ContractFailures.Owned.class);
            }
        }
        assertThat(calls).hasValue(mode.equals("correct") ? 1 : 0);
    }

    @Test
    void cancellationAfterValidProposalPreventsInabilityAcceptance() {
        var cancelled = new IllegalStateException("authoritative cancellation");
        var state = new DefaultExecutionStateService(FIXED_CLOCK) {
            @Override public void recordStepEvent(LoomspanSession session, ai.loomspan.internal.core.ExecutionFrame frame,
                    TraceRecordType type, Map<String, Object> metadata, Object payload) {
                super.recordStepEvent(session, frame, type, metadata, payload);
                if (type == TraceRecordType.STEP_ACTION_VALIDATED && "CANNOT_COMPLETE".equals(metadata.get("stepAction"))) {
                    var binding = ExecutionBindingScope.requireCurrent();
                    binding.requireMission().lifecycle().beginCancellation(binding, cancelled,
                            () -> recordFailure(session, cancelled, Map.of("message", cancelled.getMessage())), false);
                }
            }
        };
        var session = TestLoomspanSessions.create(3, "default:root-visible-skill");
        var model = new SequenceChatClient(inabilityAction("would otherwise be accepted"));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThatThrownBy(() -> executeMission(engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor),
                    session, definition(), model, List.of(tool("default:invoice-parser", "unused")))).isSameAs(cancelled);
        }
        assertThat(model.systemMessagesSeen()).hasSize(1);
        var records = readRecords(session);
        assertThat(records).anyMatch(record -> record.recordType() == TraceRecordType.STEP_ACTION_PROPOSED
                && "CANNOT_COMPLETE".equals(record.metadata().get("stepAction")));
        assertThat(records).filteredOn(record -> record.recordType() == TraceRecordType.ERROR_RECORDED)
                .anySatisfy(record -> assertThat(record.data().path("exceptionMessage").asString()).isEqualTo(cancelled.getMessage()))
                .allSatisfy(record -> assertThat(record.data().has("kind")).isFalse());
        assertThat(records).noneMatch(record -> record.recordType() == TraceRecordType.STEP_COMPLETED);
    }

    @Test
    void owningDeadlineWinsAfterParallelInabilityWasRecorded() {
        var failureAndSiblingStarted = new CountDownLatch(2);
        var state = new DefaultExecutionStateService(FIXED_CLOCK) {
            @Override public void recordStepEvent(LoomspanSession session, ai.loomspan.internal.core.ExecutionFrame frame,
                    TraceRecordType type, Map<String, Object> metadata, Object payload) {
                super.recordStepEvent(session, frame, type, metadata, payload);
                if (type == TraceRecordType.STEP_FAILED && "t-1".equals(metadata.get("assignedTaskId"))) failureAndSiblingStarted.countDown();
            }
        };
        var session = TestLoomspanSessions.create(3, "default:root-visible-skill");
        var definition = definitionWithConcurrency(true);
        var plan = groupedPlan("timeout-after-inability", true);
        var model = new TaskAddressedModel(Map.of("t-2", "default:invoice-parser"), new AtomicReference<>());
        ai.loomspan.internal.model.ModelInteraction interaction = request -> {
            if (request.systemPrompt().contains("--- ASSIGNED TASK ---\nID: t-1"))
                return new ai.loomspan.internal.model.ModelInteractionResult(inabilityAction("Recoverable member"), Map.of());
            assertThat(request.systemPrompt()).contains("--- ASSIGNED TASK ---\nID: t-2");
            return model.call(request);
        };
        var sibling = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), List.of(),
                (arguments, taskId, sources) -> {
                    failureAndSiblingStarted.countDown();
                    try {
                        new CountDownLatch(1).await();
                        throw new AssertionError("Expected deadline interruption");
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("Sibling interrupted", ex);
                    }
                });
        try (var executor = new SerializedMemberTimeoutExecutor(failureAndSiblingStarted)) {
            assertThatThrownBy(() -> executeMission(engine(state, new InitializingPlanningService(state, plan), executor, definition),
                    session, definition, interaction, List.of(sibling))).isExactlyInstanceOf(LoomspanMissionTimeoutException.class);
        }
        assertThat(session.getExecutionPlanSnapshot().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.FAILED, PlanTaskStatus.FAILED, PlanTaskStatus.PENDING);
        var records = readRecords(session);
        assertThat(records).filteredOn(record -> record.recordType() == TraceRecordType.ERROR_RECORDED)
                .anySatisfy(record -> assertThat(record.data().path("kind").asString()).isEqualTo("planner_inability"))
                .anySatisfy(record -> assertThat(record.data().path("classification").asString()).isEqualTo("TERMINAL"));
        assertThat(records).noneMatch(record -> record.recordType() == TraceRecordType.STEP_COMPLETED);
    }

    private static void awaitProbe(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Concurrency probe interrupted", ex);
        }
    }

    @Test
    void nestedMissionTimeoutIsAnOrdinaryMemberFailureAndDoesNotCancelSibling()
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = groupedPlan("plan-nested-timeout", false);
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        LoomspanMissionTimeoutException expectedFailure = new LoomspanMissionTimeoutException(
                "child-session", "nestedPlanner", Duration.ofSeconds(1), new IllegalStateException("child timed out"));
        CountDownLatch siblingFinished = new CountDownLatch(1);
        TaskAddressedModel model = new TaskAddressedModel(Map.of(
                "t-1", "default:invoice-parser",
                "t-2", "default:invoice-parser"), new AtomicReference<>());
        BoundCapability capability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> {
                    if ("t-1".equals(taskId))
                    {
                        try
                        {
                            assertThat(siblingFinished.await(3, TimeUnit.SECONDS)).isTrue();
                        }
                        catch (InterruptedException ex)
                        {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("nested timeout probe interrupted", ex);
                        }
                        throw expectedFailure;
                    }
                    siblingFinished.countDown();
                    return "sibling-result";
                });
        YamlSkillDefinition definition = definitionWithConcurrency(true);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-nested-timeout", "default:test-entry", 3);
        ExecutionBinding binding = TestExecutionBindings.missionBinding(session);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor, definition);
            assertThatThrownBy(() -> ExecutionBindingScope.supplyWith(binding,
                    () -> executeMission(engine, session, definition, model, List.of(capability))))
                    .isSameAs(expectedFailure);
        }

        assertThat(siblingFinished.getCount()).isZero();
        assertThat(binding.requireMission().completedTaskResults()).extracting(MissionContext.CompletedTaskResult::result).contains("sibling-result");
        assertThat(session.getExecutionPlanSnapshot().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.FAILED, PlanTaskStatus.COMPLETED);
    }

    @Test
    void nestedDepthFailureIsAnOrdinaryMemberFailureAndDoesNotCancelSibling()
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = groupedPlan("plan-nested-depth", false);
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        LoomspanStackOverflowException expectedFailure = new LoomspanStackOverflowException(
                "step-loop-nested-depth", 3, "nestedPlanner");
        CountDownLatch siblingFinished = new CountDownLatch(1);
        TaskAddressedModel model = new TaskAddressedModel(Map.of(
                "t-1", "default:invoice-parser",
                "t-2", "default:invoice-parser"), new AtomicReference<>());
        BoundCapability capability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> {
                    if ("t-1".equals(taskId))
                    {
                        try
                        {
                            assertThat(siblingFinished.await(3, TimeUnit.SECONDS)).isTrue();
                        }
                        catch (InterruptedException ex)
                        {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("nested depth probe interrupted", ex);
                        }
                        throw expectedFailure;
                    }
                    siblingFinished.countDown();
                    return "sibling-result";
                });
        YamlSkillDefinition definition = definitionWithConcurrency(true);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-nested-depth", "default:test-entry", 3);
        ExecutionBinding binding = TestExecutionBindings.missionBinding(session);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor, definition);
            assertThatThrownBy(() -> ExecutionBindingScope.supplyWith(binding,
                    () -> executeMission(engine, session, definition, model, List.of(capability))))
                    .isSameAs(expectedFailure);
        }

        assertThat(siblingFinished.getCount()).isZero();
        assertThat(binding.requireMission().completedTaskResults()).extracting(MissionContext.CompletedTaskResult::result).contains("sibling-result");
        assertThat(session.getExecutionPlanSnapshot().status()).isEqualTo(PlanStatus.STALE);
        assertThat(session.getExecutionPlanSnapshot().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.FAILED, PlanTaskStatus.COMPLETED);
        assertThat(readRecords(session).stream().filter(record -> record.recordType() == TraceRecordType.PLAN_UPDATED))
                .hasSize(2);
    }

    @Test
    void followingUnitWaitsForEveryConcurrentGroupMember() throws Exception
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = groupedPlan("plan-following-unit", true);
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        CountDownLatch bothGroupMembersStarted = new CountDownLatch(2);
        CountDownLatch releaseLaterMember = new CountDownLatch(1);
        CountDownLatch followingUnitStarted = new CountDownLatch(1);
        TaskAddressedModel model = new TaskAddressedModel(Map.of(
                "t-1", "default:invoice-parser",
                "t-2", "default:invoice-parser",
                "t-3", "default:invoice-parser"), new AtomicReference<>());
        BoundCapability capability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> {
                    if ("t-1".equals(taskId))
                    {
                        bothGroupMembersStarted.countDown();
                        try
                        {
                            assertThat(bothGroupMembersStarted.await(3, TimeUnit.SECONDS)).isTrue();
                        }
                        catch (InterruptedException ex)
                        {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("following unit probe interrupted", ex);
                        }
                        return "first-result";
                    }
                    if ("t-2".equals(taskId))
                    {
                        bothGroupMembersStarted.countDown();
                        try
                        {
                            assertThat(releaseLaterMember.await(3, TimeUnit.SECONDS)).isTrue();
                        }
                        catch (InterruptedException ex)
                        {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("following unit release interrupted", ex);
                        }
                        return "second-result";
                    }
                    followingUnitStarted.countDown();
                    return "following-result";
                });
        YamlSkillDefinition definition = definitionWithConcurrency(true);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-following-unit", "default:test-entry", 3);
        ExecutionBinding binding = TestExecutionBindings.missionBinding(session);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor();
             ExecutorService callerExecutor = Executors.newSingleThreadExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor, definition);
            Future<String> result = callerExecutor.submit(() -> ExecutionBindingScope.supplyWith(binding,
                    () -> executeMission(engine, session, definition, model, List.of(capability))));

            assertThat(bothGroupMembersStarted.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(followingUnitStarted.await(250, TimeUnit.MILLISECONDS))
                    .as("the following singleton must remain blocked while any group member is running")
                    .isFalse();
            assertThat(binding.requireMission().currentPlan().orElseThrow().findTask("t-3").orElseThrow().status())
                    .isEqualTo(PlanTaskStatus.PENDING);

            releaseLaterMember.countDown();
            assertThat(result.get(3, TimeUnit.SECONDS)).isEqualTo("done");
        }

        assertThat(followingUnitStarted.getCount()).isZero();
        assertThat(session.getExecutionPlanSnapshot().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.COMPLETED, PlanTaskStatus.COMPLETED, PlanTaskStatus.COMPLETED);
    }

    @Test
    void multipleFailuresPropagateEarliestTaskListThrowableRegardlessOfCompletionOrder()
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = groupedPlan("plan-multiple-failures", false);
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        IllegalStateException firstFailure = new IllegalStateException("first failure");
        IllegalArgumentException secondFailure = new IllegalArgumentException("second failure");
        CountDownLatch secondFailed = new CountDownLatch(1);
        TaskAddressedModel model = new TaskAddressedModel(Map.of(
                "t-1", "default:invoice-parser",
                "t-2", "default:invoice-parser"), new AtomicReference<>());
        BoundCapability capability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> {
                    if ("t-2".equals(taskId))
                    {
                        secondFailed.countDown();
                        throw secondFailure;
                    }
                    try
                    {
                        assertThat(secondFailed.await(3, TimeUnit.SECONDS)).isTrue();
                    }
                    catch (InterruptedException ex)
                    {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("multiple failure probe interrupted", ex);
                    }
                    throw firstFailure;
                });
        YamlSkillDefinition definition = definitionWithConcurrency(true);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-multiple-failures", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor, definition);
            assertThatThrownBy(() -> executeMission(engine, session, definition, model, List.of(capability)))
                    .isSameAs(firstFailure);
        }

        assertThat(session.getExecutionPlanSnapshot().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.FAILED, PlanTaskStatus.FAILED);
        assertThat(readRecords(session).stream()
                .filter(record -> record.recordType() == TraceRecordType.ERROR_RECORDED)
                .map(record -> String.valueOf(record.data())))
                .anyMatch(data -> data.contains("first failure"))
                .anyMatch(data -> data.contains("second failure"));
    }

    @Test
    void disabledGroupedTasksRemainSequentialAndRetainParallelGroup() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = new ExecutionPlan(
                "plan-1",
                "default:root-visible-skill",
                Instant.parse("2026-03-15T12:00:00Z"),
                PlanStatus.VALID,
                List.of(
                        new PlanTask("t-1", "Parse first invoice", PlanTaskStatus.PENDING,
                                "default:invoice-parser", "Parse invoice A", List.of(), List.of("parsedA"), "invoice-batch", null),
                        new PlanTask("t-2", "Parse second invoice", PlanTaskStatus.PENDING,
                                "default:invoice-parser", "Parse invoice B", List.of(), List.of("parsedB"), "invoice-batch", null)));
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"CALL_TOOL","taskId":"t-2","toolName":"default:invoice-parser","toolArguments":{"rawText":"INV-2"}}
                """,
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{"rawText":"INV-1"}}
                """,
                """
                {"stepAction":"CALL_TOOL","taskId":"t-2","toolName":"default:invoice-parser","toolArguments":{"rawText":"INV-2"}}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Mission complete"}
                """);
        AtomicInteger routerCalls = new AtomicInteger();
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-real-tool", "default:test-entry", 3);
        BoundCapability realWrappedTool = realToolCallback(stateService, planningService, routerCalls, session);
        YamlSkillDefinition definition = definitionWithConcurrency(false);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor, definition);

            String response = executeMission(
                    engine,
                    session,
                    definition,
                    chatClient,
                    List.of(realWrappedTool));

            assertThat(response).isEqualTo("Mission complete");
        }

        assertThat(routerCalls.get()).isEqualTo(2);
        ExecutionPlan finalPlan = session.getExecutionPlanSnapshot();
        assertThat(finalPlan.findTask("t-1").orElseThrow().status()).isEqualTo(PlanTaskStatus.COMPLETED);
        assertThat(finalPlan.findTask("t-2").orElseThrow().status()).isEqualTo(PlanTaskStatus.COMPLETED);
        assertThat(finalPlan.tasks()).extracting(PlanTask::parallelGroup)
                .containsExactly("invoice-batch", "invoice-batch");

        long linkedTask2Calls = readRecords(session).stream()
                .filter(record -> record.recordType() == TraceRecordType.TOOL_CALL_STARTED)
                .filter(record -> "t-2".equals(record.metadata().get("linkedTaskId")))
                .count();
        assertThat(linkedTask2Calls).isEqualTo(1);
        assertThat(readRecords(session).stream()
                .filter(record -> record.recordType() == TraceRecordType.STEP_STARTED)
                .filter(record -> record.metadata().containsKey("assignedTaskId"))
                .toList())
                .hasSize(2)
                .allSatisfy(record -> assertThat(record.metadata())
                        .containsEntry("parallelGroup", "invoice-batch")
                        .containsEntry("effectiveConcurrency", false));
    }

    @Test
    void executesDependencyReadyTasksInAcceptedOrderAndCorrectsWrongAssignmentWithinOneStep() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = new ExecutionPlan(
                "plan-ordered",
                "default:root-visible-skill",
                Instant.parse("2026-03-15T12:00:00Z"),
                PlanStatus.VALID,
                List.of(
                        new PlanTask("t-1", "Parse invoice", PlanTaskStatus.PENDING,
                                "default:invoice-parser", "Parse the invoice", List.of(), List.of("parsed"), null, null),
                        new PlanTask("t-2", "Look up expenses", PlanTaskStatus.PENDING,
                                "default:expense-lookup", "Find expenses", List.of(), List.of("matches"), null, null)));
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"CALL_TOOL","taskId":"t-2","toolName":"default:expense-lookup","toolArguments":{}}
                """,
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{}}
                """,
                """
                {"stepAction":"CALL_TOOL","taskId":"t-2","toolName":"default:expense-lookup","toolArguments":{}}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Mission complete"}
                """);
        List<String> invocationOrder = new ArrayList<>();
        BoundCapability invoiceParser = new BoundCapability(tool("default:invoice-parser", "parsed").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> {
                    invocationOrder.add(taskId);
                    return "parsed";
                });
        BoundCapability expenseLookup = new BoundCapability(tool("default:expense-lookup", "matches").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> {
                    invocationOrder.add(taskId);
                    return "matches";
                });
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-ordered-assignment", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);
            assertThat(executeMission(engine, session, definition(), chatClient, List.of(invoiceParser, expenseLookup)))
                    .isEqualTo("Mission complete");
        }

        assertThat(invocationOrder).containsExactly("t-1", "t-2");
        assertThat(chatClient.systemMessagesSeen().get(1) + chatClient.userMessagesSeen().get(1))
                .contains("This worker is assigned task 't-1'. Return CALL_TOOL with exactly that taskId or CANNOT_COMPLETE with only a reason.");
        List<TraceRecord> records = readRecords(session);
        assertThat(records.stream()
                .filter(record -> record.recordType() == TraceRecordType.STEP_ACTION_PROPOSED)
                .findFirst()
                .orElseThrow()
                .metadata())
                .containsEntry("planId", "plan-ordered")
                .containsEntry("stepNumber", 1)
                .containsEntry("assignedTaskId", "t-1")
                .containsEntry("taskId", "t-2");
        assertThat(records.stream()
                .filter(record -> record.recordType() == TraceRecordType.STEP_ACTION_REJECTED)
                .findFirst()
                .orElseThrow()
                .metadata())
                .containsEntry("assignedTaskId", "t-1")
                .containsEntry("stepNumber", 1);
    }



    @Test
    void exactOutOfRangeArgumentsRejectBeforeCallbackAndCorrectOnce() {
        String limit = "0.12345678901234567890123456789";
        String outside = "1.23456789012345678901234567891e-1";
        String schema = "{\"type\":\"object\",\"properties\":{\"value\":{\"type\":\"number\",\"maximum\":" + limit + "}},\"required\":[\"value\"],\"additionalProperties\":false}";
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var effects = new AtomicInteger();
        var callback = new BoundCapability(toolWithSchema("default:invoice-parser", schema, "unused").metadata(), List.of(),
                (args, task, results) -> {
                    assertThat(args.get("value")).isEqualTo(new java.math.BigDecimal(limit));
                    effects.incrementAndGet(); return "ok";
                });
        String action = "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{\"value\":%s}}";
        var sequence = new SequenceChatClient(action.formatted(outside), action.formatted(limit),
                "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"done\"}");
        ai.loomspan.internal.model.ModelInteraction model = request -> {
            if (sequence.systemMessagesSeen().size() < 2) assertThat(effects).hasValue(0);
            return sequence.call(request);
        };
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(executeMission(engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor),
                    TestLoomspanSessions.withId("exact-input-bound", "default:test-entry", 3), definition(), model, List.of(callback))).isEqualTo("done");
        }
        assertThat(effects).hasValue(1);
        assertThat(sequence.userMessagesSeen().get(1)).contains(outside, "maximum");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void exactFinalBoundaryCorrectsOrExhaustsWithoutReplayingCompletedWork(boolean exhaust) {
        String limit = "0.12345678901234567890123456789";
        String outside = "0.123456789012345678901234567891";
        var manifest = definition().manifest();
        manifest.setOutputSchema(LoomspanJacksonCodecs.defaults().schemaTree().readTree(
                "{\"type\":\"object\",\"properties\":{\"value\":{\"type\":\"number\",\"maximum\":" + limit + "}},\"required\":[\"value\"],\"additionalProperties\":false}"));
        manifest.setOutputSchemaMaxRetries(1);
        var definition = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var effects = new AtomicInteger();
        var callback = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), List.of(),
                (args, task, results) -> { effects.incrementAndGet(); return "retained successful result"; });
        String action = "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":{\"value\":%s}}";
        var sequence = new SequenceChatClient(
                "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}",
                action.formatted(outside), action.formatted(exhaust ? outside : limit));
        var session = TestLoomspanSessions.withId("exact-final-bound", "default:test-entry", 3);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var engine = engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor);
            if (exhaust) assertThatThrownBy(() -> executeMission(engine, session, definition, sequence, List.of(callback)))
                    .hasMessageContaining("validation exhausted")
                    .satisfies(error -> {
                        var diagnosis = ((ai.loomspan.internal.core.ContractFailures.Owned) error).diagnosis();
                        assertThat(diagnosis.stage()).isEqualTo(ai.loomspan.api.SkillContractStage.OUTPUT_SCHEMA);
                        assertThat(diagnosis.issues().getFirst().path()).isEqualTo("/value");
                    });
            else assertThat(LoomspanJacksonCodecs.defaults().schemaTree().readTree(executeMission(engine, session, definition, sequence, List.of(callback)))
                    .path("value").decimalValue()).isEqualByComparingTo(limit);
        }
        assertThat(effects).hasValue(1);
        assertThat(session.getExecutionPlanSnapshot().findTask("t-1").orElseThrow().status()).isEqualTo(PlanTaskStatus.COMPLETED);
        assertThat(sequence.systemMessagesSeen()).hasSize(3);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void nullArgumentRootCorrectsBeforeAnyEffectsOrExhausts(boolean exhaust) {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var session = TestLoomspanSessions.withId("null-root", "default:test-entry", 3);
        var count = new AtomicInteger();
        String invalid = "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":null}";
        String valid = invalid.replace("null", "{}");
        var sequence = new SequenceChatClient(invalid, exhaust ? invalid : valid,
                "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"done\"}");
        var metadata = toolWithSchema("default:invoice-parser",
                "{\"type\":\"object\",\"properties\":{\"optional\":{\"type\":\"string\"}},\"additionalProperties\":false}", "unused").metadata();
        var callback = new BoundCapability(metadata, List.of(), (args, task, results) -> {
            assertThat(args).isEmpty(); count.incrementAndGet(); return "ok";
        });
        assertThat(callback.dispatchEligibility().eligible()).isFalse();
        ai.loomspan.internal.model.ModelInteraction model = request -> {
            if (sequence.systemMessagesSeen().size() < 2) assertThat(count).hasValue(0);
            return sequence.call(request);
        };
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var engine = engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor);
            if (exhaust) assertThatThrownBy(() -> executeMission(engine, session, definition(), model, List.of(callback)))
                    .hasMessageContaining("after 2 attempts");
            else assertThat(executeMission(engine, session, definition(), model, List.of(callback))).isEqualTo("done");
        }
        assertThat(count).hasValue(exhaust ? 0 : 1);
        assertThat(sequence.systemMessagesSeen()).hasSize(exhaust ? 2 : 3);
        assertThat(sequence.systemMessagesSeen().get(1)).contains("t-1");
        assertThat(sequence.userMessagesSeen().get(1)).contains("explicit null", "toolArguments");
    }

    @Test
    void omittedArgumentsRetainEmptyObjectSemantics() {
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var count = new AtomicInteger();
        var callback = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), List.of(),
                (args, task, results) -> { assertThat(args).isEmpty(); count.incrementAndGet(); return "ok"; });
        var model = new SequenceChatClient(
                "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\"}",
                "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"done\"}");
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(executeMission(engine(state, new InitializingPlanningService(state, singleTaskPlan()), executor),
                    TestLoomspanSessions.withId("omit-root", "default:test-entry", 3), definition(), model, List.of(callback))).isEqualTo("done");
        }
        assertThat(count).hasValue(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void modelDecimalsReachCallbacksAndFinalTreesExactly(boolean bareFinal) {
        String fraction = "0.12345678901234567890123456789";
        String exponent = "1.2345678901234567890123456789e-20";
        String object = "{\"nested\":[" + fraction + ", {\"exponent\":" + exponent + "}],\"integer\":123456789012345678901234567890}";
        var state = new DefaultExecutionStateService(FIXED_CLOCK);
        var observed = new AtomicReference<Map<String,Object>>();
        var callback = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), List.of(),
                (args, task, results) -> { observed.set(args); return "ok"; });
        var model = new SequenceChatClient(
                "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":" + object + "}",
                bareFinal ? object : "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":" + object + "}");
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var engine = new StepLoopMissionExecutionEngine(new InitializingPlanningService(state, singleTaskPlan()), state,
                    Duration.ofSeconds(5), executor, new NoOpSessionUsageService(),
                    (sessionArg, definitionArg, objectiveArg, inputArg) -> new ai.loomspan.internal.runtime.attachment.RenderedMissionInput(objectiveArg, List.of(), Map.of(), Map.of()), new tools.jackson.databind.json.JsonMapper());
            String result = executeMission(engine, TestLoomspanSessions.withId("exact-action", "default:test-entry", 3), definition(), model, List.of(callback));
            var exact = LoomspanJacksonCodecs.defaults().schemaTree();
            assertThat(exact.readTree(result)).isEqualTo(exact.readTree(object));
        }
        var nested = (List<?>) observed.get().get("nested");
        assertThat(nested.get(0)).isEqualTo(new java.math.BigDecimal(fraction));
        assertThat(((Map<?,?>) nested.get(1)).get("exponent")).isEqualTo(new java.math.BigDecimal(exponent));
    }

    @Test
    void preservesExplicitNullArgumentsInTheStepLoopToolPath()
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = new ExecutionPlan("plan-null", "default:root-visible-skill",
                Instant.parse("2026-03-15T12:00:00Z"), PlanStatus.VALID, List.of(new PlanTask("t-1", "Parse invoice", PlanTaskStatus.PENDING,
                        "default:invoice-parser", "Parse invoice", List.of(), List.of("parsed"), null, null)));
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                """
                {"stepAction":"CALL_TOOL","taskId":"t-1","toolName":"default:invoice-parser","toolArguments":{"rawText":null}}
                """,
                """
                {"stepAction":"FINAL_RESPONSE","finalResponse":"Mission complete"}
                """);
        AtomicReference<Map<String, Object>> observedArguments = new AtomicReference<>();
        BoundCapability template = tool("default:invoice-parser", "unused");
        BoundCapability capability = new BoundCapability(template.metadata(), java.util.List.of(), (arguments, taskId, sourceResults) -> {
            observedArguments.set(arguments);
            return "parsed";
        });
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-null", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor);
            assertThat(executeMission(engine, session, definition(), chatClient, List.of(capability)))
                    .isEqualTo("Mission complete");
        }

        assertThat(observedArguments.get()).containsEntry("rawText", null);
    }

    @Test
    void rejectsWholeGroupedUnitBeforeAdmissionWhenFinalSynthesisWouldNotFit()
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = new ExecutionPlan("plan-budget", "default:root-visible-skill",
                Instant.parse("2026-03-15T12:00:00Z"), PlanStatus.VALID,
                List.of(
                        new PlanTask("t-1", "First", PlanTaskStatus.PENDING, "default:invoice-parser", "first",
                                List.of(), List.of(), "batch", null),
                        new PlanTask("t-2", "Second", PlanTaskStatus.PENDING, "default:invoice-parser", "second",
                                List.of(), List.of(), "batch", null)));
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        AtomicInteger invocations = new AtomicInteger();
        BoundCapability capability = new BoundCapability(tool("default:invoice-parser", "unused").metadata(), java.util.List.of(),
                (arguments, taskId, sourceResults) -> {
                    invocations.incrementAndGet();
                    return "done";
                });
        YamlSkillDefinition definition = definitionWithMaxSteps(2);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-group-budget", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor, definition);
            assertThatThrownBy(() -> executeMission(engine, session, definition, new SequenceChatClient(), List.of(capability)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("exhausted 2 steps");
        }

        assertThat(invocations).hasValue(0);
        assertThat(session.getExecutionPlanSnapshot().tasks()).extracting(PlanTask::status)
                .containsExactly(PlanTaskStatus.PENDING, PlanTaskStatus.PENDING);
        assertThat(readRecords(session)).noneMatch(record -> record.recordType() == TraceRecordType.PLAN_UPDATED);
    }

    @Test
    void admitsExactlyNAssignmentsPlusFinalAtMaxStepsNPlusOne()
    {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = new ExecutionPlan("plan-exact-budget", "default:root-visible-skill",
                Instant.parse("2026-03-15T12:00:00Z"), PlanStatus.VALID,
                List.of(
                        new PlanTask("t-1", "First", PlanTaskStatus.PENDING, "default:invoice-parser", "first",
                                List.of(), List.of(), null, null),
                        new PlanTask("t-2", "Second", PlanTaskStatus.PENDING, "default:expense-lookup", "second",
                                List.of(), List.of(), null, null)));
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient(
                "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-1\",\"toolName\":\"default:invoice-parser\",\"toolArguments\":{}}",
                "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"t-2\",\"toolName\":\"default:expense-lookup\",\"toolArguments\":{}}",
                "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"done\"}");
        YamlSkillDefinition definition = definitionWithMaxSteps(3);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "step-loop-exact-budget", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor())
        {
            StepLoopMissionExecutionEngine engine = engine(stateService, planningService, missionExecutor, definition);
            assertThat(executeMission(engine, session, definition, chatClient,
                    List.of(tool("default:invoice-parser", "first"), tool("default:expense-lookup", "second"))))
                    .isEqualTo("done");
        }

        assertThat(readRecords(session).stream().filter(record -> record.recordType() == TraceRecordType.STEP_STARTED))
                .extracting(record -> record.metadata().get("stepNumber"))
                .containsExactly(1, 2, 3);
        assertThat(readRecords(session).stream()
                .filter(record -> record.recordType() == TraceRecordType.STEP_STARTED)
                .filter(record -> record.metadata().containsKey("assignedTaskId")))
                .hasSize(2)
                .allSatisfy(record -> assertThat(record.metadata())
                        .containsEntry("effectiveConcurrency", false)
                        .doesNotContainKey("parallelGroup"));
    }

    @Test
    void rejectsNonPositiveMaxStepsBeforeLoopStarts() {
        DefaultExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        ExecutionPlan plan = singleTaskPlan();
        PlanningService planningService = new InitializingPlanningService(stateService, plan);
        SequenceChatClient chatClient = new SequenceChatClient();
        YamlSkillManifest manifest = new YamlSkillManifest();
        manifest.setName("root-visible-skill");
        manifest.setDescription("default-rootVisibleSkill");
        manifest.setModel("gpt-5");
        manifest.setPlanningMode(true);
        manifest.setMaxSteps(0);
        YamlSkillDefinition invalidDefinition = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("step-loop-max-steps-zero", "default:test-entry", 3);

        try (ExecutorService missionExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            StepLoopMissionExecutionEngine engine = engine(
                    stateService,
                    planningService,
                    missionExecutor,
                    invalidDefinition);

            assertThatThrownBy(() -> executeMission(
                    engine,
                    session,
                    invalidDefinition,
                    chatClient,
                    List.of(tool("default:invoice-parser", "{\"vendor\":\"Acme\"}"))))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("max_steps > 0")
                    .hasMessageContaining("was 0");
        }
    }

    private static StepLoopMissionExecutionEngine engine(DefaultExecutionStateService stateService,
                                                         PlanningService planningService,
                                                         ExecutorService missionExecutor) {
        return engine(stateService, planningService, missionExecutor, definition());
    }

    private static String executeMission(StepLoopMissionExecutionEngine engine,
                                         LoomspanSession session,
                                         YamlSkillDefinition definition,
                                         ai.loomspan.internal.model.ModelInteraction chatClient,
                                         List<BoundCapability> visibleTools) {
        return executeMission(engine, session, definition, "Check duplicate invoices", null, chatClient, visibleTools);
    }

    private static String executeMission(StepLoopMissionExecutionEngine engine,
                                         LoomspanSession session,
                                         YamlSkillDefinition definition,
                                         String objective,
                                         @Nullable Map<String, Object> missionInput,
                                         ai.loomspan.internal.model.ModelInteraction chatClient,
                                         List<BoundCapability> visibleTools) {
        ExecutionBinding binding = ExecutionBindingScope.current()
                .orElseGet(() -> TestExecutionBindings.missionBinding(session));
        try
        {
            return ExecutionBindingScope.supplyWith(binding, () -> engine.executeMission(
                    session, definition, objective, missionInput, chatClient, visibleTools, true, null));
        }
        finally
        {
            var mission = binding.requireMission();
            session.replaceRetainedRootState(
                    mission.currentPlan().orElse(null),
                    mission.lastLinterOutcome().orElse(null),
                    mission.lastOutputSchemaOutcome().orElse(null));
        }
    }

    private static void assertExecutorBindingsCleared(ExecutorService executor, int workerCount) throws Exception
    {
        CountDownLatch allWorkersOccupied = new CountDownLatch(workerCount);
        List<Future<Optional<ExecutionBinding>>> probes = new ArrayList<>(workerCount);
        for (int index = 0; index < workerCount; index++)
        {
            probes.add(executor.submit(() -> {
                allWorkersOccupied.countDown();
                assertThat(allWorkersOccupied.await(3, TimeUnit.SECONDS))
                        .as("every reusable executor thread must participate in binding cleanup verification")
                        .isTrue();
                return ExecutionBindingScope.current();
            }));
        }
        for (Future<Optional<ExecutionBinding>> probe : probes)
        {
            assertThat(probe.get(3, TimeUnit.SECONDS)).isEmpty();
        }
    }

    private static StepLoopMissionExecutionEngine engine(DefaultExecutionStateService stateService,
                                                         PlanningService planningService,
                                                         ExecutorService missionExecutor,
                                                         YamlSkillDefinition definition) {
        return engine(stateService, planningService, missionExecutor, definition, Duration.ofSeconds(5));
    }

    private static StepLoopMissionExecutionEngine engine(DefaultExecutionStateService stateService,
                                                         PlanningService planningService,
                                                         ExecutorService missionExecutor,
                                                         YamlSkillDefinition definition,
                                                         Duration missionTimeout) {
        return new StepLoopMissionExecutionEngine(
                planningService,
                stateService,
                missionTimeout,
                missionExecutor,
                new NoOpSessionUsageService(), new ai.loomspan.internal.runtime.attachment.DefaultMissionInputMaterializer(new ai.loomspan.internal.vfs.DefaultRefResolver(new ai.loomspan.internal.vfs.SessionLocalVirtualFileSystem(java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "loomspan-test-vfs")))));
    }

    private static YamlSkillDefinition definition() {
        return definition("default:root-visible-skill");
    }

    private static YamlSkillDefinition definition(String name) {
        YamlSkillManifest manifest = new YamlSkillManifest();
        manifest.setName(ai.loomspan.internal.core.SkillIdentity.parse(name).localName());
        manifest.setDescription(name);
        manifest.setModel("gpt-5");
        manifest.setPlanningMode(true);
        return new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
    }

    private static YamlSkillDefinition definitionWithMaxSteps(int maxSteps)
    {
        YamlSkillManifest manifest = new YamlSkillManifest();
        manifest.setName("root-visible-skill");
        manifest.setDescription("default-rootVisibleSkill");
        manifest.setModel("gpt-5");
        manifest.setPlanningMode(true);
        manifest.setMaxSteps(maxSteps);
        return new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
    }

    private static YamlSkillDefinition definitionWithConcurrency(boolean concurrency)
    {
        YamlSkillManifest manifest = new YamlSkillManifest();
        manifest.setName("root-visible-skill");
        manifest.setDescription("default-rootVisibleSkill");
        manifest.setModel("gpt-5");
        manifest.setPlanningMode(true);
        manifest.setConcurrency(concurrency);
        return new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
    }

    private static YamlSkillDefinition definitionWithPrompt() {
        YamlSkillManifest manifest = new YamlSkillManifest();
        manifest.setName("root-visible-skill");
        manifest.setDescription("default-rootVisibleSkill");
        manifest.setModel("gpt-5");
        manifest.setPlanningMode(true);
        manifest.setPrompt("STEP_PROMPT_SENTINEL");
        return new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
    }

    private static YamlSkillDefinition attachmentDefinition() {
        YamlSkillManifest manifest = new YamlSkillManifest();
        manifest.setName("root-visible-skill");
        manifest.setDescription("default-rootVisibleSkill");
        manifest.setModel("gpt-5");
        manifest.setPlanningMode(true);
        manifest.setInputSchema(attachmentInputSchema());
        return new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
    }

    private static tools.jackson.databind.JsonNode attachmentInputSchema() {
        return LoomspanJacksonCodecs.defaults().schemaTree().readTree("""
                {"type":"object","required":["image"],"additionalProperties":false,
                 "properties":{"image":{"type":"string","x-loomspan-attachment":true}}}
                """);
    }

    private static ByteArrayResource imageResource(String filename, String content) {
        byte[] marker = content.getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[marker.length + 4];
        bytes[0] = (byte) 0xFF;
        bytes[1] = (byte) 0xD8;
        bytes[2] = (byte) 0xFF;
        System.arraycopy(marker, 0, bytes, 3, marker.length);
        bytes[bytes.length - 1] = (byte) 0xD9;
        return new ByteArrayResource(bytes) {
            @Override
            public String getFilename() {
                return filename;
            }
        };
    }

    private static YamlSkillDefinition definitionWithOutputSchema() {
        YamlSkillManifest manifest = new YamlSkillManifest();
        manifest.setName("root-visible-skill");
        manifest.setDescription("default-rootVisibleSkill");
        manifest.setModel("gpt-5");
        manifest.setPlanningMode(true);
        manifest.setOutputSchemaMaxRetries(1);
        tools.jackson.databind.node.ObjectNode schema = LoomspanJacksonCodecs.defaults().schemaTree().createObjectNode();
        schema.put("type", "object");
        schema.put("additionalProperties", false);
        tools.jackson.databind.node.ObjectNode resultField = LoomspanJacksonCodecs.defaults().schemaTree().createObjectNode();
        resultField.put("type", "string");
        schema.set("properties", LoomspanJacksonCodecs.defaults().schemaTree().valueToTree(Map.of("result", resultField)));
        schema.set("required", LoomspanJacksonCodecs.defaults().schemaTree().valueToTree(List.of("result")));
        manifest.setOutputSchema(schema);
        return new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
    }

    private static YamlSkillDefinition definitionWithOutputSchemaAndEvidenceContract() {
        YamlSkillManifest manifest = new YamlSkillManifest();
        manifest.setName("root-visible-skill");
        manifest.setDescription("default-rootVisibleSkill");
        manifest.setModel("gpt-5");
        manifest.setPlanningMode(true);
        manifest.setOutputSchemaMaxRetries(1);
        tools.jackson.databind.node.ObjectNode schema = LoomspanJacksonCodecs.defaults().schemaTree().createObjectNode();
        schema.put("type", "object");
        schema.put("additionalProperties", false);
        tools.jackson.databind.node.ObjectNode resultField = LoomspanJacksonCodecs.defaults().schemaTree().createObjectNode();
        resultField.put("type", "string");
        tools.jackson.databind.node.ObjectNode reasoningField = LoomspanJacksonCodecs.defaults().schemaTree().createObjectNode();
        reasoningField.put("type", "string");
        schema.set("properties", LoomspanJacksonCodecs.defaults().schemaTree().valueToTree(Map.of(
                "result", resultField,
                "reasoning", reasoningField)));
        schema.set("required", LoomspanJacksonCodecs.defaults().schemaTree().valueToTree(List.of("result")));
        manifest.setOutputSchema(schema);
        Map<String, String> contract = Map.of(
                "result", "default:invoice-parser",
                "reasoning", "default:expense-lookup");
        return new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest,
                EXECUTION_CONFIGURATION,
                ai.loomspan.internal.runtime.evidence.TestEvidenceContracts.compiled(contract));
    }

    private static YamlSkillDefinition definitionWithRegexLinter() {
        return definitionWithRegexLinter(1);
    }

    private static YamlSkillDefinition definitionWithRegexLinter(int maxRetries) {
        YamlSkillManifest manifest = new YamlSkillManifest();
        manifest.setName("root-visible-skill");
        manifest.setDescription("default-rootVisibleSkill");
        manifest.setModel("gpt-5");
        manifest.setPlanningMode(true);
        YamlSkillManifest.LinterManifest linter = new YamlSkillManifest.LinterManifest();
        linter.setType("regex");
        linter.setMaxRetries(maxRetries);
        YamlSkillManifest.RegexManifest regex = new YamlSkillManifest.RegexManifest();
        regex.setPattern("^APPROVED:.*$");
        regex.setMessage("Must start with APPROVED:");
        linter.setRegex(regex);
        manifest.setLinter(linter);
        return new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, EXECUTION_CONFIGURATION);
    }

    private static ExecutionPlan singleTaskPlan() {
        return new ExecutionPlan(
                "plan-1",
                "default:root-visible-skill",
                Instant.parse("2026-03-15T12:00:00Z"),
                PlanStatus.VALID,
                List.of(new PlanTask("t-1", "Parse invoice", PlanTaskStatus.PENDING,
                        "default:invoice-parser", "Extract invoice data", List.of(), List.of("parsedInvoice"), null, null)));
    }

    private static ExecutionPlan twoTaskPlan() {
        return new ExecutionPlan(
                "plan-1",
                "default:root-visible-skill",
                Instant.parse("2026-03-15T12:00:00Z"),
                PlanStatus.VALID,
                List.of(
                        new PlanTask("t-1", "Parse invoice", PlanTaskStatus.PENDING,
                                "default:invoice-parser", "Extract invoice data", List.of(), List.of("parsedInvoice"), null, null),
                        new PlanTask("t-2", "Look up expenses", PlanTaskStatus.PENDING,
                                "default:expense-lookup", "Find matching expenses", List.of("t-1"), List.of("expenses"), null, null)));
    }

    private static ExecutionPlan groupedPlan(String planId, boolean includeLaterUnit)
    {
        List<PlanTask> tasks = new ArrayList<>(List.of(
                new PlanTask("t-1", "First", PlanTaskStatus.PENDING,
                        "default:invoice-parser", "first", List.of(), List.of(), "batch", null),
                new PlanTask("t-2", "Second", PlanTaskStatus.PENDING,
                        "default:invoice-parser", "second", List.of(), List.of(), "batch", null)));
        if (includeLaterUnit)
        {
            tasks.add(new PlanTask("t-3", "Later", PlanTaskStatus.PENDING,
                    "default:invoice-parser", "later", List.of("t-1"), List.of(), null, null));
        }
        return new ExecutionPlan(planId, "default:root-visible-skill", Instant.parse("2026-03-15T12:00:00Z"),
                PlanStatus.VALID, tasks);
    }

    private static BoundCapability directTool(String name, String result) {
        return toolWithSchema(name, "{\"type\":\"object\",\"additionalProperties\":false}", result);
    }

    private static BoundCapability tool(String name, String result) {
        return new BoundCapability(
                ai.loomspan.testkit.TestBoundCapabilities.capability(name).metadata(), java.util.List.of(),
                (arguments, linkedTaskId, sourceResults) -> result);
    }

    private static BoundCapability toolWithSchema(String name, String inputSchema, String result) {
        return new BoundCapability(
                ai.loomspan.testkit.TestBoundCapabilities.capability(name, inputSchema).metadata(), java.util.List.of(),
                (arguments, linkedTaskId, sourceResults) -> result);
    }

    private static BoundCapability toolWithContract(String name, String inputSchema, String contractSchema, String result) {
        return new BoundCapability(
                ai.loomspan.testkit.TestBoundCapabilities.contractAware(name, inputSchema, contractSchema).metadata(), java.util.List.of(),
                (arguments, linkedTaskId, sourceResults) -> result);
    }

    private static BoundCapability failingTool(String name) {
        return new BoundCapability(
                ai.loomspan.testkit.TestBoundCapabilities.capability(name).metadata(), java.util.List.of(),
                (arguments, linkedTaskId, sourceResults) -> { throw new IllegalStateException("parser exploded"); });
    }

    private static BoundCapability realToolCallback(DefaultExecutionStateService stateService,
                                                 PlanningService planningService,
                                                 AtomicInteger routerCalls,
                                                 LoomspanSession session) {
        CapabilityMetadata capability = new CapabilityMetadata(
                "yaml:default:invoice-parser",
                "default:invoice-parser",
                "default:invoice-parser",
                SkillExecutionDescriptor.from(EXECUTION_CONFIGURATION), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "unused",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic("default:invoice-parser", "default:invoice-parser"),
                null);
        CapabilityExecutionRouter router = mock(CapabilityExecutionRouter.class);
        when(router.execute(eq(capability), any(), eq(session), any())).thenAnswer(invocation -> {
            routerCalls.incrementAndGet();
            @SuppressWarnings("unchecked")
            Map<String, Object> arguments = (Map<String, Object>) invocation.getArgument(1);
            return Map.of("invoice", arguments.get("rawText"));
        });
        DefaultCapabilityInvoker factory = new DefaultCapabilityInvoker(router, planningService, stateService);
        return factory.bind(session, definition(), List.of(capability), null).getFirst();
    }

    private static List<TraceRecord> readRecords(LoomspanSession session) {
        List<TraceRecord> records = new ArrayList<>();
        session.readTraceRecords(records::add);
        return records;
    }

    private static String inabilityAction(String reason) {
        return LoomspanJacksonCodecs.defaults().planningJson().writeValueAsString(
                Map.of("stepAction", "CANNOT_COMPLETE", "reason", reason));
    }

    private static TraceRecord assertStepInabilityTrace(List<TraceRecord> records, String response, String reason, int step) {
        var failure = records.stream().filter(record -> record.recordType() == TraceRecordType.ERROR_RECORDED).toList();
        assertThat(failure).hasSize(1);
        var recorded = failure.getFirst();
        assertThat(recorded.frameType()).isEqualTo(TraceFrameType.STEP_EXECUTION);
        assertThat(recorded.route()).endsWith("#step-" + step);
        assertThat(recorded.data().path("planId").asString()).isEqualTo("plan-1");
        assertThat(recorded.data().path("stepNumber").asInt()).isEqualTo(step);
        assertThat(recorded.data().path("classification").asString()).isEqualTo("RECOVERABLE");
        assertThat(recorded.data().path("kind").asString()).isEqualTo("planner_inability");
        assertThat(recorded.data().path("exceptionMessage").asString()).isEqualTo(reason);
        assertThat(recorded.metadata()).doesNotContainKeys("causedByFailureId", "attemptId", "retrySequenceId");
        var diagnostics = recorded.data().path("diagnostics");
        assertThat(diagnostics).extracting(node -> node.path("kind").asString())
                .containsExactly("JAVA_STACK_TRACE", "PLANNER_INABILITY_SIGNAL");
        var signal = diagnostics.get(1);
        assertThat(signal.path("contentType").asString()).isEqualTo("text/plain; charset=utf-8");
        assertThat(signal.path("truncated").asBoolean()).isFalse();
        assertThat(signal.path("text").asString()).isEqualTo(response);
        assertThat(records).filteredOn(record -> record.recordType() == TraceRecordType.STEP_ACTION_PROPOSED)
                .singleElement().satisfies(proposal -> {
                    assertThat(proposal.frameId()).isEqualTo(recorded.frameId());
                    assertThat(proposal.sequence()).isLessThan(recorded.sequence());
                    assertThat(proposal.metadata()).containsEntry("stepAction", "CANNOT_COMPLETE");
                });
        assertThat(records).filteredOn(record -> record.recordType() == TraceRecordType.STEP_FAILED)
                .singleElement().satisfies(failed -> {
                    assertThat(failed.frameId()).isEqualTo(recorded.frameId());
                    assertThat(failed.metadata()).containsEntry("stepAction", "CANNOT_COMPLETE")
                            .containsEntry("failureId", recorded.metadata().get("failureId"));
                });
        return recorded;
    }

    private static final class InitializingPlanningService implements PlanningService {

        private final DefaultExecutionStateService stateService;
        private final DefaultPlanningService delegate;
        private final ExecutionPlan initialPlan;

        private InitializingPlanningService(DefaultExecutionStateService stateService, ExecutionPlan initialPlan) {
            this.stateService = stateService;
            this.delegate = new DefaultPlanningService(stateService);
            this.initialPlan = initialPlan;
        }

        @Override
        public Optional<ExecutionPlan> initializePlan(LoomspanSession session,
                                                      String objective,
                                                      @Nullable Map<String, Object> missionInput,
                                                      YamlSkillDefinition definition,
                                                      ai.loomspan.internal.model.ModelInteraction chatClient,
                                                      List<BoundCapability> visibleTools) {
            stateService.storePlan(initialPlan);
            stateService.logPlanCreated(session, initialPlan, Map.of(
                    "attemptId", "attempt-initial-plan",
                    "retrySequenceId", "retry-initial-plan"));
            return Optional.of(initialPlan);
        }

        @Override
        public Optional<String> markToolStarted(LoomspanSession session,
                                                ai.loomspan.internal.core.CapabilityMetadata capability) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<ExecutionPlan> markToolCompleted(LoomspanSession session,
                                                         String taskId,
                                                         String capabilityName) {
            return delegate.markToolCompleted(session, taskId, capabilityName);
        }

        @Override
        public Optional<ExecutionPlan> markToolFailed(LoomspanSession session,
                                                      String taskId,
                                                      String capabilityName,
                                                      RuntimeException ex) {
            return delegate.markToolFailed(session, taskId, capabilityName, ex);
        }
    }

    private static final class StubYamlSkillCatalog extends YamlSkillCatalog {

        private final YamlSkillDefinition definition;

        private StubYamlSkillCatalog(YamlSkillDefinition definition) {
            super(new ai.loomspan.autoconfigure.LoomspanProperties(),
                    new ai.loomspan.autoconfigure.LoomspanProperties.Skills());
            this.definition = definition;
        }

        @Override
        public YamlSkillDefinition getSkill(String name) {
            return definition.manifest().getName().equals(name) ? definition : null;
        }
    }

    private static final class SequenceChatClient implements ai.loomspan.internal.model.ModelInteraction {

        private final Deque<String> responses = new ArrayDeque<>();
        private RuntimeException failureAfterResponses;
        private final List<String> systemMessagesSeen = new ArrayList<>();
        private final List<String> userMessagesSeen = new ArrayList<>();
        private final List<CapturedMedia> userMediaSeen = new ArrayList<>();

        private SequenceChatClient(String... responses) {
            this.responses.addAll(List.of(responses));
        }

        List<String> systemMessagesSeen() {
            return systemMessagesSeen;
        }

        List<String> userMessagesSeen() {
            return userMessagesSeen;
        }

        List<CapturedMedia> userMediaSeen() {
            return userMediaSeen;
        }

        @Override
        public ai.loomspan.internal.model.ModelInteractionResult call(
                ai.loomspan.internal.model.ModelInteractionRequest request) {
            systemMessagesSeen.add(request.systemPrompt());
            userMessagesSeen.add(request.input().userText());
            request.input().attachments().forEach(attachment -> {
                try (var input = attachment.resource().getInputStream()) { input.readAllBytes(); }
                catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
                userMediaSeen.add(new CapturedMedia(MimeType.valueOf(attachment.contentType()), attachment.resource()));
            });
            if (responses.peekFirst() == BLOCK_UNTIL_INTERRUPTED) {
                responses.removeFirst();
                try {
                    new java.util.concurrent.CountDownLatch(1).await();
                }
                catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("model interaction interrupted", ex);
                }
            }
            String next = responses.pollFirst();
            if (next == null) {
                if (failureAfterResponses != null) throw failureAfterResponses;
                throw new IllegalStateException("No more queued chat responses");
            }
            return new ai.loomspan.internal.model.ModelInteractionResult(next, Map.of(
                    ai.loomspan.internal.core.ModelTraceContext.RESPONSE_ATTEMPT_CONTEXT_KEY,
                    request.traceContext().nextAttempt()));
        }

        private record CapturedMedia(MimeType mimeType, Resource resource) {
        }
    }

    @SuppressWarnings("unchecked")
    private static void assertTransition(TraceRecord record, String kind, List<String> taskIds,
            @Nullable String parallelGroup, @Nullable Boolean effectiveConcurrency, @Nullable String outcome)
    {
        assertThat(record.metadata()).containsKey("transition");
        Map<String, Object> transition = (Map<String, Object>) record.metadata().get("transition");
        assertThat(transition)
                .containsEntry("kind", kind)
                .containsEntry("taskIds", taskIds)
                .containsEntry("parallelGroup", parallelGroup);
        if (kind.equals("ADMISSION"))
        {
            assertThat(transition).containsOnlyKeys("kind", "taskIds", "parallelGroup", "effectiveConcurrency")
                    .containsEntry("effectiveConcurrency", effectiveConcurrency);
        }
        else
        {
            assertThat(transition).containsOnlyKeys("kind", "taskIds", "parallelGroup", "outcome")
                    .containsEntry("outcome", outcome);
        }
    }

    private static final class RejectThirdSubmissionExecutor extends AbstractExecutorService
    {
        private final ExecutorService delegate = Executors.newVirtualThreadPerTaskExecutor();
        private final RejectedExecutionException rejection;
        private final CountDownLatch firstWorkerReturned = new CountDownLatch(1);
        private final AtomicInteger submissions = new AtomicInteger();

        private RejectThirdSubmissionExecutor(RejectedExecutionException rejection)
        {
            this.rejection = rejection;
        }

        int submissions() { return submissions.get(); }

        @Override
        public void execute(Runnable command)
        {
            int ordinal = submissions.incrementAndGet();
            if (ordinal == 3)
            {
                try
                {
                    if (!firstWorkerReturned.await(2, TimeUnit.SECONDS))
                    {
                        throw new AssertionError("first group worker did not return before rejection");
                    }
                }
                catch (InterruptedException ex)
                {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("rejection coordination was interrupted", ex);
                }
                throw rejection;
            }
            if (ordinal == 2)
            {
                delegate.execute(() -> {
                    try { command.run(); }
                    finally { firstWorkerReturned.countDown(); }
                });
                return;
            }
            delegate.execute(command);
        }

        @Override public void shutdown() { delegate.shutdown(); }
        @Override public List<Runnable> shutdownNow() { return delegate.shutdownNow(); }
        @Override public boolean isShutdown() { return delegate.isShutdown(); }
        @Override public boolean isTerminated() { return delegate.isTerminated(); }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException
        {
            return delegate.awaitTermination(timeout, unit);
        }
    }

    private static final class PauseAfterFirstGroupSubmissionExecutor extends AbstractExecutorService
    {
        private final ExecutorService delegate = Executors.newVirtualThreadPerTaskExecutor();
        private final CountDownLatch firstGroupMemberSubmitted = new CountDownLatch(1);
        private final AtomicInteger submissions = new AtomicInteger();

        int submissions() { return submissions.get(); }

        boolean firstGroupMemberSubmitted() { return firstGroupMemberSubmitted.getCount() == 0; }

        @Override
        public void execute(Runnable command)
        {
            int ordinal = submissions.incrementAndGet();
            delegate.execute(command);
            if (ordinal != 2) return;
            firstGroupMemberSubmitted.countDown();
            try
            {
                new CountDownLatch(1).await();
            }
            catch (InterruptedException ignored)
            {
                // Return from submit with the interrupt cleared so the lifecycle gate, not the thread flag, stops dispatch.
            }
        }

        @Override public void shutdown() { delegate.shutdown(); }
        @Override public List<Runnable> shutdownNow() { return delegate.shutdownNow(); }
        @Override public boolean isShutdown() { return delegate.isShutdown(); }
        @Override public boolean isTerminated() { return delegate.isTerminated(); }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException
        {
            return delegate.awaitTermination(timeout, unit);
        }
    }

    private static final class TaskAddressedModel implements ai.loomspan.internal.model.ModelInteraction
    {
        private final Map<String, String> taskTools;
        private final AtomicReference<String> finalPrompt;

        private TaskAddressedModel(Map<String, String> taskTools, AtomicReference<String> finalPrompt)
        {
            this.taskTools = Map.copyOf(taskTools);
            this.finalPrompt = finalPrompt;
        }

        @Override
        public ai.loomspan.internal.model.ModelInteractionResult call(
                ai.loomspan.internal.model.ModelInteractionRequest request)
        {
            String prompt = request.systemPrompt();
            String response = taskTools.entrySet().stream()
                    .filter(entry -> prompt.contains("--- ASSIGNED TASK ---\nID: " + entry.getKey()))
                    .findFirst()
                    .map(entry -> "{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"%s\",\"toolName\":\"%s\",\"toolArguments\":{}}"
                            .formatted(entry.getKey(), entry.getValue()))
                    .orElseGet(() -> {
                        finalPrompt.set(prompt);
                        return "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"done\"}";
                    });
            return new ai.loomspan.internal.model.ModelInteractionResult(response, Map.of(
                    ai.loomspan.internal.core.ModelTraceContext.RESPONSE_ATTEMPT_CONTEXT_KEY,
                    request.traceContext().nextAttempt()));
        }
    }

    /** Triggers cutoff only after the second serialized member actually enters application work. */
    private static final class SerializedMemberTimeoutExecutor extends java.util.concurrent.AbstractExecutorService
    {
        private final ExecutorService delegate = Executors.newVirtualThreadPerTaskExecutor();
        private final CountDownLatch started;
        private SerializedMemberTimeoutExecutor(CountDownLatch started) { this.started = started; }
        @Override protected <T> java.util.concurrent.RunnableFuture<T> newTaskFor(java.util.concurrent.Callable<T> callable)
        {
            return new java.util.concurrent.FutureTask<>(callable) {
                @Override public T get(long timeout, TimeUnit unit) throws InterruptedException, java.util.concurrent.TimeoutException
                {
                    if (!started.await(5, TimeUnit.SECONDS)) throw new AssertionError("Serialized member did not start");
                    throw new java.util.concurrent.TimeoutException("controlled serialized member timeout");
                }
            };
        }
        @Override public void execute(Runnable command) { delegate.execute(command); }
        @Override public void shutdown() { delegate.shutdown(); }
        @Override public List<Runnable> shutdownNow() { return delegate.shutdownNow(); }
        @Override public boolean isShutdown() { return delegate.isShutdown(); }
        @Override public boolean isTerminated() { return delegate.isTerminated(); }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException
        { return delegate.awaitTermination(timeout, unit); }
    }
}
