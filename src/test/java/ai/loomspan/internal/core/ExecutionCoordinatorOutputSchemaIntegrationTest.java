package ai.loomspan.internal.core;

import ai.loomspan.api.SkillKind;
import ai.loomspan.autoconfigure.AiDriver;
import ai.loomspan.internal.chat.DefaultSkillAdvisorResolver;
import ai.loomspan.internal.model.ModelInteractionFactory;
import ai.loomspan.internal.linter.LinterOutcomeStatus;
import ai.loomspan.internal.outputschema.OutputSchemaOutcomeStatus;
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
import ai.loomspan.internal.security.DefaultAccessGuard;
import ai.loomspan.internal.skill.EffectiveSkillExecutionConfiguration;
import ai.loomspan.internal.skill.SkillVisibilityResolver;
import ai.loomspan.internal.skill.YamlSkillDefinition;
import ai.loomspan.internal.skill.YamlSkillManifest;
import ai.loomspan.internal.vfs.RefResolver;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.ByteArrayResource;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ForkJoinPool;

import static org.assertj.core.api.Assertions.assertThat;

class ExecutionCoordinatorOutputSchemaIntegrationTest {

    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-03-15T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void retriesSchemaValidatedYamlSkillThroughAdvisorAndRecordsOutcome() {
        YamlSkillDefinition definition = definition(false);
        ExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        OrderedAdvisedSequenceChatClient chatClient = new OrderedAdvisedSequenceChatClient(
                new DefaultSkillAdvisorResolver(stateService).resolve(definition),
                List.of("not-json", "{\"vendorName\":\"Acme\",\"totalAmount\":42.5}"));
        ExecutionCoordinator coordinator = coordinator(definition, chatClient, stateService);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-1", "default:output-schema-skill", 3);

        String response = coordinator.execute("default:output-schema-skill", "Extract invoice", session, null);

        assertThat(response).isEqualTo("{\"vendorName\":\"Acme\",\"totalAmount\":42.5}");
        assertThat(chatClient.callCount).isEqualTo(2);
        assertThat(chatClient.requestMessagesSeen.get(1))
                .extracting(message -> message.getMessageType())
                .containsExactly(
                        org.springframework.ai.chat.messages.MessageType.SYSTEM,
                        org.springframework.ai.chat.messages.MessageType.USER,
                        org.springframework.ai.chat.messages.MessageType.ASSISTANT,
                        org.springframework.ai.chat.messages.MessageType.USER);
        assertThat(chatClient.requestMessagesSeen.get(1).get(2).getText()).isEqualTo("not-json");
        assertThat(chatClient.requestMessagesSeen.get(1).get(3).getText())
                .contains("previous response could not be parsed as JSON")
                .contains("Do NOT call any tools again")
                .contains("complete corrected JSON object");
        assertThat(session.getLastOutputSchemaOutcome()).isPresent();
        assertThat(session.getLastOutputSchemaOutcome().orElseThrow())
                .extracting(ai.loomspan.internal.outputschema.OutputSchemaOutcome::status,
                        ai.loomspan.internal.outputschema.OutputSchemaOutcome::retryCount)
                .containsExactly(OutputSchemaOutcomeStatus.PASSED, 1);
        assertThat(session.getJournalSnapshot().stream()
                .filter(entry -> entry.type() == JournalEntryType.OUTPUT_SCHEMA)
                .count()).isEqualTo(2);
    }

    @Test
    void runsRegexLinterOnlyAfterSchemaValidationPasses() {
        YamlSkillDefinition definition = definition(true);
        ExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        OrderedAdvisedSequenceChatClient chatClient = new OrderedAdvisedSequenceChatClient(
                new DefaultSkillAdvisorResolver(stateService).resolve(definition),
                List.of(
                        "not-json",
                        "{\"vendorName\":\"Acme\",\"totalAmount\":42.5}",
                        "{\"vendorName\":\"Acme\",\"totalAmount\":42.5,\"status\":\"OK\"}"));
        ExecutionCoordinator coordinator = coordinator(definition, chatClient, stateService);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-2", "default:output-schema-skill", 3);

        String response = coordinator.execute("default:output-schema-skill", "Extract invoice", session, null);

        assertThat(response).isEqualTo("{\"vendorName\":\"Acme\",\"totalAmount\":42.5,\"status\":\"OK\"}");
        assertThat(chatClient.callCount).isEqualTo(3);
        assertThat(chatClient.requestMessagesSeen.get(1).getLast().getText())
                .contains("previous response could not be parsed as JSON");
        assertThat(chatClient.requestSystemMessagesSeen.get(2)).contains("Linter validation failed");
        assertThat(session.getLastOutputSchemaOutcome()).isPresent();
        assertThat(session.getLastLinterOutcome()).isPresent();
        assertThat(session.getLastLinterOutcome().orElseThrow())
                .extracting(ai.loomspan.internal.linter.LinterOutcome::status,
                        ai.loomspan.internal.linter.LinterOutcome::retryCount)
                .containsExactly(LinterOutcomeStatus.PASSED, 1);
    }

