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
    @Test void lateMediaIoAndCloseFailurePreserveOriginalCancellationAndTrace() throws Exception {
        for (boolean step : List.of(false, true)) {
            var session = TestLoomspanSessions.create(8, "default:test-entry");
            var binding = TestExecutionBindings.missionBinding(session);
            var state = new DefaultExecutionStateService(Clock.systemUTC());
            var planner = mock(PlanningService.class);
            var primary = new IllegalStateException("request cancelled during admitted media read");
            var late = new java.io.IOException("late media I/O");
            var closed = new CountDownLatch(1);
            var opens = new AtomicInteger();
            var source = new ByteArrayResource(new byte[]{1, 2, 3}) {
                public java.io.InputStream getInputStream() throws java.io.IOException {
                    if (opens.incrementAndGet() == 1) return super.getInputStream();
                    return new java.io.InputStream() {
                        public int read() throws java.io.IOException {
                            binding.requireMission().lifecycle().beginCancellation(binding, primary,
                                    () -> state.recordFailure(session, primary, Map.of("message", primary.getMessage())));
                            throw late;
                        }
                        public void close() throws java.io.IOException {
                            closed.countDown(); throw new java.io.IOException("media cleanup failed");
                        }
                    };
                }
            };
            var vfs = new SessionLocalVirtualFileSystem(directory.resolve("failure-" + step));
            var reference = ExecutionBindingScope.callWith(binding, () -> vfs.register(session, source, "/file").reference());
            var materializer = new DefaultMissionInputMaterializer(new DefaultRefResolver(vfs));
            when(planner.initializePlan(eq(session), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
                var plan = new ExecutionPlan("media-failure-plan", "default:test-entry", Instant.now(), List.of());
                state.storePlan(plan); return Optional.of(plan);
            });
            ai.loomspan.internal.model.ModelInteraction model = request -> {
                try (var input = request.input().attachments().getFirst().resource().getInputStream()) {
                    input.readAllBytes(); throw new AssertionError("late I/O must fail");
                } catch (java.io.IOException failure) {
                    assertThat(failure).hasRootCause(late);
                    throw new java.io.UncheckedIOException(failure);
                }
            };
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                MissionExecutionEngine engine = step
                        ? new StepLoopMissionExecutionEngine(planner, state, Duration.ofSeconds(10), executor, new NoOpSessionUsageService(), materializer)
                        : new DefaultMissionExecutionEngine(planner, state, new MissionWorkExecutor(state, Duration.ofSeconds(10), executor, new NoOpSessionUsageService()), materializer);
                assertThatThrownBy(() -> ExecutionBindingScope.supplyWith(binding, () -> engine.executeMission(session,
                        definition(true), "media", Map.of("file", reference), model, List.of(), true, null))).isSameAs(primary);
            }
            assertThat(closed.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(binding.requireMission().lifecycle().primaryCancellation().orElseThrow().cause()).isSameAs(primary);
            var records = new ArrayList<TraceRecord>(); session.readTraceRecords(records::add);
            assertThat(records.stream().filter(record -> record.recordType() == TraceRecordType.ERROR_RECORDED).toList())
                    .singleElement().satisfies(record -> {
                        assertThat(record.sessionId()).isEqualTo(session.getSessionId());
                        assertThat(record.data().path("exceptionMessage").asString()).isEqualTo(primary.getMessage());
                        assertThat(record.frameId()).isNotBlank();
                    });
        }
    }
    @Test void bothEnginesReadRequestMediaUnderRequestingMission() throws Exception {
        for (boolean step : List.of(false, true)) {
            var session = TestLoomspanSessions.create(8, "default:test-entry");
            var binding = TestExecutionBindings.missionBinding(session);
            var state = new DefaultExecutionStateService(Clock.systemUTC());
            var planner = mock(PlanningService.class);
            var vfs = new SessionLocalVirtualFileSystem(directory.resolve("media-" + step));
            var reference = ExecutionBindingScope.callWith(binding, () -> vfs.register(session, new ByteArrayResource(new byte[]{1,2,3}), "/file").reference());
            var materializer = new DefaultMissionInputMaterializer(new DefaultRefResolver(vfs));
            when(planner.initializePlan(eq(session), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
                var plan = new ExecutionPlan("media-plan", "default:test-entry", Instant.now(), List.of());
                state.storePlan(plan); return Optional.of(plan);
            });
            var retained = new java.util.concurrent.atomic.AtomicReference<org.springframework.core.io.Resource>();
            var calls = new AtomicInteger();
            ai.loomspan.internal.model.ModelInteraction model = request -> {
                calls.incrementAndGet();
                var media = request.input().attachments().getFirst().resource();
                retained.set(media);
                try (var input = media.getInputStream()) {
                    assertThat(input.readAllBytes()).containsExactly(1, 2, 3);
                } catch (java.io.IOException ex) { throw new java.io.UncheckedIOException(ex); }
                return ai.loomspan.internal.model.ModelInteractionResult.content(step
                        ? "{\"stepAction\":\"FINAL_RESPONSE\",\"finalResponse\":\"done\"}" : "done");
            };
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                MissionExecutionEngine engine = step
                        ? new StepLoopMissionExecutionEngine(planner, state, Duration.ofSeconds(10), executor, new NoOpSessionUsageService(), materializer)
                        : new DefaultMissionExecutionEngine(planner, state, new MissionWorkExecutor(state, Duration.ofSeconds(10), executor, new NoOpSessionUsageService()), materializer);
                assertThat(ExecutionBindingScope.supplyWith(binding, () -> engine.executeMission(session,
                        definition(true), "media", Map.of("file", reference), model, List.of(), true, null))).isEqualTo("done");
            }
            assertThat(calls).hasValue(1);
            session.completeResources();
            assertThatThrownBy(retained.get()::getInputStream).isInstanceOf(java.io.IOException.class);
        }
    }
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
    @Test void resourceDescriptorForwardsWithoutReadsUntilAttachmentConsumer() throws Exception {
        var session=TestLoomspanSessions.create(8,"default:test-entry");
        var binding=TestExecutionBindings.missionBinding(session);
        var opens=new AtomicInteger();
        var vfs=new SessionLocalVirtualFileSystem(directory.resolve("descriptor"));
        ExecutionBindingScope.callWith(binding,()->{
            var host=new ByteArrayResource(new byte[]{1,2,3}) { public java.io.InputStream getInputStream() throws java.io.IOException { opens.incrementAndGet(); return super.getInputStream(); } };
            var ref=vfs.register(session,host,"/file").reference();
            var descriptor=Map.of("$resource",ref,"filename","invoice.pdf","contentType","application/pdf");
            var input=Map.<String,Object>of("file",descriptor);
            var materializer=new DefaultMissionInputMaterializer(new DefaultRefResolver(vfs));
            var first=materializer.materialize(session,definition(false),"forward",input);
            assertThat(first.preparedInput()).isEqualTo(input);assertThat(first.attachments()).isEmpty();assertThat(opens).hasValue(0);
            var again=materializer.materialize(session,definition(false),"forward again",first.preparedInput());
            assertThat(again.preparedInput()).isEqualTo(input);assertThat(opens).hasValue(0);
            var read=materializer.materialize(session,definition(true),"read balance",again.preparedInput());
            assertThat(read.attachments()).singleElement().satisfies(media->{assertThat(media.name()).isEqualTo("invoice.pdf");assertThat(media.contentType()).isEqualTo("application/pdf");});
            assertThat(opens).hasValue(1);return null;
        });
    }
    private YamlSkillDefinition definition(boolean attachment) {
        var manifest = new YamlSkillManifest(); manifest.setName("test-entry"); manifest.setDescription("test"); manifest.setModel("model");
        manifest.setInputSchema(ai.loomspan.internal.serialization.LoomspanJacksonCodecs.defaults().schemaTree().readTree("{\"type\":\"object\",\"properties\":{\"file\":{\"type\":\"string\",\"" + (attachment ? "x-loomspan-attachment" : "x-loomspan-resource") + "\":true}}}"));
        return new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL,"default",new ByteArrayResource(new byte[0]),manifest,new EffectiveSkillExecutionConfiguration("model","connection",AiDriver.OPENAI,"test",null));
    }
}
