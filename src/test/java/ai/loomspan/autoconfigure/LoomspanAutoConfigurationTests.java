package ai.loomspan.autoconfigure;

import ai.loomspan.api.SkillMethod;
import ai.loomspan.internal.chat.DefaultSkillAdvisorResolver;
import ai.loomspan.internal.chat.SkillAdvisorResolver;
import ai.loomspan.internal.model.ModelInteractionFactory;
import ai.loomspan.internal.chat.SkillChatModelResolver;
import ai.loomspan.internal.springai.SpringAiModelInteractionFactory;
import ai.loomspan.internal.core.LoomspanSessionRunner;
import ai.loomspan.internal.core.CapabilityMetadata;
import ai.loomspan.internal.core.ExecutionCoordinator;
import ai.loomspan.internal.core.SkillMethodBeanPostProcessor;
import ai.loomspan.internal.runtime.input.SkillInputContractResolver;
import ai.loomspan.internal.runtime.input.SkillInputValidator;
import ai.loomspan.internal.runtime.planning.DefaultPlanningService;
import ai.loomspan.internal.runtime.planning.PlanningService;
import ai.loomspan.internal.observability.ObservabilityActivationCoordinator;
import ai.loomspan.internal.serialization.LoomspanJacksonCodecs;
import ai.loomspan.internal.skill.SkillVisibilityResolver;
import ai.loomspan.internal.skill.EffectiveSkillExecutionConfiguration;
import ai.loomspan.internal.skill.YamlSkillCatalog;
import ai.loomspan.internal.skill.SkillGenerationManager;
import ai.loomspan.api.SkillTemplate;
import ai.loomspan.api.SkillCatalog;
import ai.loomspan.internal.skillapi.DefaultSkillTemplate;
import ai.loomspan.internal.security.DefaultAccessGuard;
import ai.loomspan.internal.security.SkillRoleEvaluator;
import ai.loomspan.internal.vfs.RefResolver;
import ai.loomspan.internal.vfs.VirtualFileSystem;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.ai.openai.responses.OpenAiResponsesChatModel;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LoomspanAutoConfigurationTests {
 @Test void configuredBackendIsSharedByConsumers(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) {
  modelFreeContextRunner.withPropertyValues("loomspan.skills.locations=classpath:/skills/none/**/*.yaml","loomspan.resources.directory="+root,"loomspan.resources.max-engine-size=3B")
   .run(context -> {
    assertThat(context).hasNotFailed();
    var vfs=context.getBean(VirtualFileSystem.class);
    var first=ai.loomspan.internal.core.TestLoomspanSessions.withId("one","default:entry",2);
    var second=ai.loomspan.internal.core.TestLoomspanSessions.withId("two","default:entry",2);
    ai.loomspan.internal.core.TestExecutionBindings.callWithSession(first, () -> {
    var stored=vfs.create(first,"file",null,out -> out.write(new byte[3]));
    context.getBean(LoomspanProperties.class).setExecutorConfig(ai.loomspan.internal.skill.ExecutorConfiguration.from(
        Map.of("default",Map.of("resources",Map.of("max-engine-size","999MB")))));
    context.getBean(LoomspanProperties.class).getResources().setMaxEngineSize(org.springframework.util.unit.DataSize.ofMegabytes(999));
    assertThat(java.nio.file.Files.size(root.resolve(first.entryNamespace()).resolve("one/file"))).isEqualTo(3);
    assertThat(context.getBean(RefResolver.class).resolveArgument(stored.reference(),first)).isNotSameAs(stored);
    return null;
    });
    ai.loomspan.internal.core.TestExecutionBindings.callWithSession(second, () -> {
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> vfs.create(second,"file",null,out -> out.write(1)))
     .hasMessageContaining("loomspan.resources.max-engine-size");
    return null;
    });
   });
 }


    @Test
    void generationLoadingConfigurationIsFixedAtManagerConstruction()
    {
        LoomspanProperties source = new LoomspanProperties();
        LoomspanProperties.Skills skills = new LoomspanProperties.Skills();
        skills.setLocations(List.of("file:initial/*.yaml"));
        source.setSkills(skills);
        LoomspanProperties.ConnectionProperties connection = new LoomspanProperties.ConnectionProperties();
        connection.setDriver(AiDriver.OPENAI);
        source.setConnections(Map.of("primary", connection));
        LoomspanProperties.ModelCatalogEntry model = new LoomspanProperties.ModelCatalogEntry();
        model.setConnection("primary");
        model.setProviderModel("initial-model");
        model.setThinkingLevels(java.util.Set.of("medium"));
        source.setModels(Map.of("planner", model));

        LoomspanProperties snapshot = LoomspanAutoConfiguration.skillLoadingPropertiesSnapshot(source);
        skills.setLocations(List.of("file:replacement/*.yaml"));
        connection.setDriver(AiDriver.ANTHROPIC);
        model.setProviderModel("replacement-model");
        model.setThinkingLevels(java.util.Set.of("high"));

        assertThat(snapshot.getSkills().getLocations()).containsExactly("file:initial/*.yaml");
        assertThat(snapshot.getConnections().get("primary").getDriver()).isEqualTo(AiDriver.OPENAI);
        assertThat(snapshot.getModels().get("planner").getProviderModel()).isEqualTo("initial-model");
        assertThat(snapshot.getModels().get("planner").getThinkingLevels()).containsExactly("medium");
    }

    private final ApplicationContextRunner modelFreeContextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    ConfigurationPropertiesAutoConfiguration.class,
                    LoomspanJacksonAutoConfiguration.class,
                    LoomspanAutoConfiguration.class,
                    LoomspanAiAutoConfiguration.class));

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    ConfigurationPropertiesAutoConfiguration.class,
                    LoomspanJacksonAutoConfiguration.class,
                    LoomspanAutoConfiguration.class,
                    LoomspanAiAutoConfiguration.class))
            .withInitializer(context -> {
                try {
                    YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
                    for (PropertySource<?> propertySource : loader.load("application-test", new ClassPathResource("application-test.yml"))) {
                        context.getEnvironment().getPropertySources().addLast(propertySource);
                    }
                }
                catch (IOException ex) {
                    throw new IllegalStateException("Failed to load application-test.yml", ex);
                }
            });

    private final ReactiveWebApplicationContextRunner reactiveContextRunner =
            new ReactiveWebApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(
                            ConfigurationPropertiesAutoConfiguration.class,
                            LoomspanJacksonAutoConfiguration.class,
                            LoomspanAutoConfiguration.class,
                            LoomspanAiAutoConfiguration.class));

    @Test
    void hasAutoConfigurationAnnotation() {
        assertThat(LoomspanAutoConfiguration.class.isAnnotationPresent(AutoConfiguration.class)).isTrue();
        assertThat(LoomspanAiAutoConfiguration.class.isAnnotationPresent(AutoConfiguration.class)).isTrue();
        assertThat(LoomspanObservabilityWebAutoConfiguration.class.isAnnotationPresent(AutoConfiguration.class)).isTrue();
    }

    @Test
    void isRegisteredInAutoConfigurationImports() throws IOException {
        try (InputStream stream = Thread.currentThread()
                .getContextClassLoader()
                .getResourceAsStream("META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports")) {
            assertThat(stream).isNotNull();
            String imports = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(imports.lines().filter(line -> !line.isBlank()).toList())
                    .containsExactly(
                            "ai.loomspan.autoconfigure.LoomspanJacksonAutoConfiguration",
                            "ai.loomspan.autoconfigure.LoomspanAutoConfiguration",
                            "ai.loomspan.autoconfigure.LoomspanAiAutoConfiguration",
                            "ai.loomspan.autoconfigure.LoomspanObservabilityWebAutoConfiguration");
        }
    }

    @Test
    void autoConfiguresSessionRunnerAndProperties() {
        contextRunner
                .withPropertyValues(
                        "loomspan.session.max-depth=5",
                        "loomspan.skills.locations=classpath:/skills/none/**/*.yaml")
                .run(context -> {
                    assertThat(context).hasSingleBean(LoomspanSessionRunner.class);
                    assertThat(context).hasSingleBean(ExecutionTraceProperties.class);
                    assertThat(context).hasSingleBean(SkillGenerationManager.class);
                    assertThat(context).hasSingleBean(LoomspanProperties.class);
                    assertThat(context).doesNotHaveBean(YamlSkillCatalog.class);
                    assertThat(context).hasSingleBean(SkillVisibilityResolver.class);
                    assertThat(context).hasSingleBean(VirtualFileSystem.class);
                    assertThat(context).hasSingleBean(RefResolver.class);
                    assertThat(context).hasSingleBean(SkillInputContractResolver.class);
                    assertThat(context).hasSingleBean(SkillInputValidator.class);
                    assertThat(context).hasSingleBean(SkillTemplate.class);
                    assertThat(context).hasSingleBean(ai.loomspan.api.SkillReloader.class);
                    assertThat(context).hasSingleBean(SkillRoleEvaluator.class);
                    assertThat(context.getBean(LoomspanProperties.class).getSession().getMaxDepth()).isEqualTo(5);
                });
    }

    @Test
    void wiresPurposeOwnedCodecRolesIntoProductionConsumers()
    {
        modelFreeContextRunner
                .withPropertyValues("loomspan.skills.locations=classpath:/skills/none/**/*.yaml")
                .run(context ->
                {
                    LoomspanJacksonCodecs codecs = context.getBean(LoomspanJacksonCodecs.class);
                    LoomspanSessionRunner sessionRunner = context.getBean(LoomspanSessionRunner.class);
                    DefaultSkillTemplate skillTemplate = (DefaultSkillTemplate) context.getBean(SkillTemplate.class);
                    DefaultAccessGuard accessGuard = (DefaultAccessGuard) context.getBean(ai.loomspan.internal.security.AccessGuard.class);
                    DefaultPlanningService planningService =
                            (DefaultPlanningService) context.getBean(PlanningService.class);
                    SkillMethodBeanPostProcessor beanPostProcessor =
                            context.getBean(SkillMethodBeanPostProcessor.class);

                    assertThat(ReflectionTestUtils.getField(sessionRunner, "canonicalTraceMapper"))
                            .isSameAs(codecs.canonicalTrace());
                    assertThat(ReflectionTestUtils.getField(skillTemplate, "objectMapper"))
                            .isSameAs(codecs.applicationConversion());
                    assertThat(ReflectionTestUtils.getField(skillTemplate, "roleEvaluator"))
                            .isSameAs(ReflectionTestUtils.getField(accessGuard, "evaluator"));
                    assertThat(ReflectionTestUtils.getField(planningService, "objectMapper"))
                            .isSameAs(codecs.planningJson());
                    assertThat(ReflectionTestUtils.getField(beanPostProcessor, "objectMapper"))
                            .isSameAs(codecs.applicationConversion());
                    Object schemaGenerator = ReflectionTestUtils.getField(beanPostProcessor, "schemaGenerator");
                    assertThat(ReflectionTestUtils.getField(schemaGenerator, "bindingMapper"))
                            .isSameAs(codecs.applicationConversion());
                    assertThat(ReflectionTestUtils.getField(schemaGenerator, "schemaMapper"))
                            .isSameAs(codecs.schemaTree());
                });
    }

    @Test
    void nonWebEnablementIsPermanentlyDisabled()
    {
        modelFreeContextRunner
                .withPropertyValues(
                        "loomspan.observability.enabled=true",
                        "loomspan.observability.auth.api-key=0123456789abcdef0123456789abcdef",
                        "loomspan.skills.locations=classpath:/skills/none/**/*.yaml")
                .run(context ->
                {
                    ObservabilityActivationCoordinator activation =
                            context.getBean(ObservabilityActivationCoordinator.class);
                    assertThat(activation.state())
                            .isEqualTo(ObservabilityActivationCoordinator.State.DISABLED);
                    assertThat(activation.runtime()).isEmpty();
                });
    }

    @Test
    void reactiveWebEnablementIsPermanentlyDisabled()
    {
        reactiveContextRunner
                .withPropertyValues(
                        "loomspan.observability.enabled=true",
                        "loomspan.observability.auth.api-key=0123456789abcdef0123456789abcdef",
                        "loomspan.skills.locations=classpath:/skills/none/**/*.yaml")
                .run(context ->
                {
                    ObservabilityActivationCoordinator activation =
                            context.getBean(ObservabilityActivationCoordinator.class);
                    assertThat(activation.state())
                            .isEqualTo(ObservabilityActivationCoordinator.State.DISABLED);
                    assertThat(activation.runtime()).isEmpty();
                });
    }

    @Test
    void generationManagerUsesSharedResolverAndRetainsReflectedRegistrationContracts() {
        contextRunner
                .withUserConfiguration(MappedSkillTargetConfiguration.class)
                .withPropertyValues("loomspan.skills.locations=classpath:/skills/none/*.yaml")
                .run(context -> {
                    SkillInputContractResolver resolver = context.getBean(SkillInputContractResolver.class);
                    SkillMethodBeanPostProcessor beanPostProcessor = context.getBean(SkillMethodBeanPostProcessor.class);
                    SkillGenerationManager manager = context.getBean(SkillGenerationManager.class);

                    var reflected = beanPostProcessor.capabilities().stream()
                            .filter(capability -> capability.name().equals("default:deterministic-target")).findFirst().orElseThrow();
                    assertThat(manager.active("default").capability(reflected.name()).inputContract().schema().tree())
                            .isEqualTo(reflected.inputContract().schema().tree());
                    assertThat(ReflectionTestUtils.getField(manager, "inputs")).isSameAs(resolver);
                });
    }

    @Test
    void invokesMappedSkillWithoutModelsOrChatModel() {
        modelFreeContextRunner
                .withUserConfiguration(MappedSkillTargetConfiguration.class)
                .withPropertyValues("loomspan.skills.locations=classpath:/skills/none/*.yaml")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(YamlSkillCatalog.class);
                    assertThat(context).hasSingleBean(SkillGenerationManager.class);
                    assertThat(context).hasSingleBean(SkillTemplate.class);
                    assertThat(context.getBeansOfType(ChatModel.class)).isEmpty();

                    CapabilityMetadata metadata = context.getBean(SkillGenerationManager.class)
                            .active("default").capability("default:deterministic-target");
                    assertThat(metadata.skillExecution().configured()).isFalse();
                    assertThat(context.getBean(SkillTemplate.class)
                            .invoke("default", "deterministic-target", Map.of("input", "alpha")).text())
                            .isEqualTo("mapped:alpha");
                });
    }

    @Test
    void autoConfiguresExecutionCoordinatorWhenModelInteractionFactoryIsAvailable() {
        contextRunner
                .withPropertyValues("loomspan.skills.locations=classpath:/skills/valid/default-thinking-skill.yaml")
                .run(context -> assertThat(context).hasSingleBean(ExecutionCoordinator.class));
    }

    @Test
    void autoConfiguresDefaultSkillAdvisorResolver() {
        OpenAiResponsesChatModel openAiChatModel = Mockito.mock(OpenAiResponsesChatModel.class);
        contextRunner
                .withBean(OpenAiResponsesChatModel.class, () -> openAiChatModel)
                .withPropertyValues("loomspan.skills.locations=classpath:/skills/valid/default-thinking-skill.yaml")
                .run(context -> {
                    assertThat(context).hasSingleBean(SkillAdvisorResolver.class);
                    assertThat(context).hasSingleBean(SkillChatModelResolver.class);
                    assertThat(context).hasSingleBean(ModelInteractionFactory.class);
                    assertThat(context.getBean(SkillAdvisorResolver.class)).isInstanceOf(DefaultSkillAdvisorResolver.class);
                });
    }

    @Test
    void doesNotBackOffWhenApplicationRegistersInternalModelResolver() {
        SkillChatModelResolver unsupportedResolver = (skillName, configuration) -> ai.loomspan.internal.provider.ProviderConnectionRuntime.chat(
                Mockito.mock(ChatModel.class), AiDriver.OPENAI,
                ai.loomspan.internal.provider.AttemptOwnership.EXACT_ATTEMPT_OWNERSHIP,
                ai.loomspan.internal.provider.ProviderRetryPolicy.from(new LoomspanProperties.ProviderRetryProperties()),
                ignored -> ai.loomspan.internal.provider.ProviderFailureDetails.unknown());

        modelFreeContextRunner
                .withBean("unsupportedResolver", SkillChatModelResolver.class, () -> unsupportedResolver)
                .withPropertyValues("loomspan.skills.locations=classpath:/skills/none/**/*.yaml")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void bindsProviderAwareModelCatalogFromApplicationTestYaml() {
        contextRunner
                .withPropertyValues("loomspan.skills.locations=classpath:/skills/valid/default-thinking-skill.yaml")
                .run(context -> {
                    LoomspanProperties properties = context.getBean(LoomspanProperties.class);

                    assertThat(properties.getModels()).containsKeys("gpt-5", "claude-sonnet", "gemini-pro", "ollama-llama3");
                    assertThat(properties.getConnections().get(properties.getModels().get("gpt-5").getConnection()).getDriver()).isEqualTo(AiDriver.OPENAI);
                    assertThat(properties.getConnections().get(properties.getModels().get("claude-sonnet").getConnection()).getDriver()).isEqualTo(AiDriver.ANTHROPIC);
                    assertThat(properties.getConnections().get(properties.getModels().get("gemini-pro").getConnection()).getDriver()).isEqualTo(AiDriver.GEMINI);
                    assertThat(properties.getConnections().get(properties.getModels().get("ollama-llama3").getConnection()).getDriver()).isEqualTo(AiDriver.OPENAI);
                    assertThat(properties.getModels().get("gpt-5").getProviderModel()).isEqualTo("openai/gpt-5");
                    assertThat(properties.getModels().get("claude-sonnet").getThinkingLevels()).containsExactlyInAnyOrder("low", "medium", "high");
                    assertThat(properties.getModels().get("ollama-llama3").getThinkingLevels()).isEmpty();
                });
    }

    @Test
    void supportsMultiProviderResolverRegistrationWithoutTypeCollapse() {
        OpenAiResponsesChatModel openAiChatModel = Mockito.mock(OpenAiResponsesChatModel.class);
        OpenAiResponsesChatModel ollamaChatModel = Mockito.mock(OpenAiResponsesChatModel.class);

        contextRunner
                .withBean(OpenAiResponsesChatModel.class, () -> openAiChatModel)
                .withBean("ollamaHostModel", OpenAiResponsesChatModel.class, () -> ollamaChatModel)
                .withPropertyValues("loomspan.skills.locations=classpath:/skills/valid/default-thinking-skill.yaml")
                .run(context -> {
                    SkillChatModelResolver resolver = context.getBean(SkillChatModelResolver.class);

                    assertThat(resolver.resolve("openaiSkill", new EffectiveSkillExecutionConfiguration(
                            "gpt-5", "openai-main", AiDriver.OPENAI, "openai/gpt-5", "medium")))
                            .extracting(ai.loomspan.internal.provider.ProviderConnectionRuntime::chatModel)
                            .isInstanceOf(OpenAiResponsesChatModel.class);
                    assertThat(resolver.resolve("ollamaSkill", new EffectiveSkillExecutionConfiguration(
                            "ollama-llama3", "ollama-main", AiDriver.OPENAI, "llama3.2", null)))
                            .extracting(ai.loomspan.internal.provider.ProviderConnectionRuntime::chatModel)
                            .isInstanceOf(OpenAiResponsesChatModel.class);
                });
    }

    @Test
    void exposesModelInteractionFactoryBackedByResolver() {
        OpenAiResponsesChatModel openAiChatModel = Mockito.mock(OpenAiResponsesChatModel.class);

        contextRunner
                .withBean(OpenAiResponsesChatModel.class, () -> openAiChatModel)
                .withPropertyValues("loomspan.skills.locations=classpath:/skills/valid/default-thinking-skill.yaml")
                .run(context -> {
                    assertThat(context).hasSingleBean(SkillChatModelResolver.class);
                    assertThat(context).hasSingleBean(ModelInteractionFactory.class);
                    assertThat(context.getBean(ModelInteractionFactory.class)).isInstanceOf(SpringAiModelInteractionFactory.class);
                });
    }

    @Test
    void registersYamlCapabilityMetadataWithEffectiveExecutionDescriptor() {
        contextRunner
                .withPropertyValues("loomspan.skills.locations=classpath:/skills/valid/default-thinking-skill.yaml")
                .run(context -> {
                    SkillGenerationManager generations = context.getBean(SkillGenerationManager.class);
                    CapabilityMetadata metadata = generations.active("default").capability("default:thinking-default-skill");

                    assertThat(metadata).isNotNull();
                    assertThat(metadata.skillExecution().configured()).isTrue();
                    assertThat(metadata.skillExecution().frameworkModel()).isEqualTo("gpt-5");
                    assertThat(metadata.skillExecution().driver()).isEqualTo(AiDriver.OPENAI);
                    assertThat(metadata.skillExecution().providerModel()).isEqualTo("openai/gpt-5");
                    assertThat(metadata.skillExecution().thinkingLevel()).isEqualTo("medium");
                });
    }

    @Test
    void publishesYamlSkillAndKeepsDiscoveredTargetInternal() {
        contextRunner
                .withUserConfiguration(MappedSkillTargetConfiguration.class)
                .withPropertyValues("loomspan.skills.locations=classpath:/skills/none/*.yaml")
                .run(context -> {
                    SkillGenerationManager generations = context.getBean(SkillGenerationManager.class);
                    assertThat(generations.active("default").capability("default:deterministic-target")).isNotNull();
                    assertThat(generations.active("default").capability("targetBean#deterministicTarget")).isNull();
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class MappedSkillTargetConfiguration {

        @Bean
        TargetBean targetBean() {
            return new TargetBean();
        }
    }

    static class TargetBean {

        @SkillMethod(name = "deterministic-target", description = "Deterministic target")
        String deterministicTarget(String input) {
            return "mapped:" + input;
        }
    }
}