    @Test
    void returnsOriginalJsonStringAfterSchemaValidationAndRegexLintingPass() {
        YamlSkillDefinition definition = definition(true);
        ExecutionStateService stateService = new DefaultExecutionStateService(FIXED_CLOCK);
        String rawJson = "{\n  \"vendorName\": \"Acme\",\n  \"totalAmount\": 42.5,\n  \"status\": \"OK\"\n}";
        OrderedAdvisedSequenceChatClient chatClient = new OrderedAdvisedSequenceChatClient(
                new DefaultSkillAdvisorResolver(stateService).resolve(definition),
                List.of(rawJson));
        ExecutionCoordinator coordinator = coordinator(definition, chatClient, stateService);

        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create("session-3", "default:output-schema-skill", 3);
        String response = coordinator.execute("default:output-schema-skill", "Extract invoice", session, null);

        assertThat(response).isEqualTo(rawJson);
    }

    private static ExecutionCoordinator coordinator(YamlSkillDefinition definition,
                                                    ModelInteractionFactory factory,
                                                    ExecutionStateService stateService) {
        StubYamlSkillCatalog catalog = new StubYamlSkillCatalog(definition);
        TestCapabilityRegistry registry = new TestCapabilityRegistry();
        EffectiveSkillExecutionConfiguration executionConfiguration = definition.executionConfiguration();
        CapabilityMetadata metadata = new CapabilityMetadata(
                "yaml:output-schema",
                definition.identity().toString(),
                definition.manifest().getDescription(),
                SkillExecutionDescriptor.from(executionConfiguration), ai.loomspan.internal.security.SkillAccessPolicy.yamlRoles(java.util.Set.of()),
                arguments -> "unused",
                SkillKind.YAML,
                CapabilityToolDescriptor.generic(definition.identity().toString(), definition.manifest().getDescription()),
                null);
        registry.register(metadata.name(), metadata);
        PlanningService planningService = new DefaultPlanningService(stateService);
        SkillVisibilityResolver visibilityResolver = (currentSkillName, session, authentication) -> List.of();
        ToolSurfaceService toolSurfaceService = new DefaultToolSurfaceService(visibilityResolver);
        RefResolver refResolver = (value, session) -> value;
        CapabilityBindingFactory toolCallbackFactory = new DefaultCapabilityInvoker(
                new CapabilityExecutionRouter(
                        new StaticListableBeanFactory().getBeanProvider(ExecutionCoordinator.class),
                        new ai.loomspan.internal.security.DefaultAccessGuard()),
                planningService,
                stateService);
        MissionExecutionEngine missionExecutionEngine = new DefaultMissionExecutionEngine(
                planningService,
                stateService,
                new ai.loomspan.internal.runtime.MissionWorkExecutor(stateService, Duration.ofSeconds(5), ForkJoinPool.commonPool(), new ai.loomspan.internal.runtime.usage.NoOpSessionUsageService()), new ai.loomspan.internal.runtime.attachment.DefaultMissionInputMaterializer(new ai.loomspan.internal.vfs.DefaultRefResolver(new ai.loomspan.internal.vfs.SessionLocalVirtualFileSystem(java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "loomspan-test-vfs")))));
        var generation = registry.generation(catalog);
        return new ExecutionCoordinator(
                factory,
                toolSurfaceService,
                toolCallbackFactory,
                missionExecutionEngine,
                missionExecutionEngine,
                stateService,
                new DefaultAccessGuard(),
                (value, session) -> value,
                new ai.loomspan.internal.security.ScopedAuthentication(null),
                new ai.loomspan.internal.runtime.MissionWorkExecutor(stateService, java.time.Duration.ofSeconds(5), java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor(), new ai.loomspan.internal.runtime.usage.NoOpSessionUsageService()))
        {
            @Override
            public String execute(String skillName, String objective, LoomspanSession session,
                    org.springframework.security.core.Authentication authentication)
            {
                return TestExecutionBindings.callWithGeneration(session, generation,
                        () -> super.execute(skillName, objective, session, authentication));
            }
        };
    }

    private static YamlSkillDefinition definition(boolean withLinter) {
        EffectiveSkillExecutionConfiguration executionConfiguration = new EffectiveSkillExecutionConfiguration(
                "gpt-5",
                "test-connection", AiDriver.OPENAI,
                "openai/gpt-5",
                "medium");
        YamlSkillManifest manifest = new YamlSkillManifest();
        manifest.setName("output-schema-skill");
        manifest.setDescription("default:output-schema-skill");
        manifest.setModel("gpt-5");
        manifest.setAllowedSkills(List.of());
        manifest.setPlanningMode(false);

        var schema = ai.loomspan.internal.serialization.LoomspanJacksonCodecs.defaults().schemaTree().createObjectNode();
        schema.put("type", "object").put("additionalProperties", false);
        var properties = schema.putObject("properties");
        properties.putObject("vendorName").put("type", "string");
        properties.putObject("totalAmount").put("type", "number");
        if (withLinter) properties.putObject("status").put("type", "string");
        schema.putArray("required").add("vendorName").add("totalAmount");
        manifest.setOutputSchema(schema);
        manifest.setOutputSchemaMaxRetries(2);

        if (withLinter) {
            YamlSkillManifest.RegexManifest regex = new YamlSkillManifest.RegexManifest();
            regex.setPattern("^\\{[\\s\\S]*\"status\"\\s*:\\s*\"OK\"[\\s\\S]*\\}$");
            regex.setMessage("Include status=OK in the raw JSON.");
            YamlSkillManifest.LinterManifest linter = new YamlSkillManifest.LinterManifest();
            linter.setType("regex");
            linter.setMaxRetries(1);
            linter.setRegex(regex);
            manifest.setLinter(linter);
        }

        return new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest, executionConfiguration);
    }

    private static final class StubYamlSkillCatalog extends ai.loomspan.internal.skill.YamlSkillCatalog {

        private final Map<String, YamlSkillDefinition> definitions;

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

    private static final class OrderedAdvisedSequenceChatClient implements ModelInteractionFactory {

        private final List<String> responses;
        private final List<String> requestSystemMessagesSeen = new ArrayList<>();
        private final List<List<Message>> requestMessagesSeen = new ArrayList<>();
        private final ChatClient delegate;
        private int callCount;

        private OrderedAdvisedSequenceChatClient(List<Advisor> advisors, List<String> responses) {
            this.responses = responses;
            org.springframework.ai.chat.model.ChatModel model = new org.springframework.ai.chat.model.ChatModel() {
                @Override public ChatResponse call(Prompt prompt) {
                    requestSystemMessagesSeen.add(prompt.getSystemMessage().getText());
                    requestMessagesSeen.add(List.copyOf(prompt.getInstructions()));
                    String responseText = responses.get(Math.min(callCount, responses.size() - 1));
                    callCount++;
                    var raw = new AssistantMessage(responseText);
                    var options = (org.springframework.ai.model.tool.ToolCallingChatOptions) prompt.getOptions();
                    ((ai.loomspan.internal.springai.OrdinaryFinalOutputRepair) options.getToolContext()
                            .get(ai.loomspan.internal.springai.OrdinaryFinalOutputRepair.CONTEXT_KEY)).captureRaw(raw);
                    return new ChatResponse(List.of(new Generation(raw)));
                }
                @Override public org.springframework.ai.chat.prompt.ChatOptions getOptions() {
                    return org.springframework.ai.openai.responses.OpenAiResponsesChatOptions.builder().model("fixture").build();
                }
            };
            this.delegate = ChatClient.builder(model)
                    .defaultOptions(org.springframework.ai.openai.responses.OpenAiResponsesChatOptions.builder().model("fixture"))
                    .defaultAdvisors(advisors.stream()
                            .sorted(Comparator.comparingInt(Advisor::getOrder))
                            .toList())
                    .build();
        }

        @Override
        public ai.loomspan.internal.model.ModelInteraction create(
                YamlSkillDefinition definition,
                ai.loomspan.internal.model.ModelInteractionMode mode) {
            return new ai.loomspan.internal.springai.SpringAiModelInteraction(delegate, mode);
        }
    }
}
