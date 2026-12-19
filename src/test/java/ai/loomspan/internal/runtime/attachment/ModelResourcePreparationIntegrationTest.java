package ai.loomspan.internal.runtime.attachment;

import ai.loomspan.autoconfigure.AiDriver;
import ai.loomspan.internal.core.*;
import ai.loomspan.internal.runtime.*;
import ai.loomspan.internal.runtime.input.*;
import ai.loomspan.internal.runtime.planning.PlanningService;
import ai.loomspan.internal.runtime.state.DefaultExecutionStateService;
import ai.loomspan.internal.runtime.step.StepLoopMissionExecutionEngine;
import ai.loomspan.internal.runtime.usage.NoOpSessionUsageService;
import ai.loomspan.internal.skill.*;
import ai.loomspan.internal.vfs.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ByteArrayResource;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ModelResourcePreparationIntegrationTest {
    @TempDir Path directory;
    @Test void bothEnginesRejectUnknownResourceReferencesBeforePlanningOrModelWork() throws Exception {
        for (boolean step : List.of(false, true)) {
            var session = TestLoomspanSessions.create(8, "default:test-entry");
            var binding = TestExecutionBindings.missionBinding(session);
            var materializer = new DefaultMissionInputMaterializer(new DefaultRefResolver(
                    new SessionLocalVirtualFileSystem(directory.resolve("missing-" + step))));
            var planner = mock(PlanningService.class);
            var state = new DefaultExecutionStateService(Clock.systemUTC());
            var calls = new AtomicInteger();
            ai.loomspan.internal.model.ModelInteraction model = request -> {
                calls.incrementAndGet();
                throw new AssertionError("Unknown reference reached the model");
            };
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                MissionExecutionEngine engine = step
                        ? new StepLoopMissionExecutionEngine(planner, state, Duration.ofSeconds(10), executor, new NoOpSessionUsageService(), materializer)
                        : new DefaultMissionExecutionEngine(planner, state, new MissionWorkExecutor(state, Duration.ofSeconds(10), executor, new NoOpSessionUsageService()), materializer);
                assertThatThrownBy(() -> ExecutionBindingScope.supplyWith(binding, () -> engine.executeMission(
                        session, definition(false), "route", Map.of("file", "ref://" + UUID.randomUUID()), model, List.of(), true, null)))
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("/file");
                verifyNoInteractions(planner);
                assertThat(calls).hasValue(0);
            }
        }
    }
    @Test void bothEnginesPrepareBeforePlanningAndBindTheSameReferenceWithoutMedia() throws Exception {
        for (boolean step : List.of(false,true)) {
            var session = TestLoomspanSessions.create(8,"default:test-entry");
            var binding = TestExecutionBindings.missionBinding(session);
            var opens = new AtomicInteger();
            var host = new ByteArrayResource(new byte[]{1,2,3}) {
                public String getFilename() { return "payload.bin"; }
                public java.io.InputStream getInputStream() throws java.io.IOException { opens.incrementAndGet(); return super.getInputStream(); }
            };
            var vfs = new SessionLocalVirtualFileSystem(directory.resolve(Boolean.toString(step)));
            var materializer = new DefaultMissionInputMaterializer(new DefaultRefResolver(vfs));
            var planner = mock(PlanningService.class);
            var state = new DefaultExecutionStateService(Clock.systemUTC());
            var forwarded = new java.util.concurrent.atomic.AtomicReference<String>();
            var original = Map.<String,Object>of("file",host);
            var definition = definition(false);
            var modelCalls = new AtomicInteger();
            ai.loomspan.internal.model.ModelInteraction model = request -> {
                modelCalls.incrementAndGet();
                assertThat(request.input().attachments()).isEmpty();
                assertThat(request.input().userText()).contains(forwarded.get());
                assertThat(binding.requireMission().input()).containsEntry("file",forwarded.get());
                return ai.loomspan.internal.model.ModelInteractionResult.content(step ? "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"done\"}" : "done");
            };
            when(planner.initializePlan(eq(session), any(), any(), any(), eq(model), any())).thenAnswer(invocation -> {
                Map<String,Object> planning = invocation.getArgument(2);
                String ref = (String) planning.get("file");
                forwarded.set(ref);
                assertThat(ref).matches("ref://[0-9a-f-]{36}");
                assertThat(binding.requireMission().input()).containsEntry("file",ref);
                var transfer = new ChildInputBinding(ObjectFieldPath.parse("/file",false), ChildInputBinding.SourceKind.INPUT, ObjectFieldPath.parse("/file",true),null);
                var child = new ChildInputBindingAssembler().assemble(Map.of(),List.of(transfer),binding.requireMission().input(),List.of(),"parent");
                assertThat(child.arguments()).containsEntry("file",ref);
                assertThat(opens).hasValue(0);
                var media = materializer.materialize(session,definition(true),"analyze",child.arguments());
                assertThat(media.attachments()).hasSize(1);
                assertThat(media.attachments().getFirst().source()).isEqualTo(ref);
                assertThat(media.attachments().getFirst().contentType()).isEqualTo("application/octet-stream");
                var continuation = materializer.materialize(session,definition,"continue",planning);
                assertThat(continuation.attachments()).isEmpty();
                assertThat(continuation.preparedInput()).containsEntry("file",ref);
                assertThat(original).containsEntry("file",host);
                var plan = new ExecutionPlan("plan", "default:test-entry", Instant.now(), List.of());
                state.storePlan(plan);
                return Optional.of(plan);
            });
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                MissionExecutionEngine engine = step
                    ? new StepLoopMissionExecutionEngine(planner,state,Duration.ofSeconds(10),executor,new NoOpSessionUsageService(),materializer)
                    : new DefaultMissionExecutionEngine(planner,state,new MissionWorkExecutor(state,Duration.ofSeconds(10),executor,new NoOpSessionUsageService()),materializer);
                assertThat(ExecutionBindingScope.supplyWith(binding, () -> engine.executeMission(session,definition,"route",original,model,List.of(),true,null))).isEqualTo("done");
                assertThat(modelCalls).hasValue(1);
            }
        }
    }
    private YamlSkillDefinition definition(boolean attachment) {
        var manifest = new YamlSkillManifest(); manifest.setName("test-entry"); manifest.setDescription("test"); manifest.setModel("model");
        manifest.setInputSchema(ai.loomspan.internal.serialization.LoomspanJacksonCodecs.defaults().schemaTree().readTree("{\"type\":\"object\",\"properties\":{\"file\":{\"type\":\"string\",\"" + (attachment ? "x-loomspan-attachment" : "x-loomspan-resource") + "\":true}}}"));
        return new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL,"default",new ByteArrayResource(new byte[0]),manifest,new EffectiveSkillExecutionConfiguration("model","connection",AiDriver.OPENAI,"test",null));
    }
}
